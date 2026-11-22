"""Server settings from the [server], [assistant], [memory], [reminders] and
[budget] sections of secure.config."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any
from zoneinfo import ZoneInfo

from core.config import require_env, section
from core.registry import ConfigError

MIN_TOKEN_LENGTH = 32


@dataclass(frozen=True)
class ServerSettings:
    # Shared secret the Pi presents as "Authorization: Bearer <token>".
    assistant_token: str
    timezone: str = "UTC"
    # Largest recording accepted (~30s of 16 kHz 16-bit mono is ~1 MB).
    max_audio_bytes: int = 5 * 1024 * 1024
    assistant_name: str = "S.E.C.U.R.E"
    # Speak replies sentence by sentence as they're written (Phase 4).
    stream_replies: bool = True
    # Free the GPU after this long without a request (0 = keep the models loaded).
    idle_unload_s: float = 300.0
    # Turns of today's conversation sent to the AI.
    history_turns: int = 20
    # Replaces the built-in voice-assistant system prompt when set.
    system_prompt: str | None = None

    # Memory (JSON files) — see server/memory/store.py
    memory_dir: str = "data/memory"
    # The conversation starts fresh at this local time each day.
    day_starts_at: str = "04:00"
    max_facts: int = 200
    max_fact_chars: int = 300
    max_notes: int = 1000
    max_note_chars: int = 2000
    max_pending_reminders: int = 200
    reminder_check_interval_s: float = 15.0

    # Spending caps — see server/budget.py. A limit of 0 means no limit.
    budget_enabled: bool = True
    daily_usd: float = 2.0
    monthly_usd: float = 30.0
    warn_at_percent: float = 80.0
    budget_file: str = "data/usage.json"
    prices: Any = field(default=None, compare=False)  # server.budget.Prices

    @property
    def tz(self) -> ZoneInfo:
        return ZoneInfo(self.timezone)

    def validate(self) -> None:
        if len(self.assistant_token) < MIN_TOKEN_LENGTH:
            raise ConfigError(
                f"The device token must be at least {MIN_TOKEN_LENGTH} characters. "
                'Generate one with: python -c "import secrets; print(secrets.token_urlsafe(32))"'
            )
        try:
            self.tz
        except Exception as exc:
            raise ConfigError(f"timezone {self.timezone!r} is not a valid IANA zone") from exc
        hours, _, minutes = self.day_starts_at.partition(":")
        if not (hours.isdigit() and minutes.isdigit() and int(hours) < 24 and int(minutes) < 60):
            raise ConfigError(f'day_starts_at must look like "04:00", not {self.day_starts_at!r}')
        if self.daily_usd < 0 or self.monthly_usd < 0:
            raise ConfigError("daily_usd and monthly_usd must be 0 (no limit) or more")
        if not 0 < self.warn_at_percent <= 100:
            raise ConfigError("warn_at_percent must be between 1 and 100")

    @classmethod
    def from_config(cls, config: dict[str, Any]) -> "ServerSettings":
        server = section(config, "server")
        assistant = section(config, "assistant")
        memory = section(config, "memory")
        reminders = section(config, "reminders")
        budget = section(config, "budget")
        from server.budget import Prices

        settings = cls(
            assistant_token=require_env(server.get("token_env", "ASSISTANT_TOKEN"), "device token"),
            timezone=server.get("timezone", "UTC"),
            max_audio_bytes=int(server.get("max_audio_bytes", 5 * 1024 * 1024)),
            stream_replies=bool(server.get("stream_replies", True)),
            idle_unload_s=float(server.get("idle_unload_minutes", 5)) * 60,
            assistant_name=assistant.get("name", "S.E.C.U.R.E"),
            history_turns=int(assistant.get("history_turns", 20)),
            system_prompt=assistant.get("system_prompt") or None,
            memory_dir=memory.get("dir", "data/memory"),
            day_starts_at=str(memory.get("day_starts_at", "04:00")),
            max_facts=int(memory.get("max_facts", 200)),
            max_fact_chars=int(memory.get("max_fact_chars", 300)),
            max_notes=int(memory.get("max_notes", 1000)),
            max_note_chars=int(memory.get("max_note_chars", 2000)),
            max_pending_reminders=int(reminders.get("max_pending", 200)),
            reminder_check_interval_s=float(reminders.get("check_interval_s", 15)),
            budget_enabled=bool(budget.get("enabled", True)),
            daily_usd=float(budget.get("daily_usd", 2.0)),
            monthly_usd=float(budget.get("monthly_usd", 30.0)),
            warn_at_percent=float(budget.get("warn_at_percent", 80)),
            budget_file=budget.get("file", "data/usage.json"),
            prices=Prices.from_config(budget.get("prices", {})),
        )
        settings.validate()
        return settings


def build_memory(settings: ServerSettings):
    from server.memory.store import MemoryStore

    return MemoryStore(
        settings.memory_dir,
        timezone=settings.timezone,
        day_starts_at=settings.day_starts_at,
        history_turns=settings.history_turns,
        max_facts=settings.max_facts,
        max_fact_chars=settings.max_fact_chars,
        max_notes=settings.max_notes,
        max_note_chars=settings.max_note_chars,
        max_pending_reminders=settings.max_pending_reminders,
    )


def build_budget(settings: ServerSettings, notifier=None):
    """The spending tracker, or None if [budget] enabled = false."""
    if not settings.budget_enabled:
        return None
    from server.budget import Budget

    return Budget(
        settings.budget_file,
        timezone=settings.timezone,
        daily_usd=settings.daily_usd,
        monthly_usd=settings.monthly_usd,
        warn_at_percent=settings.warn_at_percent,
        prices=settings.prices,
        notifier=notifier,
    )
