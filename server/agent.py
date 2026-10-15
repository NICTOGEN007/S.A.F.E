"""The assistant's brain: memory, prompt and timekeeping around whichever AI
model is configured. Knows nothing about Claude, Gemini or local models —
those are providers in server/providers/llm/."""

from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from datetime import datetime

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


@dataclass
class Conversation:
    """Short-term memory for one connected device."""

    max_turns: int
    idle_reset_s: float
    messages: list[dict] = field(default_factory=list)
    last_activity: float = field(default_factory=time.monotonic)

    def touch(self) -> None:
        now = time.monotonic()
        if now - self.last_activity > self.idle_reset_s:
            self.messages.clear()
        self.last_activity = now

    def add_turn(self, user_text: str, assistant_text: str) -> None:
        self.messages.append({"role": "user", "content": user_text})
        self.messages.append({"role": "assistant", "content": assistant_text})
        excess = len(self.messages) - self.max_turns * 2
        if excess > 0:
            del self.messages[:excess]


class Agent:
    def __init__(self, llm: LLMProvider, settings: ServerSettings) -> None:
        self._llm = llm
        self._settings = settings
        self._system = settings.system_prompt or SYSTEM_PROMPT.format(name=settings.assistant_name)

    def new_conversation(self) -> Conversation:
        return Conversation(
            max_turns=self._settings.history_turns,
            idle_reset_s=self._settings.history_idle_reset_s,
        )

    def _now_prefix(self) -> str:
        now = datetime.now(self._settings.tz)
        return f"[{now.strftime('%A, %d %B %Y, %I:%M %p')} {self._settings.timezone}]"

    async def reply(self, conversation: Conversation, user_text: str) -> str:
        conversation.touch()
        stamped = f"{self._now_prefix()} {user_text}"
        messages = conversation.messages + [{"role": "user", "content": stamped}]
        try:
            result = await self._llm.generate(self._system, messages)
        except Exception:
            log.exception("AI model request failed")
            return ERROR_REPLY
        if result.refused:
            return FALLBACK_REPLY
        if not result.text:
            return ERROR_REPLY
        conversation.add_turn(stamped, result.text)
        return result.text
