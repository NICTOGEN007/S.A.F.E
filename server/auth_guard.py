"""Slows down people guessing the device token.

The server can sit on the public internet (the phone reaches it through a
DuckDNS name), so a wrong token must get expensive. After ``max_failures``
wrong tokens from one address within ``window_s`` seconds, that address is
turned away for ``lockout_s`` seconds without its token even being looked at.
A correct token clears the address's record.
"""

from __future__ import annotations

import ipaddress
import time
from typing import Callable

from fastapi import WebSocket

# Remembering every address that ever failed would let a flood use up memory.
MAX_TRACKED = 10_000


class AuthGuard:
    def __init__(
        self,
        max_failures: int = 5,
        window_s: float = 600.0,
        lockout_s: float = 900.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._max = max_failures
        self._window = window_s
        self._lockout = lockout_s
        self._clock = clock
        # address -> times of recent failures; blocked_until holds the lockouts.
        self._failures: dict[str, list[float]] = {}
        self._blocked_until: dict[str, float] = {}

    def blocked(self, address: str) -> bool:
        until = self._blocked_until.get(address)
        if until is None:
            return False
        if self._clock() >= until:
            del self._blocked_until[address]
            self._failures.pop(address, None)
            return False
        return True

    def record_failure(self, address: str) -> None:
        now = self._clock()
        recent = [t for t in self._failures.get(address, []) if now - t < self._window]
        recent.append(now)
        self._failures[address] = recent
        if len(recent) >= self._max:
            self._blocked_until[address] = now + self._lockout
        if len(self._failures) > MAX_TRACKED:
            self._prune(now)

    def record_success(self, address: str) -> None:
        self._failures.pop(address, None)
        self._blocked_until.pop(address, None)

    def _prune(self, now: float) -> None:
        for address in [a for a, until in self._blocked_until.items() if now >= until]:
            del self._blocked_until[address]
        for address in [a for a, times in self._failures.items() if not times or now - times[-1] >= self._window]:
            del self._failures[address]
        # Still over: drop the oldest records rather than grow without bound.
        while len(self._failures) > MAX_TRACKED:
            oldest = next(iter(self._failures))
            del self._failures[oldest]
            self._blocked_until.pop(oldest, None)


def client_address(websocket: WebSocket) -> str:
    """Who is really connecting. Behind Caddy every connection comes from
    127.0.0.1, so there the address Caddy appended to X-Forwarded-For is used.
    The header is believed only when the direct peer is this machine, and only
    its last entry (the one our own proxy added), because anyone can send
    their own header."""
    peer = websocket.client.host if websocket.client else "unknown"
    try:
        local = ipaddress.ip_address(peer).is_loopback
    except ValueError:
        local = False
    if local:
        forwarded = websocket.headers.get("x-forwarded-for", "")
        last = forwarded.split(",")[-1].strip()
        if last:
            return last
    return peer
