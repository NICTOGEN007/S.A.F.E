"""Speaker output: play WAV replies and short status chimes."""

from __future__ import annotations

import io

import numpy as np

CHIME_RATE = 16000


def _tone(freqs: list[float], note_s: float = 0.09, volume: float = 0.25) -> np.ndarray:
    t = np.linspace(0, note_s, int(CHIME_RATE * note_s), endpoint=False)
    fade = np.minimum(1.0, np.minimum(t, note_s - t) / 0.01)  # avoid clicks
    notes = [volume * fade * np.sin(2 * np.pi * f * t) for f in freqs]
    return np.concatenate(notes).astype("float32")


LISTENING_CHIME = _tone([660, 880])   # rising: "I'm listening"
DONE_CHIME = _tone([880, 660])        # falling: "got it"
ERROR_CHIME = _tone([330, 220], note_s=0.18)


def play_samples(samples: np.ndarray, sample_rate: int, device: int | None = None) -> None:
    import sounddevice as sd

    sd.play(samples, sample_rate, device=device)
    sd.wait()


def play_chime(chime: np.ndarray, device: int | None = None) -> None:
    play_samples(chime, CHIME_RATE, device)


def play_wav_bytes(wav: bytes, device: int | None = None) -> None:
    import soundfile as sf

    samples, sample_rate = sf.read(io.BytesIO(wav), dtype="float32")
    play_samples(samples, sample_rate, device)


def speak_locally(text: str) -> None:
    """Offline fallback voice for when the server can't be reached."""
    try:
        from plugins.tts import text_to_speech

        text_to_speech(text)
    except Exception as exc:  # pyttsx3/espeak may not be installed on the Pi
        print(f"[Client] (offline TTS unavailable: {exc}) {text}")
