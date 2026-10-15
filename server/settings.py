"""Server settings from the [server] and [assistant] sections of secure.config."""

from __future__ import annotations

from dataclasses import dataclass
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
    # Turns of conversation remembered per connected device.
    history_turns: int = 10
    # Forget the conversation after this many idle seconds.
    history_idle_reset_s: float = 300.0
    # Replaces the built-in voice-assistant system prompt when set.
    system_prompt: str | None = None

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

    @classmethod
    def from_config(cls, config: dict[str, Any]) -> "ServerSettings":
        server = section(config, "server")
        assistant = section(config, "assistant")
        settings = cls(
            assistant_token=require_env(server.get("token_env", "ASSISTANT_TOKEN"), "device token"),
            timezone=server.get("timezone", "UTC"),
            max_audio_bytes=int(server.get("max_audio_bytes", 5 * 1024 * 1024)),
            assistant_name=assistant.get("name", "S.E.C.U.R.E"),
            history_turns=int(assistant.get("history_turns", 10)),
            history_idle_reset_s=float(assistant.get("history_idle_reset_s", 300)),
            system_prompt=assistant.get("system_prompt") or None,
        )
        settings.validate()
        return settings
