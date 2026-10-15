"""The assistant's brain: prompt, memory and timekeeping around whichever AI
model is configured. Knows nothing about Claude, Gemini or local models —
those are providers in server/providers/llm/."""

from __future__ import annotations

import asyncio
import inspect
import logging
from datetime import datetime
from typing import TYPE_CHECKING, Sequence

from core import timing
from server.memory.store import MemoryStore
from server.memory.tools import MEMORY_INSTRUCTIONS, build_memory_tools, facts_block
from server.providers.llm.base import LLMProvider, LLMReply, LLMRequestError, OnText
from server.settings import ServerSettings
from server.tooling import Tool, ToolRunner

if TYPE_CHECKING:
    from server.budget import Budget

log = logging.getLogger(__name__)

SYSTEM_PROMPT = """\
You are {name}, a personal voice assistant. Everything you write is \
converted to speech and played through a small speaker, so:
- Answer in one to three short sentences unless the user asks for more detail.
- Use plain spoken English: no markdown, bullet points, headings, emoji, URLs or code.
- Write numbers, dates and times the way a person would say them aloud.
- If you did not catch or understand the request, ask a brief clarifying question.
- If you do not know something, say so instead of guessing.
Each user message starts with the current local date and time in square brackets; \
use it to resolve words like "today", "tomorrow" or "in two hours"."""

FALLBACK_REPLY = "Sorry, I can't help with that one."
ERROR_REPLY = "Sorry, I'm having trouble thinking right now. Please try again in a moment."


class Agent:
    def __init__(
        self,
        llm: LLMProvider,
        settings: ServerSettings,
        memory: MemoryStore | None = None,
        budget: "Budget | None" = None,
        tools: Sequence[Tool] = (),
        instructions: str = "",
    ) -> None:
        """Without ``memory`` the agent is stateless (used by tools/check_setup.py).
        ``tools`` and ``instructions`` add abilities such as web search."""
        self._llm = llm
        self._settings = settings
        self._memory = memory
        self._budget = budget
        base = settings.system_prompt or SYSTEM_PROMPT.format(name=settings.assistant_name)
        self._base_system = base + (MEMORY_INSTRUCTIONS if memory else "") + instructions
        all_tools = (build_memory_tools(memory) if memory else []) + list(tools)
        self._tools = ToolRunner(all_tools) if all_tools else None
        # Providers that accept on_text can stream their answer.
        self._streams = "on_text" in inspect.signature(llm.generate).parameters
        # One conversation shared by all devices: handle one request at a time.
        self._lock = asyncio.Lock()

    def _now_prefix(self) -> str:
        now = datetime.now(self._settings.tz)
        return f"[{now.strftime('%A, %d %B %Y, %I:%M %p')} {self._settings.timezone}]"

    async def reply(self, user_text: str, on_text: OnText | None = None) -> str:
        """Answer ``user_text``; returns everything to be spoken.

        With ``on_text``, the answer is passed to it piece by piece as the AI
        model writes it (if the provider can stream), including any apology
        appended when the model fails or declines partway. If the task is
        cancelled (the user interrupted), the part already spoken is saved to
        the conversation and CancelledError is re-raised."""
        spoken: list[str] = []

        async def say(piece: str) -> None:
            if not spoken:
                timing.mark("server", "AI's first words arrived", "first_words")
            spoken.append(piece)
            if on_text:
                await on_text(piece)

        async def finish(text: str) -> str:
            """Speak ``text`` after whatever was already streamed."""
            await say(f" {text}" if spoken else text)
            return "".join(spoken).strip()

        async with self._lock:
            stamped = f"{self._now_prefix()} {user_text}"
            history = self._memory.conversation_messages() if self._memory else []
            system = self._base_system + (facts_block(self._memory) if self._memory else "")
            if self._budget and (limit := self._budget.limit_message()):
                return await finish(limit)
            kwargs: dict = {"tools": self._tools.specs if self._tools else (), "run_tool": self._tools}
            timing.mark("server", f"prompt ready: {len(history)} earlier messages today, "
                                  f"{len(self._memory.facts()) if self._memory else 0} saved facts, "
                                  f"{len(kwargs['tools'])} tools, ~{(len(system) + len(stamped)) // 4} tokens of instructions")
            if self._streams:
                kwargs["on_text"] = say
            try:
                result = await self._llm.generate(system, history + [{"role": "user", "content": stamped}], **kwargs)
            except asyncio.CancelledError as exc:
                await self._record(LLMReply("", usage=getattr(exc, "llm_usage", [])))
                partial = "".join(spoken).strip()
                if partial:
                    await self._save(stamped, f"{partial} [interrupted by the user]")
                raise
            except Exception as exc:
                log.exception("AI model request failed")
                if isinstance(exc, LLMRequestError):
                    await self._record(LLMReply("", usage=exc.usage))
                return await finish(ERROR_REPLY)
            await self._record(result)
            if result.refused:
                return await finish(FALLBACK_REPLY)
            if not result.text:
                log.warning("The AI model returned an empty answer")
                return await finish(ERROR_REPLY)
            if not spoken:  # the provider didn't stream: speak the whole answer now
                await say(result.text)
            await self._save(stamped, result.text)
            return result.text

    async def _save(self, stamped: str, answer: str) -> None:
        if self._memory:
            try:
                await self._memory.add_turn(stamped, answer)
            except Exception:
                log.exception("Could not save the conversation")

    async def _record(self, result: LLMReply) -> None:
        if self._budget and result.usage:
            try:
                await self._budget.record_llm(result.usage)
            except Exception:
                log.exception("Could not record spending")
