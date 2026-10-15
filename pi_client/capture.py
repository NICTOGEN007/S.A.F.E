"""Record one spoken command using Silero VAD to find where it starts and ends.

Same VAD approach as ``plugins/sst.py``, but instead of transcribing locally it
returns the audio so the server can transcribe it.
"""

from __future__ import annotations

import io
import queue
import time

import numpy as np

from plugins.sst import MIN_SPEECH_DURATION_S, PAUSE_THRESHOLD, VAD_THRESHOLD, _suppress_alsa_errors

SAMPLE_RATE = 16000
FRAME_SIZE = 512  # Silero VAD frame size at 16 kHz
# Audio kept from just before speech was detected, so the first word isn't clipped.
PRE_ROLL_FRAMES = 10

_vad_model = None


def preload_vad() -> None:
    global _vad_model
    if _vad_model is None:
        from silero_vad import load_silero_vad

        _vad_model = load_silero_vad(onnx=True)


def record_utterance(
    listen_timeout_s: float,
    max_utterance_s: float,
    device: int | None = None,
) -> np.ndarray | None:
    """Block until one phrase has been spoken; return float32 samples, or
    None if nobody started talking within ``listen_timeout_s``."""
    import sounddevice as sd
    from silero_vad import VADIterator

    preload_vad()
    vad = VADIterator(
        _vad_model,
        threshold=VAD_THRESHOLD,
        sampling_rate=SAMPLE_RATE,
        min_silence_duration_ms=int(PAUSE_THRESHOLD * 1000),
    )
    frames: "queue.Queue[np.ndarray]" = queue.Queue()

    def _callback(indata, n_frames, time_info, status) -> None:
        frames.put(indata[:, 0].copy())

    pre_roll: list[np.ndarray] = []
    speech: list[np.ndarray] = []
    in_speech = False
    started = time.monotonic()
    speech_started = 0.0

    with _suppress_alsa_errors():
        stream = sd.InputStream(
            samplerate=SAMPLE_RATE,
            channels=1,
            dtype="float32",
            blocksize=FRAME_SIZE,
            device=device,
            callback=_callback,
        )
        stream.start()
    try:
        while True:
            now = time.monotonic()
            if not in_speech and now - started > listen_timeout_s:
                return None
            if in_speech and now - speech_started > max_utterance_s:
                break
            try:
                chunk = frames.get(timeout=0.5)
            except queue.Empty:
                continue
            if len(chunk) != FRAME_SIZE:
                continue

            event = vad(chunk, return_seconds=False)
            if event and "start" in event and not in_speech:
                in_speech = True
                speech_started = now
                speech.extend(pre_roll)
            if in_speech:
                speech.append(chunk)
                if event and "end" in event:
                    break
            else:
                pre_roll = (pre_roll + [chunk])[-PRE_ROLL_FRAMES:]
    finally:
        stream.stop()
        stream.close()
        vad.reset_states()

    samples = np.concatenate(speech) if speech else np.zeros(0, dtype="float32")
    if len(samples) / SAMPLE_RATE < MIN_SPEECH_DURATION_S:
        return None
    return samples


def to_wav_bytes(samples: np.ndarray, sample_rate: int = SAMPLE_RATE) -> bytes:
    import soundfile as sf

    buffer = io.BytesIO()
    sf.write(buffer, samples, sample_rate, format="WAV", subtype="PCM_16")
    return buffer.getvalue()
