"""Interface every trigger implements: what makes the assistant start listening."""

from __future__ import annotations

from typing import Callable, Protocol


class Trigger(Protocol):
    def start(self, on_triggered: Callable[[], None]) -> None:
        """Begin waiting (on a background thread) and call ``on_triggered``
        each time the user asks to talk. Must return immediately."""
        ...

    def stop(self) -> None:
        """Stop waiting and release anything held, such as the microphone.
        Must be safe to call when already stopped; ``start`` may be called
        again afterwards."""
        ...
