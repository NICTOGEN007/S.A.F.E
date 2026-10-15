"""Interface every speech-to-text provider implements."""

from __future__ import annotations

from typing import AsyncIterator, Protocol


class STTProvider(Protocol):
    async def transcribe(self, wav_bytes: bytes) -> str:
        """Take one WAV recording (16 kHz mono from the Pi) and return the
        text, or "" if nothing intelligible was said. Raise on failure."""
        ...


class StreamingSTTProvider(STTProvider, Protocol):
    """Optional extra: transcribe while the user is still talking. Providers
    without ``transcribe_stream`` still work with streamed audio; the server
    collects it and calls ``transcribe`` once the user stops."""

    async def transcribe_stream(self, audio: AsyncIterator[bytes], sample_rate: int) -> str:
        """``audio`` yields raw 16-bit little-endian mono PCM chunks at
        ``sample_rate`` until the user stops talking. Return the text."""
        ...
