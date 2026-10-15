"""OpenAI text-to-speech (also works with OpenAI-compatible TTS servers)."""

from __future__ import annotations

import httpx

from core.config import require_env


class OpenAITTS:
    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str = "https://api.openai.com/v1",
        model: str = "gpt-4o-mini-tts",
        voice: str = "alloy",
        api_key_env: str | None = "OPENAI_API_KEY",
    ) -> None:
        self._http = http
        self._url = base_url.rstrip("/") + "/audio/speech"
        self._model = model
        self._voice = voice
        self._api_key = require_env(api_key_env, "text-to-speech API key") if api_key_env else ""

    async def synthesize(self, text: str) -> bytes | None:
        headers = {"Authorization": f"Bearer {self._api_key}"} if self._api_key else {}
        response = await self._http.post(
            self._url,
            headers=headers,
            json={"model": self._model, "voice": self._voice, "input": text, "response_format": "wav"},
        )
        response.raise_for_status()
        return response.content
