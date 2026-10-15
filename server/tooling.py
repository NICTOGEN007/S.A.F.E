"""Tools the AI can call (memory, web search, spending), and the runner that
executes them for whichever AI provider is in use."""

from __future__ import annotations

import logging
import time
from dataclasses import dataclass
from typing import Any, Awaitable, Callable

from core import timing
from server.providers.llm.base import ToolResult, ToolSpec

log = logging.getLogger(__name__)


class ToolError(ValueError):
    """A tool refused a request; the message is shown to the AI."""


@dataclass
class Tool:
    spec: ToolSpec
    handler: Callable[[dict[str, Any]], Awaitable[str]]


def obj(properties: dict[str, Any], required: list[str]) -> dict[str, Any]:
    """JSON Schema for a tool's arguments."""
    return {"type": "object", "properties": properties, "required": required, "additionalProperties": False}


def string(description: str) -> dict[str, str]:
    return {"type": "string", "description": description}


class ToolRunner:
    def __init__(self, tools: list[Tool]) -> None:
        self._tools = {t.spec.name: t for t in tools}
        self.specs = [t.spec for t in tools]

    async def __call__(self, name: str, args: dict[str, Any]) -> ToolResult:
        tool = self._tools.get(name)
        if tool is None:
            return ToolResult(f"Unknown tool {name}.", is_error=True)
        timing.mark("server", f"tool {name} started")
        started = time.monotonic()
        try:
            text = await tool.handler(args)
            timing.mark("server", f"tool {name} finished in {time.monotonic() - started:.2f}s")
        except (KeyError, TypeError, ValueError) as exc:  # ToolError and MemoryActionError included
            detail = f"missing argument {exc}" if isinstance(exc, KeyError) else str(exc)
            log.info("Tool %s refused: %s", name, detail)
            return ToolResult(f"Error: {detail}", is_error=True)
        except Exception as exc:  # e.g. a memory file with a syntax error, a search API outage
            log.exception("Tool %s failed", name)
            return ToolResult(f"Error: {exc}", is_error=True)
        # Log the tool name only, not its arguments: they contain personal
        # data. Debug logging (opt-in) shows everything.
        log.info("Tool %s ran", name)
        log.debug("Tool %s %s -> %r", name, args, text)
        return ToolResult(text)
