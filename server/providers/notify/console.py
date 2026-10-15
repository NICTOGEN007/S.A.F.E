"""Writes notifications to the server log. Useful for testing."""

from __future__ import annotations

import logging

log = logging.getLogger(__name__)


class ConsoleNotifier:
    async def send(self, text: str) -> None:
        log.info("NOTIFY: %s", text)
