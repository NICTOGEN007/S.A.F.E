"""Repeats what you said. No AI and no API key: for testing the voice pipeline."""

from __future__ import annotations

from server.providers.llm.base import LLMReply


class EchoLLM:
    def __init__(self, prefix: str = "You said:") -> None:
        self._prefix = prefix

    async def generate(self, system: str, messages: list[dict], tools=(), run_tool=None) -> LLMReply:
        latest = messages[-1]["content"]
        # Drop the "[date time]" stamp the assistant adds to each message.
        spoken = latest.split("] ", 1)[-1] if latest.startswith("[") else latest
        return LLMReply(f"{self._prefix} {spoken}")
