"""Any server that speaks the OpenAI Chat Completions API.

That covers local models (Ollama, LM Studio, llama.cpp's llama-server, vLLM)
and hosted ones (OpenAI, Groq, OpenRouter, Together, Mistral, DeepSeek...).
Set ``base_url`` and ``model`` in secure.config.

Memory needs tool calling. Small local models are often unreliable at it; if
yours errors on tools, set ``tools = false`` (chat still works, memory won't).
"""

from __future__ import annotations

import json
import os
from typing import Sequence

import httpx

from server.providers.llm.base import LLMReply, LLMRequestError, RunTool, TokenUsage, ToolSpec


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

    async def _complete(self, body: dict, usage: list[TokenUsage]) -> dict:
        headers = {"Authorization": f"Bearer {self._api_key}"} if self._api_key else {}
        response = await self._http.post(self._url, json=body, headers=headers, timeout=self._timeout)
        response.raise_for_status()
        data = response.json()
        u = data.get("usage") or {}
        prompt = int(u.get("prompt_tokens") or 0)
        cached = int((u.get("prompt_tokens_details") or {}).get("cached_tokens") or 0)
        usage.append(TokenUsage(
            model=data.get("model") or self._model,
            input_tokens=prompt - cached,  # cached tokens are included in prompt_tokens here
            output_tokens=int(u.get("completion_tokens") or 0),
            cache_read_tokens=cached,
        ))
        return data["choices"][0]

    async def generate(
        self,
        system: str,
        messages: list[dict],
        tools: Sequence[ToolSpec] = (),
        run_tool: RunTool | None = None,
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
            return await self._loop(body, use_tools, run_tool, usage)
        except LLMRequestError:
            raise
        except Exception as exc:
            if usage:
                raise LLMRequestError(f"Model request failed: {exc}", usage) from exc
            raise

    async def _loop(self, body: dict, use_tools: bool, run_tool: RunTool | None, usage: list[TokenUsage]) -> LLMReply:
        for _ in range(self._max_tool_steps + 1):
            choice = await self._complete(body, usage)
            message = choice["message"]
            calls = message.get("tool_calls") or []
            if not calls or not use_tools:
                text = (message.get("content") or "").strip()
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
