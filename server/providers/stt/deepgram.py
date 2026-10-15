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
from typing import AsyncIterator
from urllib.parse import urlencode

import httpx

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
    ) -> None:
        self._http = http
        self._params = {"model": model, "language": language, "smart_format": "true"}
        self._api_key = require_env(api_key_env, "Deepgram API key")
        self._ws_url = ws_url or self.WS_URL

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
        """``audio`` yields raw 16-bit mono PCM chunks until you stop talking."""
        from websockets.asyncio.client import connect

        params = {**self._params, "encoding": "linear16", "sample_rate": str(sample_rate), "channels": "1"}
        url = f"{self._ws_url}?{urlencode(params)}"
        parts: list[str] = []
        async with connect(url, additional_headers={"Authorization": f"Token {self._api_key}"},
                           open_timeout=10, max_size=None) as ws:

            async def send_audio() -> None:
                async for chunk in audio:
                    await ws.send(chunk)
                # Deepgram sends its last results, then closes the connection.
                await ws.send(json.dumps({"type": "CloseStream"}))

            sender = asyncio.create_task(send_audio())
            try:
                async for message in ws:
                    if isinstance(message, bytes):
                        continue
                    data = json.loads(message)
                    if data.get("type") == "Results" and data.get("is_final"):
                        alternatives = (data.get("channel") or {}).get("alternatives") or [{}]
                        text = (alternatives[0].get("transcript") or "").strip()
                        if text:
                            parts.append(text)
                await sender  # surface errors from reading the Pi's audio
            finally:
                if not sender.done():
                    sender.cancel()
                    with contextlib.suppress(asyncio.CancelledError):
                        await sender
        return " ".join(parts)
