"""Timing prints for finding what's slow. Off unless SECURE_TIMING=1
(``./start.sh --timing`` sets it for both the server and the client).

Each request (server) or turn (client) gets a stopwatch; ``mark`` prints how
long after its start something happened:

    16:30:01.734 [timing] server +0.41s  speech-to-text done: 'what time is it'

Lines carry the wall-clock time, so the server's and the client's lines can
be read together. At the end, ``summary`` prints how long each stage took.
"""

from __future__ import annotations

import contextvars
import os
import time
from datetime import datetime

ENABLED = os.environ.get("SECURE_TIMING", "").strip().lower() not in ("", "0", "false", "no", "off")
TAG = "[timing]"


class Stopwatch:
    def __init__(self, side: str, label: str) -> None:
        self.side = side
        self.started = time.monotonic()
        # When named stages happened (seconds since the start), for the summary.
        self.at: dict[str, float] = {}
        _print(f"{side} ---- {label} ----")

    def elapsed(self) -> float:
        return time.monotonic() - self.started

    def mark(self, what: str, key: str | None = None) -> None:
        now = self.elapsed()
        if key is not None:
            if key in self.at:  # keep the first time a stage happened
                key = None
            else:
                self.at[key] = now
        _print(f"{self.side} +{now:5.2f}s  {what}")

    def between(self, start: str, end: str) -> float | None:
        if start in self.at and end in self.at:
            return self.at[end] - self.at[start]
        return None

    def summary(self, parts: list[tuple[str, str, str]]) -> None:
        """``parts`` are (description, start stage, end stage); stages that
        didn't happen are skipped."""
        lines = []
        for description, start, end in parts:
            took = self.between(start, end)
            if took is not None:
                lines.append(f"{description} {took:.2f}s")
        if lines:
            _print(f"{self.side} SUMMARY  " + " | ".join(lines))


_current: contextvars.ContextVar[Stopwatch | None] = contextvars.ContextVar("secure_timing", default=None)
# Threads don't inherit context: they fall back to the latest stopwatch per side.
_latest: dict[str, Stopwatch] = {}


def begin(side: str, label: str) -> Stopwatch | None:
    """Start timing a request ("server") or a turn ("client")."""
    if not ENABLED:
        return None
    watch = Stopwatch(side, label)
    _current.set(watch)
    _latest[side] = watch
    return watch


def current(side: str) -> Stopwatch | None:
    if not ENABLED:
        return None
    watch = _current.get()
    return watch if watch is not None and watch.side == side else _latest.get(side)


def mark(side: str, what: str, key: str | None = None) -> None:
    watch = current(side)
    if watch is not None:
        watch.mark(what, key)


def note(side: str, what: str) -> None:
    """A line outside any request (e.g. at startup)."""
    if ENABLED:
        _print(f"{side} {what}")


def _print(text: str) -> None:
    print(f"{datetime.now().strftime('%H:%M:%S.%f')[:-3]} {TAG} {text}", flush=True)
