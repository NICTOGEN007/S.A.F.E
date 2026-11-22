"""Frees the GPU when the assistant hasn't been used for a while.

After ``idle_s`` seconds with no request, every model that can be unloaded
(the speech-to-text model, the local AI model in Ollama) is told to let go of
its memory. Nothing else changes: the next question loads them again, which
takes a few seconds.
"""

from __future__ import annotations

import asyncio
import contextlib
import inspect
import logging
import time
from typing import Any, Callable

log = logging.getLogger(__name__)


class IdleUnloader:
    def __init__(self, models: list[Any], idle_s: float, clock: Callable[[], float] = time.monotonic) -> None:
        # Only the parts that know how to unload themselves.
        self._models = [m for m in models if callable(getattr(m, "unload", None))]
        self._idle_s = idle_s
        self._clock = clock
        self._last_used = clock()
        self._busy = 0
        self._unloaded = False

    @property
    def enabled(self) -> bool:
        return self._idle_s > 0 and bool(self._models)

    @contextlib.contextmanager
    def using(self):
        """Wrap each request: the clock restarts when it ends, and nothing is
        unloaded while it runs."""
        self._busy += 1
        self._unloaded = False
        try:
            yield
        finally:
            self._busy -= 1
            self._last_used = self._clock()

    async def check(self) -> bool:
        """Unload everything if the idle time has passed. Returns whether it did."""
        if not self.enabled or self._busy or self._unloaded:
            return False
        if self._clock() - self._last_used < self._idle_s:
            return False
        self._unloaded = True
        for model in self._models:
            try:
                result = model.unload()
                if inspect.isawaitable(result):
                    await result
            except Exception:
                log.warning("Could not unload %s", type(model).__name__, exc_info=True)
        log.info("Unused for %g minutes: unloaded the models to free GPU memory", self._idle_s / 60)
        return True

    async def run(self, every_s: float = 30.0) -> None:
        while True:
            await asyncio.sleep(every_s)
            await self.check()
