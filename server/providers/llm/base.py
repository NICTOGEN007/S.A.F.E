"""Interface every AI-model provider implements."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Awaitable, Callable, Protocol, Sequence


@dataclass
class LLMReply:
    text: str
    # True when the model declined to answer; the assistant says a polite
    # refusal and does not store the turn in memory.
    refused: bool = False


@dataclass(frozen=True)
class ToolSpec:
    """A function the model may call. ``parameters`` is a JSON Schema object."""

    name: str
    description: str
    parameters: dict[str, Any]


@dataclass
class ToolResult:
    text: str
    is_error: bool = False


# Runs one tool call: (tool name, parsed arguments) -> result to show the model.
RunTool = Callable[[str, dict[str, Any]], Awaitable[ToolResult]]


class LLMProvider(Protocol):
    async def generate(
        self,
        system: str,
        messages: list[dict],
        tools: Sequence[ToolSpec] = (),
        run_tool: RunTool | None = None,
    ) -> LLMReply:
        """``messages`` alternate {"role": "user"|"assistant", "content": str},
        oldest first, ending with the user's latest message.

        If ``tools`` are given, the provider lets the model call them: for each
        call it awaits ``run_tool(name, args)``, feeds the result back to the
        model, and repeats until the model gives a final answer. Providers that
        can't do tool calling may ignore ``tools`` (memory features then won't
        work, but conversation will).

        Raise any exception on failure; the assistant turns it into a spoken
        apology."""
        ...
