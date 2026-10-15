"""Cloud text-to-speech. Returns WAV bytes the Pi can play without extra codecs."""

from __future__ import annotations

from typing import Protocol

import httpx

from server.config import Settings


class TextToSpeech(Protocol):
    async def synthesize(self, text: str) -> bytes: ...


class OpenAITTS:
    URL = "https://api.openai.com/v1/audio/speech"

    def __init__(self, api_key: str, model: str, voice: str, client: httpx.AsyncClient) -> None:
        self._api_key = api_key
        self._model = model
        self._voice = voice
        self._client = client

    async def synthesize(self, text: str) -> bytes:
        response = await self._client.post(
            self.URL,
            headers={"Authorization": f"Bearer {self._api_key}"},
            json={
                "model": self._model,
                "voice": self._voice,
                "input": text,
                "response_format": "wav",
            },
        )
        response.raise_for_status()
        return response.content


def build_tts(settings: Settings, client: httpx.AsyncClient) -> TextToSpeech:
    return OpenAITTS(
        settings.openai_api_key, settings.openai_tts_model, settings.openai_tts_voice, client
    )
