"""Interface every wake-word detector implements."""

from __future__ import annotations

from typing import Callable, Protocol


class WakeWordDetector(Protocol):
    def start(self, on_detected: Callable[[], None]) -> None:
        """Begin listening (on a background thread) and call ``on_detected``
        each time the wake word is heard. Must return immediately."""
        ...

    def stop(self) -> None:
        """Stop listening and release the microphone. Must be safe to call
        when already stopped; ``start`` may be called again afterwards."""
        ...
