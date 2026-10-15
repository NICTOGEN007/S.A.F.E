"""Picovoice Porcupine (https://picovoice.ai): accurate, needs a free access key — PLACEHOLDER, not implemented yet.

TODO:
  1. pip install pvporcupine; read the access key via require_env("PICOVOICE_ACCESS_KEY", ...).
  2. pvporcupine.create(access_key=..., keywords=[...]) — frame_length and
     sample_rate come from the returned object.
  3. Read int16 frames on a background thread; process() returns >= 0 on a hit.
  4. stop() ends the thread and calls delete().
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from typing import Callable

from core.placeholder import Placeholder


class PorcupineWakeWord(Placeholder):
    def __init__(self, **options) -> None:
        super().__init__()

    def start(self, on_detected: Callable[[], None]) -> None:
        raise NotImplementedError

    def stop(self) -> None:
        raise NotImplementedError
