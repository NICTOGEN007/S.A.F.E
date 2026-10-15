"""Plays through the default (or a chosen) sound card with sounddevice."""

from __future__ import annotations

import io

import numpy as np

CUE_RATE = 16000


def _tone(freqs: list[float], note_s: float, volume: float) -> np.ndarray:
    t = np.linspace(0, note_s, int(CUE_RATE * note_s), endpoint=False)
    fade = np.minimum(1.0, np.minimum(t, note_s - t) / 0.01)  # avoid clicks
    return np.concatenate([volume * fade * np.sin(2 * np.pi * f * t) for f in freqs]).astype("float32")


class SoundDevicePlayer:
    def __init__(self, device: int | None = None, cue_volume: float = 0.25, cues: bool = True) -> None:
        self._device = device
        self._cues = {
            "listening": _tone([660, 880], 0.09, cue_volume),  # rising: "I'm listening"
            "done": _tone([880, 660], 0.09, cue_volume),        # falling: "got it"
            "error": _tone([330, 220], 0.18, cue_volume),
        } if cues else {}

    def _play(self, samples: np.ndarray, sample_rate: int) -> None:
        import sounddevice as sd

        sd.play(samples, sample_rate, device=self._device)
        sd.wait()

    def play_wav(self, wav: bytes) -> None:
        import soundfile as sf

        samples, sample_rate = sf.read(io.BytesIO(wav), dtype="float32")
        self._play(samples, sample_rate)

    def play_cue(self, name: str) -> None:
        if name in self._cues:
            self._play(self._cues[name], CUE_RATE)

    def stop(self) -> None:
        import sounddevice as sd

        sd.stop()  # also ends the sd.wait() in the playing thread
