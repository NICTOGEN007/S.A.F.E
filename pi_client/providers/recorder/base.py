"""Interface every recorder implements."""

from __future__ import annotations

from typing import Protocol


class Recorder(Protocol):
    def record(self) -> bytes | None:
        """Block until one spoken command has been captured and return it as
        WAV bytes (16 kHz mono recommended), or None if nothing was said."""
        ...
