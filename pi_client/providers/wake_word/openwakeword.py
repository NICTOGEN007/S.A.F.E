"""openWakeWord (https://github.com/dscripka/openWakeWord): free, pre-trained phrases like "hey jarvis" — PLACEHOLDER, not implemented yet.

TODO:
  1. pip install openwakeword; take a model name (e.g. "hey_jarvis") and threshold from options.
  2. In start(), open a 16 kHz int16 sounddevice.InputStream with 1280-sample
     blocks on a background thread; feed each block to Model.predict().
  3. Call on_detected() when the score passes the threshold (add a cooldown).
  4. stop() ends the thread and closes the stream.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from typing import Callable

from core.placeholder import Placeholder


class OpenWakeWord(Placeholder):
    def __init__(self, **options) -> None:
        super().__init__()

    def start(self, on_detected: Callable[[], None]) -> None:
        raise NotImplementedError

    def stop(self) -> None:
        raise NotImplementedError
