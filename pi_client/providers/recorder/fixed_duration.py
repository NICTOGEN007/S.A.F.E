"""Records a fixed number of seconds. Simple, no VAD model needed."""

from __future__ import annotations

from pi_client.providers.recorder.wav import to_wav_bytes


class FixedDurationRecorder:
    def __init__(self, seconds: float = 5.0, sample_rate: int = 16000, device: int | None = None) -> None:
        self._seconds = seconds
        self._sample_rate = sample_rate
        self._device = device

    def record(self) -> bytes | None:
        import sounddevice as sd

        audio = sd.rec(
            int(self._seconds * self._sample_rate),
            samplerate=self._sample_rate,
            channels=1,
            dtype="float32",
            device=self._device,
        )
        sd.wait()
        return to_wav_bytes(audio[:, 0], self._sample_rate)
