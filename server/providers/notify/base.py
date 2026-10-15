"""Interface for sending you a message outside the speaker (reminders, alerts)."""

from __future__ import annotations

from typing import Protocol


class Notifier(Protocol):
    async def send(self, text: str) -> None:
        """Deliver ``text`` to the user. Raise on failure."""
        ...
