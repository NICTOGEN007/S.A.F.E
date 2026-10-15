"""Interface every audio player implements."""

from __future__ import annotations

from typing import Protocol

# Cue names the client plays: wake word heard / command captured / something failed.
CUES = ("listening", "done", "error")


class Player(Protocol):
    def play_wav(self, wav: bytes) -> None:
        """Play a WAV file's bytes and block until it finishes."""
        ...

    def play_cue(self, name: str) -> None:
        """Play a short status sound: one of CUES."""
        ...

    def stop(self) -> None:
        """Stop playback right away (called from another thread when the
        user interrupts). Safe to call when nothing is playing."""
        ...
