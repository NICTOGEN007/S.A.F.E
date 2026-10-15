"""Deepgram (https://deepgram.com) prerecorded transcription."""

from __future__ import annotations

import httpx

from core.config import require_env


class DeepgramSTT:
    URL = "https://api.deepgram.com/v1/listen"

    def __init__(
        self,
        http: httpx.AsyncClient,
        model: str = "nova-3",
        language: str = "en",
        api_key_env: str = "DEEPGRAM_API_KEY",
    ) -> None:
        self._http = http
        self._params = {"model": model, "language": language, "smart_format": "true"}
        self._api_key = require_env(api_key_env, "Deepgram API key")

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
