"""The sttd speech-to-text engine (github.com/NICTOGEN007/-Speech-to-Text),
ported here so it runs inside the server. Local and free, no audio leaves
this machine.

It is faster-whisper like ``faster_whisper.py``, but tuned for accuracy and
speed: ``large-v3-turbo`` on the NVIDIA GPU (float16) with an automatic
fallback to a small CPU model, the model warmed up at startup, your own
words (names, jargon) as hints, and filters for the things Whisper invents
from noise ("Thank you.", "you", the same word over and over).

Pip packages: ``faster-whisper``. For the GPU, also ``nvidia-cublas-cu12``
and ``nvidia-cudnn-cu12`` (they are loaded from the virtual environment, so
no system CUDA install is needed).
"""

from __future__ import annotations

import asyncio
import ctypes
import gc
import glob
import importlib.util
import io
import logging
import os
import re
import threading
import time
import wave
from typing import Any

from core import timing
from core.registry import ConfigError

log = logging.getLogger(__name__)

SAMPLE_RATE = 16000

# Phrases Whisper tends to invent from noise or silence.
HALLUCINATIONS = {
    "thank you", "thanks", "thank you for watching", "thanks for watching", "bye", "you",
    "please subscribe", "subtitles by the amara org community",
}
_NORMALIZE = re.compile(r"[^a-z0-9 ]+")
# A short recording that decodes to a stock phrase is almost certainly noise.
# Longer ones are real speech that happens to contain such a phrase.
SHORT_RECORDING_S = 2.0

_cuda_preloaded = False


def preload_cuda_libraries() -> None:
    """Make the pip-installed CUDA 12 libraries (cuBLAS, cuDNN) visible to
    CTranslate2. It dlopen()s them by name, and inside a virtual environment
    they live under site-packages/nvidia/*/lib, which is not on the loader
    path. Must run before the first CUDA call."""
    global _cuda_preloaded
    if _cuda_preloaded:
        return
    _cuda_preloaded = True
    spec = importlib.util.find_spec("nvidia")
    if spec is None or not spec.submodule_search_locations:
        return
    for base in spec.submodule_search_locations:
        for sub in ("cuda_nvrtc", "cublas", "cudnn"):
            libs = sorted(glob.glob(os.path.join(base, sub, "lib", "lib*.so*")))
            # Base libraries first so the ones that need them resolve (cublasLt before cublas, cudnn core last).
            libs.sort(key=lambda path: ("cudnn.so" in path, "Lt" not in path))
            for lib in libs:
                try:
                    ctypes.CDLL(lib, mode=ctypes.RTLD_GLOBAL)
                except OSError as exc:
                    log.debug("could not preload %s: %s", lib, exc)


def cuda_available() -> bool:
    preload_cuda_libraries()
    try:
        import ctranslate2

        return ctranslate2.get_cuda_device_count() > 0
    except Exception:  # any failure means "no usable GPU"
        return False


def decode_wav(wav_bytes: bytes) -> Any:
    """16 kHz mono float32 samples from a 16-bit PCM WAV, which is what the
    Pi sends. Anything else (FLAC, 24-bit WAV, other formats) goes through
    faster-whisper's decoder, which needs the ``av`` package (< 17 for
    faster-whisper 1.2)."""
    import numpy as np

    try:
        with wave.open(io.BytesIO(wav_bytes)) as w:
            channels, width, rate = w.getnchannels(), w.getsampwidth(), w.getframerate()
            frames = w.readframes(w.getnframes())
    except (wave.Error, EOFError):
        width = 0
    if width != 2:
        from faster_whisper import decode_audio

        return decode_audio(io.BytesIO(wav_bytes), sampling_rate=SAMPLE_RATE)
    audio = np.frombuffer(frames, dtype="<i2").astype(np.float32) / 32768.0
    if channels > 1:
        audio = audio[: len(audio) // channels * channels].reshape(-1, channels).mean(axis=1)
    if rate != SAMPLE_RATE and len(audio):
        positions = np.linspace(0, len(audio) - 1, int(len(audio) * SAMPLE_RATE / rate))
        audio = np.interp(positions, np.arange(len(audio)), audio).astype(np.float32)
    return audio


def normalize(text: str) -> str:
    return " ".join(_NORMALIZE.sub("", text.lower()).split())


def is_hallucination(text: str) -> bool:
    norm = normalize(text)
    if norm in HALLUCINATIONS:
        return True
    words = norm.split()
    # "go go go go go": the model looping on noise.
    return len(words) >= 4 and len(set(words)) == 1


class SttdSTT:
    def __init__(
        self,
        model: str = "large-v3-turbo",
        device: str = "auto",  # auto | cuda | cpu
        compute_type: str = "auto",  # auto: float16 on the GPU, int8 on the CPU
        cpu_model: str = "small.en",  # used when there is no usable GPU
        language: str = "en",
        beam_size: int = 3,
        vocabulary: list[str] | None = None,  # names and jargon the model should favour
        replacements: dict[str, str] | None = None,  # "heard" -> "written" (whole words, any case)
        vad_filter: bool = True,  # drop silence before Whisper sees it
        filter_hallucinations: bool = True,
        cpu_threads: int | None = None,  # default: 8 on the CPU, 4 next to the GPU
    ) -> None:
        if device not in ("auto", "cuda", "cpu"):
            raise ConfigError(f'[stt.sttd] device must be "auto", "cuda" or "cpu", not {device!r}')
        self._requested_device = device
        self._cpu_model = cpu_model
        self._compute_type = compute_type
        self._cpu_threads = cpu_threads
        self._language = language
        self._beam_size = beam_size
        self._hotwords = ", ".join(vocabulary or []) or None
        self._rules = [
            (re.compile(rf"(?<!\w){re.escape(heard)}(?!\w)", re.IGNORECASE), written)
            for heard, written in (replacements or {}).items()
        ]
        self._vad_filter = vad_filter
        self._filter_hallucinations = filter_hallucinations
        self._lock = threading.Lock()  # one recording on the model at a time

        if device != "cpu":
            preload_cuda_libraries()  # also needed when device is "cuda": cuda_available() only runs for "auto"
        if device == "cpu" or (device == "auto" and not cuda_available()):
            self.device, self.model_name = "cpu", cpu_model
        else:
            self.device, self.model_name = "cuda", model
        self._model = self._load(self.model_name, self.device)
        log.info("Speech-to-text ready: %s on %s", self.model_name, self.device)

    # -- loading -------------------------------------------------------------------------------

    def _load(self, name: str, device: str) -> Any:
        from faster_whisper import WhisperModel

        compute = self._compute_type
        if compute == "auto":
            compute = "float16" if device == "cuda" else "int8"
        threads = self._cpu_threads if self._cpu_threads is not None else (8 if device == "cpu" else 4)
        kwargs = {"device": device, "compute_type": compute, "cpu_threads": threads}
        try:
            try:
                model = WhisperModel(name, local_files_only=True, **kwargs)  # no network once cached
            except Exception:  # not downloaded yet
                log.info("Model %s is not downloaded yet; downloading it (one time)", name)
                model = WhisperModel(name, **kwargs)
            self._warm_up(model)
            return model
        except Exception:
            if device == "cuda" and self._requested_device == "auto":
                log.exception("Loading %s on the GPU failed; using %s on the CPU", name, self._cpu_model)
                self.device, self.model_name = "cpu", self._cpu_model
                return self._load(self._cpu_model, "cpu")
            raise

    def unload(self) -> None:
        """Frees the model's memory (GPU or RAM). The next recording loads it again."""
        with self._lock:
            if self._model is None:
                return
            self._model = None
            gc.collect()  # CTranslate2 releases the GPU memory when the model object goes
        log.info("Speech-to-text model unloaded")

    def _warm_up(self, model: Any) -> None:
        """Run once on noise so the first real question doesn't pay for GPU setup."""
        import numpy as np

        started = time.monotonic()
        noise = (np.random.default_rng(0).standard_normal(SAMPLE_RATE * 2) * 0.01).astype(np.float32)
        segments, _ = model.transcribe(noise, language=self._language, beam_size=1)
        list(segments)
        log.info("Speech-to-text warm-up took %.2fs", time.monotonic() - started)

    # -- transcribing --------------------------------------------------------------------------

    def _transcribe_sync(self, wav_bytes: bytes) -> str:
        return self.transcribe_audio(decode_wav(wav_bytes))

    def transcribe_audio(self, audio: Any) -> str:
        """Blocking. ``audio`` is 16 kHz mono float32 samples (a numpy array),
        for callers that already have the audio, like ``plugins/sst.py``."""
        seconds = len(audio) / SAMPLE_RATE
        started = time.monotonic()
        with self._lock:
            if self._model is None:  # unloaded while idle
                log.info("Loading speech-to-text again (%s on %s)", self.model_name, self.device)
                self._model = self._load(self.model_name, self.device)
            segments, _ = self._model.transcribe(
                audio,
                language=self._language,
                beam_size=self._beam_size,
                temperature=0.0,
                condition_on_previous_text=False,
                hotwords=self._hotwords,
                vad_filter=self._vad_filter,
                no_speech_threshold=0.6,
                log_prob_threshold=-1.0,
                suppress_blank=True,
            )
            # A segment that is probably silence AND decoded with low confidence is made-up text.
            text = " ".join(
                s.text.strip() for s in segments
                if not (s.no_speech_prob > 0.6 and s.avg_logprob < -1.0)
            ).strip()
        log.debug("Decoded %.1fs of audio in %.2fs on %s", seconds, time.monotonic() - started, self.device)
        if self._filter_hallucinations and seconds < SHORT_RECORDING_S and is_hallucination(text):
            log.debug("Dropped a likely hallucination: %r", text)
            return ""
        for rule, written in self._rules:
            text = rule.sub(lambda _match, written=written: written, text)  # literal, not a regex template
        return " ".join(text.split())

    async def transcribe(self, wav_bytes: bytes) -> str:
        timing.mark("server", f"transcribing on {self.device} ({self.model_name})")
        return await asyncio.to_thread(self._transcribe_sync, wav_bytes)
