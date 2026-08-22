"""Speech-to-text helpers for continuous transcription.

Two backends are provided:
- ``transcribe_continuously``: SpeechRecognition + Google's web API. Simple,
  but has network round-trip latency and only returns text after each pause.
- ``transcribe_continuously_offline``: SpeechRecognition for silence
  detection + faster-whisper for local transcription. No network calls, so
  no round-trip latency — just the local inference time per phrase, which
  is small for short clips on a small/int8 model. Requires
  ``pip install faster-whisper``.
"""

from __future__ import annotations

import os
from contextlib import contextmanager
from typing import Callable

import speech_recognition as sr

# --- Sensitivity settings — tune these if it's picking up faint background
# noise as speech ---
# Minimum audio energy to treat as speech. Raise this (e.g. 500, 1000...) to
# require louder sound. Set to None to auto-calibrate once from ambient
# noise at startup instead of using a fixed value.
ENERGY_THRESHOLD: int | None = 300
# If True, the threshold keeps auto-adjusting while listening — it can drift
# back down during quiet stretches and start picking up faint sounds again.
# Leave False for a stable, predictable threshold.
DYNAMIC_ENERGY_THRESHOLD: bool = False
# Seconds of silence that mark the end of a phrase.
PAUSE_THRESHOLD: float = 0.5
# Max seconds captured per phrase.
PHRASE_TIME_LIMIT: float | None = 5


@contextmanager
def _suppress_alsa_errors():
    """Silence noisy ALSA/JACK stderr spam that PortAudio prints on Linux
    when it probes for devices/backends that don't exist (harmless)."""
    devnull = os.open(os.devnull, os.O_WRONLY)
    old_stderr = os.dup(2)
    os.dup2(devnull, 2)
    try:
        yield
    finally:
        os.dup2(old_stderr, 2)
        os.close(devnull)
        os.close(old_stderr)


def transcribe_continuously(
    on_transcript: Callable[[str], None],
    device_index: int | None = None,
    phrase_time_limit: float | None = PHRASE_TIME_LIMIT,
    energy_threshold: int | None = ENERGY_THRESHOLD,
    pause_threshold: float = PAUSE_THRESHOLD,
) -> Callable[..., None]:
    """Continuously listen on a background thread and transcribe speech.

    ``on_transcript`` is called with each recognized phrase as soon as it's
    available. Uses Google's free web API by default (requires internet);
    swap the ``recognize_google`` call below for ``recognize_sphinx`` if you
    need fully offline recognition (``pip install pocketsphinx``), matching
    the offline nature of the pyttsx3 module.

    ``phrase_time_limit`` and ``pause_threshold`` (seconds of silence before
    a phrase is considered done) are the main latency knobs — lower them for
    faster turnaround at the cost of possibly cutting off long sentences.
    Even tuned, this backend still pays a network round-trip per phrase; use
    ``transcribe_continuously_offline`` below if that's still too slow.

    See the ``ENERGY_THRESHOLD`` / ``DYNAMIC_ENERGY_THRESHOLD`` globals at
    the top of this file if faint background noise is being picked up.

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


def transcribe_continuously_offline(
    on_transcript: Callable[[str], None],
    device_index: int | None = None,
    phrase_time_limit: float | None = PHRASE_TIME_LIMIT,
    energy_threshold: int | None = ENERGY_THRESHOLD,
    pause_threshold: float = PAUSE_THRESHOLD,
    model_size: str = "base.en",
    device: str = "cpu",
    compute_type: str = "int8",
) -> Callable[..., None]:
    """Continuously listen and transcribe locally with faster-whisper.

    Silence detection (deciding when a phrase is "done") is still handled
    by SpeechRecognition, same as ``transcribe_continuously`` above — but
    each captured phrase is transcribed locally instead of sent to Google,
    removing network latency entirely.

    ``model_size`` trades speed for accuracy: "tiny.en" is fastest,
    "base.en" is a good default, "small.en" is more accurate but slower.
    If you have an NVIDIA GPU, pass ``device="cuda", compute_type="float16"``
    for a large additional speedup.

    See the ``ENERGY_THRESHOLD`` / ``DYNAMIC_ENERGY_THRESHOLD`` globals at
    the top of this file if faint background noise is being picked up.

    Requires: pip install faster-whisper
    """
    from faster_whisper import WhisperModel

    model = WhisperModel(model_size, device=device, compute_type=compute_type)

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
        import numpy as np

        raw = audio.get_raw_data(convert_rate=16000, convert_width=2)
        samples = np.frombuffer(raw, dtype="int16").astype("float32") / 32768.0

        segments, _ = model.transcribe(samples, language="en")
        text = "".join(segment.text for segment in segments).strip()
        if text:
            on_transcript(text)

    with _suppress_alsa_errors():
        stop_listening = recognizer.listen_in_background(
            microphone, _callback, phrase_time_limit=phrase_time_limit
        )
    return stop_listening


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
        stop(wait_for_stop=False)
        print("Stopped.")