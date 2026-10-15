"""The assistant's brain: sends what you said to Claude and returns a spoken reply."""

from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from datetime import datetime

import anthropic

from server.config import Settings

log = logging.getLogger(__name__)

SYSTEM_PROMPT = """\
You are S.E.C.U.R.E, a personal voice assistant. Everything you write is \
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
    def __init__(self, settings: Settings, client: anthropic.AsyncAnthropic | None = None) -> None:
        self._settings = settings
        self._client = client or anthropic.AsyncAnthropic()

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
            response = await self._client.beta.messages.create(
                model=self._settings.claude_model,
                max_tokens=16000,
                system=SYSTEM_PROMPT,
                messages=messages,
                output_config={"effort": self._settings.claude_effort},
                # Retry a declined request on a fallback model instead of failing.
                betas=["server-side-fallback-2026-07-01"],
                fallbacks="default",
            )
        except anthropic.APIError as exc:
            log.error("Claude request failed: %s", exc)
            return ERROR_REPLY

        if response.stop_reason == "refusal":
            return FALLBACK_REPLY

        text = " ".join(b.text for b in response.content if b.type == "text").strip()
        if not text:
            return ERROR_REPLY
        conversation.add_turn(stamped, text)
        return text
