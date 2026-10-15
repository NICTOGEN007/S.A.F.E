"""Press Enter instead of saying the wake word. Handy for testing before your
wake word is trained, or for a push-to-talk setup."""

from __future__ import annotations

import sys
import threading
from typing import Callable


class KeyboardWakeWord:
    def __init__(self, prompt: str = "(press Enter to talk)") -> None:
        self._prompt = prompt
        self._callback: Callable[[], None] | None = None
        self._reader: threading.Thread | None = None

    def start(self, on_detected: Callable[[], None]) -> None:
        self._callback = on_detected
        print(self._prompt)
        # One reader thread for the process lifetime: a blocked readline()
        # can't be interrupted, so stop() just disarms the callback.
        if self._reader is None:
            self._reader = threading.Thread(target=self._read, daemon=True)
            self._reader.start()

    def stop(self) -> None:
        self._callback = None

    def _read(self) -> None:
        for _ in sys.stdin:
            callback = self._callback
            if callback is not None:
                callback()
