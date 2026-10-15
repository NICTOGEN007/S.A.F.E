"""Delivers due reminders: spoken on every connected Pi and sent through the
configured notifier (e.g. Telegram). Reminders that came due while the server
was down are delivered when it starts, marked as missed."""

from __future__ import annotations

import asyncio
import logging
from datetime import datetime, timedelta

from server.devices import DeviceHub
from server.memory.store import MemoryStore
from server.providers.notify.base import Notifier
from server.providers.tts.base import TTSProvider

log = logging.getLogger(__name__)

LATE_AFTER = timedelta(minutes=5)


class ReminderScheduler:
    def __init__(
        self,
        store: MemoryStore,
        hub: DeviceHub,
        tts: TTSProvider,
        notifier: Notifier,
        check_interval_s: float = 15.0,
    ) -> None:
        self._store = store
        self._hub = hub
        self._tts = tts
        self._notifier = notifier
        self._interval = check_interval_s

    async def run(self) -> None:
        while True:
            try:
                await self.tick()
            except Exception:
                log.exception("Reminder check failed")
            await asyncio.sleep(self._interval)

    @staticmethod
    def wording(reminder: dict, now: datetime) -> str:
        due = datetime.fromisoformat(reminder["due"])
        if now - due > LATE_AFTER:
            when = due.strftime("%I:%M %p").lstrip("0")
            if due.date() != now.date():
                when = due.strftime("%A at ") + when
            return f"Missed reminder from {when}: {reminder['text']}"
        return f"Reminder: {reminder['text']}"

    async def tick(self, now: datetime | None = None) -> None:
        now = now or self._store.now()
        for reminder in self._store.due_reminders(now):
            text = self.wording(reminder, now)
            delivered = 0
            if self._hub.devices:
                try:
                    audio = await self._tts.synthesize(text)
                except Exception:
                    log.exception("Text-to-speech failed for a reminder")
                    audio = None
                delivered += await self._hub.announce(text, audio)
            try:
                await self._notifier.send(text)
                delivered += 1
            except Exception as exc:
                log.warning("Notifier failed for reminder %s: %s", reminder["id"], exc)
            if delivered:
                await self._store.mark_delivered(reminder["id"], now)
            else:
                log.warning("Reminder %s not delivered anywhere; will retry", reminder["id"])
