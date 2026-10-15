"""OpenAI-style /audio/transcriptions endpoints (OpenAI, Groq, local servers)."""

from __future__ import annotations

import httpx

from core.config import require_env


class OpenAISTT:
    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str = "https://api.openai.com/v1",
        model: str = "gpt-4o-mini-transcribe",
        language: str = "en",
        api_key_env: str | None = "OPENAI_API_KEY",
    ) -> None:
        self._http = http
        self._url = base_url.rstrip("/") + "/audio/transcriptions"
        self._data = {"model": model, "language": language}
        self._api_key = require_env(api_key_env, "speech-to-text API key") if api_key_env else ""

    async def transcribe(self, wav_bytes: bytes) -> str:
        headers = {"Authorization": f"Bearer {self._api_key}"} if self._api_key else {}
        response = await self._http.post(
            self._url,
            headers=headers,
            data=self._data,
            files={"file": ("utterance.wav", wav_bytes, "audio/wav")},
        )
        response.raise_for_status()
        return response.json()["text"].strip()


class GroqSTT(OpenAISTT):
    """Groq's hosted Whisper (https://console.groq.com): fast, with a free tier."""

    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str = "https://api.groq.com/openai/v1",
        model: str = "whisper-large-v3-turbo",
        language: str = "en",
        api_key_env: str = "GROQ_API_KEY",
    ) -> None:
        super().__init__(http, base_url=base_url, model=model, language=language, api_key_env=api_key_env)

