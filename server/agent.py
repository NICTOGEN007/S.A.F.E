"""The assistant's brain: prompt, memory and timekeeping around whichever AI
model is configured. Knows nothing about Claude, Gemini or local models —
those are providers in server/providers/llm/."""

from __future__ import annotations

import asyncio
import logging
from datetime import datetime

from server.memory.store import MemoryStore
from server.memory.tools import MEMORY_INSTRUCTIONS, ToolRunner, build_memory_tools, facts_block
from server.providers.llm.base import LLMProvider
from server.settings import ServerSettings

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
    def __init__(self, llm: LLMProvider, settings: ServerSettings, memory: MemoryStore | None = None) -> None:
        """Without ``memory`` the agent is stateless (used by tools/check_setup.py)."""
        self._llm = llm
        self._settings = settings
        self._memory = memory
        base = settings.system_prompt or SYSTEM_PROMPT.format(name=settings.assistant_name)
        self._base_system = base + (MEMORY_INSTRUCTIONS if memory else "")
        self._tools = ToolRunner(build_memory_tools(memory)) if memory else None
        # One conversation shared by all devices: handle one request at a time.
        self._lock = asyncio.Lock()

    def _now_prefix(self) -> str:
        now = datetime.now(self._settings.tz)
        return f"[{now.strftime('%A, %d %B %Y, %I:%M %p')} {self._settings.timezone}]"

    async def reply(self, user_text: str) -> str:
        async with self._lock:
            stamped = f"{self._now_prefix()} {user_text}"
            history = self._memory.conversation_messages() if self._memory else []
            system = self._base_system + (facts_block(self._memory) if self._memory else "")
            try:
                result = await self._llm.generate(
                    system,
                    history + [{"role": "user", "content": stamped}],
                    tools=self._tools.specs if self._tools else (),
                    run_tool=self._tools,
                )
            except Exception:
                log.exception("AI model request failed")
                return ERROR_REPLY
            if result.refused:
                return FALLBACK_REPLY
            if not result.text:
                return ERROR_REPLY
            if self._memory:
                try:
                    await self._memory.add_turn(stamped, result.text)
                except Exception:
                    log.exception("Could not save the conversation")
            return result.text
