"""Anthropic Claude via the official SDK.

With ``[search] provider = "builtin"``, Claude searches the web itself using
Anthropic's web search tool ($10 per 1,000 searches plus tokens).
"""

from __future__ import annotations

from typing import Any, Sequence

import anthropic

from core.config import require_env
from server.providers.llm.base import LLMReply, LLMRequestError, RunTool, TokenUsage, ToolSpec


def _usage(response: Any, fallback_model: str) -> TokenUsage:
    u = response.usage
    server = getattr(u, "server_tool_use", None)
    return TokenUsage(
        model=getattr(response, "model", None) or fallback_model,
        input_tokens=u.input_tokens or 0,
        output_tokens=u.output_tokens or 0,
        cache_read_tokens=getattr(u, "cache_read_input_tokens", None) or 0,
        cache_write_tokens=getattr(u, "cache_creation_input_tokens", None) or 0,
        web_searches=(getattr(server, "web_search_requests", None) or 0) if server else 0,
    )


class ClaudeLLM:
    def __init__(
        self,
        model: str = "claude-opus-5-5",
        effort: str = "low",
        max_tokens: int = 16000,
        api_key_env: str = "ANTHROPIC_API_KEY",
        refusal_fallbacks: bool = True,
        max_tool_steps: int = 8,
        web_search: dict[str, Any] | None = None,
        client: anthropic.AsyncAnthropic | None = None,
    ) -> None:
        """``web_search`` is set from ``[search.builtin]`` when built-in search is
        selected: ``{"version": ..., "max_uses": ..., "allowed_domains": [...], ...}``."""
        self._model = model
        self._effort = effort
        self._max_tokens = max_tokens
        self._fallbacks = refusal_fallbacks
        self._max_tool_steps = max_tool_steps
        self._web_search = None
        if web_search is not None:
            options = dict(web_search)
            version = options.pop("version", "web_search_20250305")
            self._web_search = {"type": version, "name": "web_search", **options}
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
        tool_list: list[dict] = []
        if tools and run_tool:
            tool_list = [{"name": t.name, "description": t.description, "input_schema": t.parameters} for t in tools]
        if self._web_search:
            tool_list.append(self._web_search)
        if tool_list:
            extra["tools"] = tool_list
        messages = list(messages)
        usage: list[TokenUsage] = []

        try:
            for _ in range(self._max_tool_steps + 1):
                response = await self._client.beta.messages.create(
                    model=self._model,
                    max_tokens=self._max_tokens,
                    system=system,
                    messages=messages,
                    output_config={"effort": self._effort},
                    **extra,
                )
                usage.append(_usage(response, self._model))
                if response.stop_reason == "refusal":
                    return LLMReply("", refused=True, usage=usage)
                if response.stop_reason == "pause_turn":
                    # A long server-side search paused; send it back unchanged to continue.
                    messages.append({"role": "assistant", "content": response.content})
                    continue
                tool_uses = [b for b in response.content if b.type == "tool_use"]
                if response.stop_reason != "tool_use" or not tool_uses or run_tool is None:
                    # Search answers arrive as several text blocks (one per citation): join without spaces.
                    text = "".join(b.text for b in response.content if b.type == "text").strip()
                    return LLMReply(text, usage=usage)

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
        except Exception as exc:
            if usage:
                raise LLMRequestError(f"Claude request failed: {exc}", usage) from exc
            raise
        raise LLMRequestError(f"Claude made more than {self._max_tool_steps} rounds of tool calls", usage)
