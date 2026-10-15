"""Anthropic Claude via the official SDK."""

from __future__ import annotations

from typing import Sequence

import anthropic

from core.config import require_env
from server.providers.llm.base import LLMReply, RunTool, ToolSpec


class ClaudeLLM:
    def __init__(
        self,
        model: str = "claude-opus-5-5",
        effort: str = "low",
        max_tokens: int = 16000,
        api_key_env: str = "ANTHROPIC_API_KEY",
        refusal_fallbacks: bool = True,
        max_tool_steps: int = 8,
        client: anthropic.AsyncAnthropic | None = None,
    ) -> None:
        self._model = model
        self._effort = effort
        self._max_tokens = max_tokens
        self._fallbacks = refusal_fallbacks
        self._max_tool_steps = max_tool_steps
        self._client = client or anthropic.AsyncAnthropic(
            api_key=require_env(api_key_env, "Claude API key")
        )

    async def generate(
        self,
        system: str,
        messages: list[dict],
        tools: Sequence[ToolSpec] = (),
        run_tool: RunTool | None = None,
    ) -> LLMReply:
        extra: dict = {}
        if self._fallbacks:
            # Retry a declined request on a fallback model instead of failing.
            extra = {"betas": ["server-side-fallback-2026-07-01"], "fallbacks": "default"}
        if tools and run_tool:
            extra["tools"] = [
                {"name": t.name, "description": t.description, "input_schema": t.parameters} for t in tools
            ]
        messages = list(messages)

        for _ in range(self._max_tool_steps + 1):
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
            tool_uses = [b for b in response.content if b.type == "tool_use"]
            if response.stop_reason != "tool_use" or not tool_uses or run_tool is None:
                text = " ".join(b.text for b in response.content if b.type == "text").strip()
                return LLMReply(text)

            # Append the whole response unchanged (thinking blocks included),
            # then every tool result in a single user message.
            messages.append({"role": "assistant", "content": response.content})
            results = []
            for block in tool_uses:
                result = await run_tool(block.name, dict(block.input))
                entry = {"type": "tool_result", "tool_use_id": block.id, "content": result.text}
                if result.is_error:
                    entry["is_error"] = True
                results.append(entry)
            messages.append({"role": "user", "content": results})
        raise RuntimeError(f"Claude made more than {self._max_tool_steps} rounds of tool calls")
