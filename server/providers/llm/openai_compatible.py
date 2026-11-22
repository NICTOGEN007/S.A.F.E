"""Any server that speaks the OpenAI Chat Completions API.

That covers local models (Ollama, LM Studio, llama.cpp's llama-server, vLLM)
and hosted ones (OpenAI, Groq, OpenRouter, Together, Mistral, DeepSeek...).
Set ``base_url`` and ``model`` in secure.config.

Memory needs tool calling. Small local models are often unreliable at it; if
yours errors on tools, set ``tools = false`` (chat still works, memory won't).

Replies are streamed so the Pi can start speaking after the first sentence;
set ``stream = false`` for a server that can't stream.
"""

from __future__ import annotations

import asyncio
import json
import os
import time
from typing import Any, Sequence

import httpx

from core import timing
from server.providers.llm.base import LLMReply, LLMRequestError, OnText, RunTool, TokenUsage, ToolSpec



def _error_text(error) -> str:
    return str(error.get("message", error)) if isinstance(error, dict) else str(error)


def _raise_for_status(response: httpx.Response) -> None:
    """Like raise_for_status, but keeps the server's explanation (e.g. Ollama's
    "model not found"), which is usually the useful part."""
    if not response.is_error:
        return
    try:
        data = response.json()
        detail = _error_text(data.get("error") or response.text) if isinstance(data, dict) else response.text
    except ValueError:
        detail = response.text
    raise httpx.HTTPStatusError(
        f"{response.status_code} from {response.request.url}: {detail.strip()[:500]}",
        request=response.request, response=response,
    )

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
        tools: bool = True,
        max_tool_steps: int = 8,
        stream: bool = True,
    ) -> None:
        self._http = http
        self._url = base_url.rstrip("/") + "/chat/completions"
        self._model = model
        # Local servers usually need no key; leave api_key_env empty for them.
        self._api_key = os.environ.get(api_key_env, "") if api_key_env else ""
        self._max_tokens = max_tokens
        self._temperature = temperature
        self._timeout = timeout_s
        self._tools_enabled = tools
        self._max_tool_steps = max_tool_steps
        self._stream = stream

    def _headers(self) -> dict[str, str]:
        return {"Authorization": f"Bearer {self._api_key}"} if self._api_key else {}

    def _usage(self, data: dict[str, Any]) -> TokenUsage:
        u = data.get("usage") or {}
        prompt = int(u.get("prompt_tokens") or 0)
        cached = int((u.get("prompt_tokens_details") or {}).get("cached_tokens") or 0)
        return TokenUsage(
            model=data.get("model") or self._model,
            input_tokens=prompt - cached,  # cached tokens are included in prompt_tokens here
            output_tokens=int(u.get("completion_tokens") or 0),
            cache_read_tokens=cached,
        )

    async def _complete(self, body: dict, usage: list[TokenUsage], on_text: OnText | None = None) -> dict:
        """One request; returns the first choice ({"message": ..., "finish_reason": ...})."""
        n = len(usage) + 1
        timing.mark("server", f"AI request #{n} sent to {self._model} ({len(body['messages'])} messages, "
                              f"{len(body.get('tools', []))} tools)")
        if on_text is not None and self._stream:
            return await self._complete_streamed(body, usage, on_text)
        response = await self._http.post(self._url, json=body, headers=self._headers(), timeout=self._timeout)
        _raise_for_status(response)
        data = response.json()
        usage.append(self._usage(data))
        u = usage[-1]
        timing.mark("server", f"AI request #{n} done (not streamed): {u.input_tokens} prompt tokens, "
                              f"{u.output_tokens} answer tokens")
        return data["choices"][0]

    async def _complete_streamed(self, body: dict, usage: list[TokenUsage], on_text: OnText) -> dict:
        """Streams the answer's text to ``on_text`` and rebuilds the full
        message, including tool calls, which arrive in pieces."""
        request = {**body, "stream": True, "stream_options": {"include_usage": True}}
        content: list[str] = []
        calls: dict[int, dict] = {}
        finish_reason = None
        model, last_usage = None, None
        n, first_token = len(usage) + 1, None
        async with self._http.stream("POST", self._url, json=request, headers=self._headers(),
                                     timeout=self._timeout) as response:
            if response.is_error:
                await response.aread()
                _raise_for_status(response)
            timing.mark("server", f"AI request #{n}: response started")
            async for line in response.aiter_lines():
                if not line.startswith("data:"):
                    continue
                payload = line[5:].strip()
                if payload == "[DONE]":
                    break
                data = json.loads(payload)
                if data.get("error"):  # e.g. Ollama failing partway through
                    raise RuntimeError(f"The AI model reported an error: {_error_text(data['error'])}")
                model = data.get("model") or model
                if data.get("usage"):
                    last_usage = data
                for choice in data.get("choices") or []:
                    delta = choice.get("delta") or {}
                    if first_token is None and (delta.get("content") or delta.get("tool_calls")):
                        first_token = time.monotonic()
                        timing.mark("server", f"AI request #{n}: first token (the model has read the prompt)")
                    if delta.get("content"):
                        content.append(delta["content"])
                        await on_text(delta["content"])
                    for i, part in enumerate(delta.get("tool_calls") or []):
                        call = calls.setdefault(part.get("index", i), {
                            "id": None, "type": "function", "function": {"name": "", "arguments": ""}})
                        call["id"] = part.get("id") or call["id"]
                        function = part.get("function") or {}
                        call["function"]["name"] += function.get("name") or ""
                        call["function"]["arguments"] += function.get("arguments") or ""
                    finish_reason = choice.get("finish_reason") or finish_reason
        usage.append(self._usage(last_usage or {"model": model}))
        if timing.ENABLED:
            u = usage[-1]
            rate = ""
            if first_token is not None and u.output_tokens > 1:
                took = time.monotonic() - first_token
                rate = f", {u.output_tokens / took:.0f} tokens/s" if took > 0.1 else ""
            names = ", ".join(c["function"]["name"] for c in calls.values())
            timing.mark("server", f"AI request #{n} done: {u.input_tokens} prompt tokens, {u.output_tokens} "
                                  f"answer tokens{rate}" + (f"; it wants to use: {names}" if names else ""))
        message: dict = {"role": "assistant", "content": "".join(content) or None}
        if calls:
            message["tool_calls"] = [calls[i] for i in sorted(calls)]
            for n, call in enumerate(message["tool_calls"]):
                call["id"] = call["id"] or f"call_{n}"
        return {"message": message, "finish_reason": finish_reason}

    async def generate(
        self,
        system: str,
        messages: list[dict],
        tools: Sequence[ToolSpec] = (),
        run_tool: RunTool | None = None,
        on_text: OnText | None = None,
    ) -> LLMReply:
        body: dict = {
            "model": self._model,
            "messages": [{"role": "system", "content": system}, *messages],
            "max_tokens": self._max_tokens,
        }
        if self._temperature is not None:
            body["temperature"] = self._temperature
        use_tools = bool(tools and run_tool and self._tools_enabled)
        if use_tools:
            body["tools"] = [
                {"type": "function", "function": {"name": t.name, "description": t.description, "parameters": t.parameters}}
                for t in tools
            ]

        usage: list[TokenUsage] = []
        try:
            return await self._loop(body, use_tools, run_tool, usage, on_text)
        except asyncio.CancelledError as exc:
            exc.llm_usage = usage  # interrupted: count what was used so far
            raise
        except LLMRequestError:
            raise
        except Exception as exc:
            if usage:
                raise LLMRequestError(f"Model request failed: {exc}", usage) from exc
            raise

    async def _loop(self, body: dict, use_tools: bool, run_tool: RunTool | None, usage: list[TokenUsage],
                    on_text: OnText | None = None) -> LLMReply:
        spoken: list[str] = []
        for _ in range(self._max_tool_steps + 1):
            choice = await self._complete(body, usage, on_text)
            message = choice["message"]
            calls = message.get("tool_calls") or []
            if message.get("content"):
                spoken.append(message["content"])
            if not calls or not use_tools:
                # With streaming, any text said before a tool call is part of the answer too.
                text = ("".join(spoken) if on_text and self._stream else message.get("content") or "").strip()
                return LLMReply(text, refused=choice.get("finish_reason") == "content_filter", usage=usage)

            body["messages"].append({"role": "assistant", "content": message.get("content"), "tool_calls": calls})
            for call in calls:
                function = call.get("function", {})
                try:
                    args = json.loads(function.get("arguments") or "{}")
                    result = await run_tool(function.get("name", ""), args if isinstance(args, dict) else {})
                    content = result.text if not result.is_error else f"ERROR: {result.text}"
                except json.JSONDecodeError:
                    content = "ERROR: the arguments were not valid JSON."
                body["messages"].append({"role": "tool", "tool_call_id": call.get("id"), "content": content})
        raise LLMRequestError(f"The model made more than {self._max_tool_steps} rounds of tool calls", usage)


class OllamaLLM(OpenAICompatibleLLM):
    """Local models via Ollama (https://ollama.com): ``ollama pull qwen2.5:7b``.
    See docs/local-llm.md for choosing a model and Ollama settings."""

    def __init__(
        self,
        http: httpx.AsyncClient,
        base_url: str = "http://127.0.0.1:11434/v1",
        model: str = "qwen2.5:7b",
        api_key_env: str | None = None,
        **options,
    ) -> None:
        super().__init__(http, base_url=base_url, model=model, api_key_env=api_key_env, **options)
        self._native = base_url.rstrip("/").removesuffix("/v1")

    async def unload(self) -> None:
        """Frees the model's GPU memory now (Ollama would otherwise wait for its own keep-alive)."""
        response = await self._http.post(
            f"{self._native}/api/generate", json={"model": self._model, "keep_alive": 0}, timeout=30.0,
        )
        response.raise_for_status()
