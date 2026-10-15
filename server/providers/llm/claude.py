"""Anthropic Claude via the official SDK.

With ``[search] provider = "builtin"``, Claude searches the web itself using
Anthropic's web search tool ($10 per 1,000 searches plus tokens).

When the server streams replies, the answer is streamed so the Pi can start
speaking the first sentence early. With refusal fallbacks on, a request
declined mid-answer is continued by the fallback model on the same stream;
text already streamed is never taken back.
"""

from __future__ import annotations

import asyncio
from typing import Any, Sequence

import anthropic

from core import timing
from core.config import require_env
from server.providers.llm.base import LLMReply, LLMRequestError, OnText, RunTool, TokenUsage, ToolSpec

# Content types the model produces that are safe to send back after a
# fallback switched models mid-answer (see _echo_content).
_KEEP_BEFORE_FALLBACK = {"text"}


def _usage(response: Any, fallback_model: str) -> TokenUsage:
    u = response.usage
    server = getattr(u, "server_tool_use", None)
    return TokenUsage(
        model=getattr(response, "model", None) or fallback_model,
        input_tokens=getattr(u, "input_tokens", None) or 0,
        output_tokens=getattr(u, "output_tokens", None) or 0,
        cache_read_tokens=getattr(u, "cache_read_input_tokens", None) or 0,
        cache_write_tokens=getattr(u, "cache_creation_input_tokens", None) or 0,
        web_searches=(getattr(server, "web_search_requests", None) or 0) if server else 0,
    )


def _split_at_fallback(content: list) -> tuple[list, list]:
    """(blocks before the last fallback boundary, blocks after it)."""
    boundary = max((i for i, b in enumerate(content) if b.type == "fallback"), default=-1)
    return content[:boundary + 1], content[boundary + 1:]


def _echo_content(content: list) -> list:
    """The assistant content to send back on the next request. After a
    mid-answer fallback, blocks the declined model produced before the
    boundary are dropped except text and complete server-tool pairs."""
    before, after = _split_at_fallback(content)
    if not before:
        return list(content)
    result_ids = {getattr(b, "tool_use_id", None) for b in before if b.type.endswith("_tool_result")}
    kept = []
    for b in before:
        if b.type in _KEEP_BEFORE_FALLBACK or b.type.endswith("_tool_result"):
            kept.append(b)
        elif b.type == "server_tool_use" and b.id in result_ids:
            kept.append(b)
    return kept + list(after)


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

    async def _request(self, params: dict, on_text: OnText | None, live: list) -> Any:
        """One request to the API, streamed if ``on_text`` is given. ``live``
        holds the open stream, so a cancelled request can still be counted."""
        timing.mark("server", f"AI request sent to {self._model} ({len(params['messages'])} messages)")
        if on_text is None:
            response = await self._client.beta.messages.create(**params)
        else:
            async with self._client.beta.messages.stream(**params) as stream:
                live.append(stream)
                async for event in stream:
                    if event.type == "text" and event.text:
                        await on_text(event.text)
                live.remove(stream)
                response = await stream.get_final_message()
        if timing.ENABLED:
            u = response.usage
            timing.mark("server", f"AI request done: {u.input_tokens} prompt tokens, {u.output_tokens} "
                                  f"answer tokens, stop: {response.stop_reason}")
        return response

    async def generate(
        self,
        system: str,
        messages: list[dict],
        tools: Sequence[ToolSpec] = (),
        run_tool: RunTool | None = None,
        on_text: OnText | None = None,
    ) -> LLMReply:
        params: dict = {
            "model": self._model,
            "max_tokens": self._max_tokens,
            "system": system,
            "output_config": {"effort": self._effort},
        }
        if self._fallbacks:
            # Retry a declined request on a fallback model instead of failing.
            params.update(betas=["server-side-fallback-2026-07-01"], fallbacks="default")
        tool_list: list[dict] = []
        if tools and run_tool:
            tool_list = [{"name": t.name, "description": t.description, "input_schema": t.parameters} for t in tools]
        if self._web_search:
            tool_list.append(self._web_search)
        if tool_list:
            params["tools"] = tool_list
        messages = list(messages)
        usage: list[TokenUsage] = []
        live: list = []
        text_parts: list[str] = []

        try:
            for _ in range(self._max_tool_steps + 1):
                response = await self._request({**params, "messages": messages}, on_text, live)
                usage.append(_usage(response, self._model))
                text_parts += [b.text for b in response.content if b.type == "text"]
                if response.stop_reason == "refusal":
                    return LLMReply("".join(text_parts).strip(), refused=True, usage=usage)
                if response.stop_reason == "pause_turn":
                    # A long server-side search paused; send it back unchanged to continue.
                    messages.append({"role": "assistant", "content": _echo_content(response.content)})
                    continue
                # Only tool calls made after any fallback boundary are run.
                tool_uses = [b for b in _split_at_fallback(response.content)[1] if b.type == "tool_use"]
                if response.stop_reason != "tool_use" or not tool_uses or run_tool is None:
                    # Search answers arrive as several text blocks (one per citation): join without spaces.
                    return LLMReply("".join(text_parts).strip(), usage=usage)

                # Append the response (thinking blocks included), then every
                # tool result in a single user message.
                messages.append({"role": "assistant", "content": _echo_content(response.content)})
                results = []
                for block in tool_uses:
                    result = await run_tool(block.name, dict(block.input))
                    entry = {"type": "tool_result", "tool_use_id": block.id, "content": result.text}
                    if result.is_error:
                        entry["is_error"] = True
                    results.append(entry)
                messages.append({"role": "user", "content": results})
        except asyncio.CancelledError as exc:
            # Interrupted (the user spoke over the reply): report what was used so far.
            for stream in live:
                try:
                    usage.append(_usage(stream.current_message_snapshot, self._model))
                except Exception:
                    pass
            exc.llm_usage = usage
            raise
        except Exception as exc:
            if usage:
                raise LLMRequestError(f"Claude request failed: {exc}", usage) from exc
            raise
        raise LLMRequestError(f"Claude made more than {self._max_tool_steps} rounds of tool calls", usage)
