"""Interface for the Pi's offline voice, used when the server sends no audio
or can't be reached."""

from __future__ import annotations

from typing import Protocol


class FallbackVoice(Protocol):
    def speak(self, text: str) -> None:
        """Say ``text`` without the network. Must not raise."""
        ...
