"""Interface every AI-model provider implements."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable, Protocol, Sequence


@dataclass
class TokenUsage:
    """What one request to the model used, for the spending tracker."""

    model: str
    input_tokens: int = 0
    output_tokens: int = 0
    cache_read_tokens: int = 0
    cache_write_tokens: int = 0
    # Searches the model provider ran itself (e.g. Claude's built-in web search).
    web_searches: int = 0


@dataclass
class LLMReply:
    text: str
    # True when the model declined to answer; the assistant says a polite
    # refusal and does not store the turn in memory.
    refused: bool = False
    # One entry per request made to the model. Leave empty if unknown; the
    # spending tracker then counts this provider as free.
    usage: list[TokenUsage] = field(default_factory=list)


class LLMRequestError(RuntimeError):
    """Raised when a generate() call fails partway; carries what was already
    used so it is still counted."""

    def __init__(self, message: str, usage: list[TokenUsage]) -> None:
        super().__init__(message)
        self.usage = usage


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

# Receives the answer's text as it is generated, piece by piece.
OnText = Callable[[str], Awaitable[None]]


class LLMProvider(Protocol):
    async def generate(
        self,
        system: str,
        messages: list[dict],
        tools: Sequence[ToolSpec] = (),
        run_tool: RunTool | None = None,
        on_text: OnText | None = None,
    ) -> LLMReply:
        """``messages`` alternate {"role": "user"|"assistant", "content": str},
        oldest first, ending with the user's latest message.

        If ``tools`` are given, the provider lets the model call them: for each
        call it awaits ``run_tool(name, args)``, feeds the result back to the
        model, and repeats until the model gives a final answer. Providers that
        can't do tool calling may ignore ``tools`` (memory features then won't
        work, but conversation will).

        Fill ``LLMReply.usage`` so spending caps can count the cost.

        Streaming is optional: a provider that accepts ``on_text`` awaits it
        with each new piece of the answer as it arrives, so the Pi can start
        speaking early. ``LLMReply.text`` must still hold the whole answer.
        Providers without an ``on_text`` parameter are called without it and
        their answer is spoken once complete.

        Raise any exception on failure; the assistant turns it into a spoken
        apology. To have tokens already spent counted, raise
        ``LLMRequestError(message, usage)`` from the original exception."""
        ...
