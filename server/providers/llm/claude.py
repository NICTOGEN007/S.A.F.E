"""Anthropic Claude via the official SDK."""

from __future__ import annotations

import anthropic

from core.config import require_env
from server.providers.llm.base import LLMReply


class ClaudeLLM:
    def __init__(
        self,
        model: str = "claude-opus-5-5",
        effort: str = "low",
        max_tokens: int = 16000,
        api_key_env: str = "ANTHROPIC_API_KEY",
        refusal_fallbacks: bool = True,
        client: anthropic.AsyncAnthropic | None = None,
    ) -> None:
        self._model = model
        self._effort = effort
        self._max_tokens = max_tokens
        self._fallbacks = refusal_fallbacks
        self._client = client or anthropic.AsyncAnthropic(
            api_key=require_env(api_key_env, "Claude API key")
        )

    async def generate(self, system: str, messages: list[dict]) -> LLMReply:
        extra = {}
        if self._fallbacks:
            # Retry a declined request on a fallback model instead of failing.
            extra = {"betas": ["server-side-fallback-2026-07-01"], "fallbacks": "default"}
        response = await self._client.beta.messages.create(
            model=self._model,
            max_tokens=self._max_tokens,
            system=system,
            messages=messages,
            output_config={"effort": self._effort},
            **extra,
        )
        if response.stop_reason == "refusal":
            return LLMReply("", refused=True)
        text = " ".join(b.text for b in response.content if b.type == "text").strip()
        return LLMReply(text)
