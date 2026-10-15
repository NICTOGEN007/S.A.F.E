"""Any server that speaks the OpenAI Chat Completions API.

That covers local models (Ollama, LM Studio, llama.cpp's llama-server, vLLM)
and hosted ones (OpenAI, Groq, OpenRouter, Together, Mistral, DeepSeek...).
Set ``base_url`` and ``model`` in secure.config.
"""

from __future__ import annotations

import os

import httpx

from server.providers.llm.base import LLMReply


class OpenAICompatibleLLM:
    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str = "https://api.openai.com/v1",
        model: str = "gpt-4o-mini",
        api_key_env: str | None = "OPENAI_API_KEY",
        max_tokens: int = 1024,
        temperature: float | None = None,
        timeout_s: float = 120.0,
    ) -> None:
        self._http = http
        self._url = base_url.rstrip("/") + "/chat/completions"
        self._model = model
        # Local servers usually need no key; leave api_key_env empty for them.
        self._api_key = os.environ.get(api_key_env, "") if api_key_env else ""
        self._max_tokens = max_tokens
        self._temperature = temperature
        self._timeout = timeout_s

    async def generate(self, system: str, messages: list[dict]) -> LLMReply:
        body: dict = {
            "model": self._model,
            "messages": [{"role": "system", "content": system}, *messages],
            "max_tokens": self._max_tokens,
        }
        if self._temperature is not None:
            body["temperature"] = self._temperature
        headers = {"Authorization": f"Bearer {self._api_key}"} if self._api_key else {}
        response = await self._http.post(self._url, json=body, headers=headers, timeout=self._timeout)
        response.raise_for_status()
        choice = response.json()["choices"][0]
        text = (choice["message"].get("content") or "").strip()
        return LLMReply(text, refused=choice.get("finish_reason") == "content_filter")


class OllamaLLM(OpenAICompatibleLLM):
    """Local models via Ollama (https://ollama.com): ``ollama pull llama3.2``."""

    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str = "http://127.0.0.1:11434/v1",
        model: str = "llama3.2",
        api_key_env: str | None = None,
        **options,
    ) -> None:
        super().__init__(http, base_url=base_url, model=model, api_key_env=api_key_env, **options)
