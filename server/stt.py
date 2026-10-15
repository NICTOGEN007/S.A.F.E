"""Cloud speech-to-text. Each provider takes a WAV file's bytes and returns text."""

from __future__ import annotations

from typing import Protocol

import httpx

from server.config import Settings


class SpeechToText(Protocol):
    async def transcribe(self, wav_bytes: bytes) -> str: ...


class DeepgramSTT:
    URL = "https://api.deepgram.com/v1/listen"

    def __init__(self, api_key: str, model: str, client: httpx.AsyncClient) -> None:
        self._api_key = api_key
        self._model = model
        self._client = client

    async def transcribe(self, wav_bytes: bytes) -> str:
        response = await self._client.post(
            self.URL,
            params={"model": self._model, "language": "en", "smart_format": "true"},
            headers={"Authorization": f"Token {self._api_key}", "Content-Type": "audio/wav"},
            content=wav_bytes,
        )
        response.raise_for_status()
        channels = response.json()["results"]["channels"]
        return channels[0]["alternatives"][0]["transcript"].strip()


class OpenAISTT:
    URL = "https://api.openai.com/v1/audio/transcriptions"

    def __init__(self, api_key: str, model: str, client: httpx.AsyncClient) -> None:
        self._api_key = api_key
        self._model = model
        self._client = client

    async def transcribe(self, wav_bytes: bytes) -> str:
        response = await self._client.post(
            self.URL,
            headers={"Authorization": f"Bearer {self._api_key}"},
            data={"model": self._model, "language": "en"},
            files={"file": ("utterance.wav", wav_bytes, "audio/wav")},
        )
        response.raise_for_status()
        return response.json()["text"].strip()


def build_stt(settings: Settings, client: httpx.AsyncClient) -> SpeechToText:
    if settings.stt_provider == "openai":
        return OpenAISTT(settings.openai_api_key, settings.openai_stt_model, client)
    return DeepgramSTT(settings.deepgram_api_key, settings.deepgram_model, client)
