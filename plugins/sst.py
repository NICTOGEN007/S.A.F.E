"""Speech-to-text helpers for continuous transcription.

Two backends are provided:
- ``transcribe_continuously``: SpeechRecognition + Google's web API. Simple,
  but has network round-trip latency and only returns text after each pause,
  and its "is this speech" gate is just a volume threshold.
- ``transcribe_continuously_offline`` (recommended): Silero VAD, a small
  neural model trained to recognize human speech, decides what counts as
  speech instead of raw volume — this is what stops faint/background noise
  from being picked up. faster-whisper then transcribes locally, and
  low-confidence results are dropped to cut down on hallucinated text.
  Requires ``pip install faster-whisper silero-vad sounddevice``.
  [standalone] stt in secure.config chooses the engine that does the
  transcribing: "sttd" (GPU, see server/providers/stt/sttd.py) or the
  original "faster_whisper" code in this file.
"""

from __future__ import annotations

import os
import queue
import sys
import threading
from pathlib import Path
from typing import Callable

import speech_recognition as sr

# --- Sensitivity settings ---

# Used by transcribe_continuously_offline (Silero VAD).
# How confident Silero VAD must be that a chunk contains speech, 0-1. Raise
# this (e.g. 0.6-0.8) if faint background noise still triggers detection;
# lower it (e.g. 0.2-0.3) if quiet speech is being missed.
VAD_THRESHOLD: float = 0.2
# Seconds of trailing silence that mark the end of a phrase.
PAUSE_THRESHOLD: float = 0.5
# Minimum speech duration to bother transcribing — filters out short blips
# (coughs, taps, clicks) that aren't real speech.
MIN_SPEECH_DURATION_S: float = 0.1
# Reject whisper segments whose "no speech" confidence is above this — cuts
# down on hallucinated text (e.g. "thank you", "bye") on residual noise.
MAX_NO_SPEECH_PROB: float = 0.8

# Used by transcribe_continuously (Google, volume-threshold based).
# Minimum audio energy to treat as speech. Raise this (e.g. 500, 1000...) to
# require louder sound. Set to None to auto-calibrate once from ambient
# noise at startup instead of using a fixed value.
ENERGY_THRESHOLD: int | None = 300
# If True, the threshold keeps auto-adjusting while listening — it can drift
# back down during quiet stretches and start picking up faint sounds again.
DYNAMIC_ENERGY_THRESHOLD: bool = False
# Max seconds captured per phrase (Google backend only).
PHRASE_TIME_LIMIT: float | None = 5



REPO_ROOT = Path(__file__).resolve().parent.parent
if str(REPO_ROOT) not in sys.path:  # so `python plugins/sst.py` can import core/ and server/
    sys.path.insert(0, str(REPO_ROOT))

from core.alsa import suppress_alsa_errors as _suppress_alsa_errors  # noqa: E402

# The sttd engine (server/providers/stt/sttd.py), loaded once and kept.
_sttd_engine = None


def _use_sttd() -> bool:
    """True if [standalone] stt = "sttd" in secure.config. Without the file or
    the setting this stays on the original faster-whisper code below."""
    from core.config import load_config, section
    from core.registry import ConfigError

    try:
        config = load_config(os.environ.get("SECURE_CONFIG") or str(REPO_ROOT / "secure.config"), env_file=None)
    except ConfigError:
        return False
    return section(config, "standalone").get("stt", "faster_whisper") == "sttd"


def _get_sttd():
    """The sttd engine, built from the [stt.sttd] options in secure.config."""
    global _sttd_engine
    if _sttd_engine is None:
        from core.config import load_config, section
        from server.providers import STT

        config = load_config(os.environ.get("SECURE_CONFIG") or str(REPO_ROOT / "secure.config"), env_file=None)
        print("  -> [SST] Loading the sttd Whisper model (this takes a moment)...")
        _sttd_engine = STT.create("sttd", section(config, "stt.sttd"))
        print(f"  -> [SST] sttd ready: {_sttd_engine.model_name} on {_sttd_engine.device}")
    return _sttd_engine


def preload_sst_models(model_size: str = "small.en", device: str = "cpu", compute_type: str = "int8") -> None:
    """Pre-loads the heavy AI models into RAM at startup so they don't delay the first transcription."""
    global _whisper_model, _vad_model
    print("  -> [System] Pre-loading Speech-to-Text models into RAM...")
    from faster_whisper import WhisperModel
    from silero_vad import load_silero_vad

    if _use_sttd():
        _get_sttd()
    elif _whisper_model is None:
        _whisper_model = WhisperModel(model_size, device=device, compute_type=compute_type)
    if _vad_model is None:
        _vad_model = load_silero_vad(onnx=True)
    print("  -> [System] Speech-to-Text models are ready!")


def transcribe_continuously(
    on_transcript: Callable[[str], None],
    device_index: int | None = None,
    phrase_time_limit: float | None = PHRASE_TIME_LIMIT,
    energy_threshold: int | None = ENERGY_THRESHOLD,
    pause_threshold: float = 0.5,
) -> Callable[..., None]:
    """Continuously listen on a background thread and transcribe speech.

    ``on_transcript`` is called with each recognized phrase as soon as it's
    available. Uses Google's free web API by default (requires internet);
    swap the ``recognize_google`` call below for ``recognize_sphinx`` if you
    need fully offline recognition (``pip install pocketsphinx``).

    This backend gates on raw volume, so it's the more noise-prone option —
    prefer ``transcribe_continuously_offline`` if that's a problem for you.

    Returns a ``stop()`` function — call it to end transcription.
    """
    recognizer = sr.Recognizer()
    recognizer.pause_threshold = pause_threshold
    recognizer.dynamic_energy_threshold = DYNAMIC_ENERGY_THRESHOLD

    with _suppress_alsa_errors():
        microphone = sr.Microphone(device_index=device_index)

        with microphone as source:
            if energy_threshold is not None:
                recognizer.energy_threshold = energy_threshold
            else:
                recognizer.adjust_for_ambient_noise(source)

    def _callback(recognizer: sr.Recognizer, audio: sr.AudioData) -> None:
        try:
            text = recognizer.recognize_google(audio)
        except sr.UnknownValueError:
            return  # speech was unintelligible; just skip it
        except sr.RequestError as exc:
            on_transcript(f"[error] recognition service failed: {exc}")
            return
        on_transcript(text)

    with _suppress_alsa_errors():
        stop_listening = recognizer.listen_in_background(
            microphone, _callback, phrase_time_limit=phrase_time_limit
        )
    return stop_listening

# Global variables to cache models so they don't reload every time you speak
_whisper_model = None
_vad_model = None

def transcribe_continuously_offline(
    on_transcript: Callable[[str], None],
    device_index: int | None = None,
    model_size: str = "small.en",
    device: str = "cpu",
    compute_type: str = "int8",
    sample_rate: int = 16000,
) -> Callable[[], None]:
    global _whisper_model, _vad_model
    
    import numpy as np
    import sounddevice as sd
    from faster_whisper import WhisperModel
    from silero_vad import VADIterator, load_silero_vad

    if sample_rate not in (8000, 16000):
        raise ValueError("Silero VAD only supports 8000 or 16000 Hz")
    frame_size = 512 if sample_rate == 16000 else 256

    use_sttd = _use_sttd()
    if use_sttd and sample_rate != 16000:
        raise ValueError("The sttd engine needs sample_rate=16000")
    if use_sttd:
        sttd = _get_sttd()
    elif _whisper_model is None:
        print("  -> [SST] Loading Whisper model into RAM (this takes a moment)...")
        _whisper_model = WhisperModel(model_size, device=device, compute_type=compute_type)
    if _vad_model is None:
        print("  -> [SST] Loading VAD model into RAM...")
        _vad_model = load_silero_vad(onnx=True)
        
    vad_iterator = VADIterator(
        _vad_model,
        threshold=VAD_THRESHOLD,
        sampling_rate=sample_rate,
        min_silence_duration_ms=int(PAUSE_THRESHOLD * 1000),
    )

    audio_queue: "queue.Queue[np.ndarray]" = queue.Queue()
    stop_event = threading.Event()

    def _audio_callback(indata, frames, time_info, status) -> None:
        audio_queue.put(indata[:, 0].copy())

    def _transcribe(samples: "np.ndarray") -> None:
        if len(samples) / sample_rate < MIN_SPEECH_DURATION_S:
            return
        if use_sttd:
            text = sttd.transcribe_audio(samples)
            if text:
                on_transcript(text)
            return
        segments, _ = _whisper_model.transcribe(
            samples, language="en", vad_filter=True
        )
        text_parts = [
            segment.text
            for segment in segments
            if segment.no_speech_prob <= MAX_NO_SPEECH_PROB
        ]
        text = "".join(text_parts).strip()
        if text:
            on_transcript(text)

    def _worker() -> None:
        in_speech = False
        speech_chunks: list["np.ndarray"] = []

        try:
            with _suppress_alsa_errors():
                stream = sd.InputStream(
                    samplerate=sample_rate,
                    channels=1,
                    dtype="float32",
                    blocksize=frame_size,
                    device=device_index,
                    callback=_audio_callback,
                )
                stream.start()
        except Exception as e:
            print(f"\n[FATAL MIC ERROR - SST] OS refused to open microphone: {e}\n")
            return

        try:
            while not stop_event.is_set():
                try:
                    chunk = audio_queue.get(timeout=0.5)
                except queue.Empty:
                    continue
                if len(chunk) != frame_size:
                    continue

                event = vad_iterator(chunk, return_seconds=False)
                if event and "start" in event:
                    in_speech = True
                if in_speech:
                    speech_chunks.append(chunk)
                if event and "end" in event:
                    in_speech = False
                    if speech_chunks:
                        _transcribe(np.concatenate(speech_chunks))
                        speech_chunks = []
        finally:
            stream.stop()
            stream.close()
            vad_iterator.reset_states()

    thread = threading.Thread(target=_worker, daemon=True)
    thread.start()

    def stop() -> None:
        stop_event.set()
        thread.join(timeout=3)

    return stop

def list_microphones() -> list[dict]:
    """Return available input devices with their indices and names."""
    return [
        {"index": index, "name": name}
        for index, name in enumerate(sr.Microphone.list_microphone_names())
    ]


if __name__ == "__main__":
    import time

    def _print_transcript(text: str) -> None:
        print(f"You said: {text}")

    stop = transcribe_continuously_offline(_print_transcript)
    print("Listening... press Ctrl+C to stop.")
    try:
        while True:
            time.sleep(0.2)
    except KeyboardInterrupt:
        stop()
        print("Stopped.")