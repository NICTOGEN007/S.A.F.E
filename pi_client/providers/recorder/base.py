"""Interface every recorder implements."""

from __future__ import annotations

from typing import Callable, Protocol

# Receives raw 16-bit mono PCM as it's recorded.
OnAudio = Callable[[bytes], None]


class Recorder(Protocol):
    def record(self) -> bytes | None:
        """Block until one spoken command has been captured and return it as
        WAV bytes (16 kHz mono recommended), or None if nothing was said.

        Optional streaming: a recorder whose ``record`` also accepts
        ``on_audio`` calls it with each piece of audio (raw 16-bit mono PCM at
        its ``sample_rate`` attribute) from the moment speech starts, so the
        server can transcribe while the user is still talking. It still
        returns the WAV (or None) at the end."""
        ...
