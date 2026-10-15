"""Connected Pis. Each device's sends are serialized so a reminder pushed by
the scheduler can't land between a reply and its audio."""

from __future__ import annotations

import asyncio
import logging

from fastapi import WebSocket

log = logging.getLogger(__name__)


class Device:
    def __init__(self, websocket: WebSocket) -> None:
        self._ws = websocket
        self._lock = asyncio.Lock()

    async def send_json(self, message: dict) -> None:
        async with self._lock:
            await self._ws.send_json(message)

    async def send_spoken(self, kind: str, text: str, audio: bytes | None) -> None:
        """Send {"type": kind, "text", "audio": bool}, then the WAV if any.
        The pair is sent even if the caller is cancelled midway (the user
        interrupted), so the Pi never gets a header without its audio."""
        async def send_pair() -> None:
            async with self._lock:
                await self._ws.send_json({"type": kind, "text": text, "audio": bool(audio)})
                if audio:
                    await self._ws.send_bytes(audio)

        await asyncio.shield(send_pair())


class DeviceHub:
    def __init__(self) -> None:
        self.devices: set[Device] = set()

    def add(self, device: Device) -> None:
        self.devices.add(device)

    def remove(self, device: Device) -> None:
        self.devices.discard(device)

    async def announce(self, text: str, audio: bytes | None) -> int:
        """Push an announcement to every connected Pi; returns how many got it."""
        delivered = 0
        for device in list(self.devices):
            try:
                await device.send_spoken("announcement", text, audio)
                delivered += 1
            except Exception as exc:
                log.warning("Could not reach a device: %s", exc)
        return delivered
