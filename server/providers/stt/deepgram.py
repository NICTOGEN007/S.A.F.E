"""Deepgram (https://deepgram.com) speech-to-text.

Two ways in:
- ``transcribe(wav)``: a whole recording at once (prerecorded API).
- ``transcribe_stream(chunks)``: live, while you're still talking. The Pi
  streams audio as it records, Deepgram transcribes as it goes, and the text
  is ready moments after you stop. Deepgram bills live audio at its
  streaming rate, which is higher than the prerecorded rate.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
import time
from typing import AsyncIterator
from urllib.parse import urlencode

import httpx

from core import timing
from core.config import require_env


class DeepgramSTT:
    URL = "https://api.deepgram.com/v1/listen"
    WS_URL = "wss://api.deepgram.com/v1/listen"

    def __init__(
        self,
        http: httpx.AsyncClient,
        model: str = "nova-3",
        language: str = "en",
        api_key_env: str = "DEEPGRAM_API_KEY",
        ws_url: str | None = None,
        finalize_timeout_s: float = 3.0,
    ) -> None:
        self._http = http
        self._params = {"model": model, "language": language, "smart_format": "true"}
        self._api_key = require_env(api_key_env, "Deepgram API key")
        self._ws_url = ws_url or self.WS_URL
        self._finalize_timeout_s = finalize_timeout_s
        self._closing: set[asyncio.Task] = set()  # connections being closed in the background

    async def transcribe(self, wav_bytes: bytes) -> str:
        response = await self._http.post(
            self.URL,
            params=self._params,
            headers={"Authorization": f"Token {self._api_key}", "Content-Type": "audio/wav"},
            content=wav_bytes,
        )
        response.raise_for_status()
        channels = response.json()["results"]["channels"]
        return channels[0]["alternatives"][0]["transcript"].strip()

    async def transcribe_stream(self, audio: AsyncIterator[bytes], sample_rate: int) -> str:
        """``audio`` yields raw 16-bit mono PCM chunks until you stop talking.

        When the audio ends, a Finalize message makes Deepgram return the
        final text at once; the connection is then closed in the background
        so the answer doesn't wait for it. If no finalized result arrives
        within ``finalize_timeout_s``, it falls back to CloseStream and reads
        until Deepgram closes the connection."""
        from websockets.asyncio.client import connect
        from websockets.exceptions import ConnectionClosedOK

        params = {**self._params, "encoding": "linear16", "sample_rate": str(sample_rate), "channels": "1"}
        url = f"{self._ws_url}?{urlencode(params)}"
        parts: list[str] = []
        timing.mark("server", "connecting to Deepgram")
        started = time.monotonic()
        ws = await connect(url, additional_headers={"Authorization": f"Token {self._api_key}"},
                           open_timeout=10, max_size=None)
        timing.mark("server", f"connected to Deepgram in {time.monotonic() - started:.2f}s")
        finalized_at: list[float] = []  # when Finalize was sent

        async def send_audio() -> None:
            async for chunk in audio:
                await ws.send(chunk)
            timing.mark("server", "all audio sent to Deepgram; asking for the final text")
            await ws.send(json.dumps({"type": "Finalize"}))
            finalized_at.append(time.monotonic())

        sender = asyncio.create_task(send_audio())
        try:
            closing = False
            while True:
                try:
                    message = await asyncio.wait_for(ws.recv(), timeout=0.25)
                except asyncio.TimeoutError:
                    if sender.done() and sender.exception():
                        break  # reading the Pi's audio failed: surfaced below
                    if finalized_at and time.monotonic() - finalized_at[0] > self._finalize_timeout_s:
                        if closing:
                            break
                        # No finalized result: ask Deepgram to wrap up and close instead.
                        await ws.send(json.dumps({"type": "CloseStream"}))
                        closing = True
                        finalized_at[0] = time.monotonic()
                    continue
                except ConnectionClosedOK:
                    break
                if isinstance(message, bytes):
                    continue
                data = json.loads(message)
                if data.get("type") == "Results" and data.get("is_final"):
                    alternatives = (data.get("channel") or {}).get("alternatives") or [{}]
                    text = (alternatives[0].get("transcript") or "").strip()
                    if text:
                        parts.append(text)
                    timing.mark("server", f"Deepgram final text: {text!r}")
                    if data.get("from_finalize"):
                        break
            await sender  # surface errors from reading the Pi's audio
        finally:
            if not sender.done():
                sender.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await sender
            task = asyncio.create_task(self._close(ws))
            self._closing.add(task)
            task.add_done_callback(self._closing.discard)
        return " ".join(parts)

    @staticmethod
    async def _close(ws) -> None:
        with contextlib.suppress(Exception):
            await ws.send(json.dumps({"type": "CloseStream"}))
        with contextlib.suppress(Exception):
            await asyncio.wait_for(ws.close(), timeout=5)
