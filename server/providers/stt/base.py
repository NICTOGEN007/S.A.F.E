"""Interface every speech-to-text provider implements."""

from __future__ import annotations

from typing import Protocol


class STTProvider(Protocol):
    async def transcribe(self, wav_bytes: bytes) -> str:
        """Take one WAV recording (16 kHz mono from the Pi) and return the
        text, or "" if nothing intelligible was said. Raise on failure."""
        ...
