"""Interface every text-to-speech provider implements."""

from __future__ import annotations

from typing import Protocol


class TTSProvider(Protocol):
    async def synthesize(self, text: str) -> bytes | None:
        """Return the spoken text as WAV bytes (the Pi plays WAV without extra
        codecs), or None to send text only — the Pi then speaks it with its
        offline fallback voice. Raise on failure."""
        ...
