"""Interface every AI-model provider implements."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol


@dataclass
class LLMReply:
    text: str
    # True when the model declined to answer; the assistant says a polite
    # refusal and does not store the turn in memory.
    refused: bool = False


class LLMProvider(Protocol):
    async def generate(self, system: str, messages: list[dict]) -> LLMReply:
        """``messages`` alternate {"role": "user"|"assistant", "content": str},
        oldest first, ending with the user's latest message. Raise any
        exception on failure; the assistant turns it into a spoken apology."""
        ...
