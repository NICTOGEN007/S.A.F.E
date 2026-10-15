"""Server settings, loaded from environment variables (and a ``.env`` file)."""

from __future__ import annotations

import os
from dataclasses import dataclass
from zoneinfo import ZoneInfo

from dotenv import load_dotenv

MIN_TOKEN_LENGTH = 32


class ConfigError(RuntimeError):
    """Raised when a required setting is missing or invalid."""


@dataclass(frozen=True)
class Settings:
    # Shared secret the Pi presents as "Authorization: Bearer <token>".
    assistant_token: str
    timezone: str = "UTC"

    # Claude
    claude_model: str = "claude-opus-5-5"
    # low keeps spoken replies quick; raise to medium/high for harder questions.
    claude_effort: str = "low"
    # Turns of conversation remembered per connection.
    history_turns: int = 10
    # Forget the conversation after this many idle seconds.
    history_idle_reset_s: float = 300.0

    # Speech-to-text: "deepgram" or "openai"
    stt_provider: str = "deepgram"
    deepgram_api_key: str | None = None
    deepgram_model: str = "nova-3"
    openai_stt_model: str = "gpt-4o-mini-transcribe"

    # Text-to-speech (OpenAI)
    openai_api_key: str | None = None
    openai_tts_model: str = "gpt-4o-mini-tts"
    openai_tts_voice: str = "alloy"

    # Telegram (used by reminders in Phase 2; checked by tools/check_setup.py)
    telegram_bot_token: str | None = None
    telegram_chat_id: str | None = None

    # Largest utterance accepted from a client (~30s of 16 kHz 16-bit mono is ~1 MB).
    max_audio_bytes: int = 5 * 1024 * 1024

    @property
    def tz(self) -> ZoneInfo:
        return ZoneInfo(self.timezone)

    def validate(self) -> None:
        if len(self.assistant_token) < MIN_TOKEN_LENGTH:
            raise ConfigError(
                f"ASSISTANT_TOKEN must be at least {MIN_TOKEN_LENGTH} characters. "
                'Generate one with: python -c "import secrets; print(secrets.token_urlsafe(32))"'
            )
        try:
            self.tz
        except Exception as exc:
            raise ConfigError(f"ASSISTANT_TIMEZONE {self.timezone!r} is not a valid IANA zone") from exc
        if self.stt_provider not in ("deepgram", "openai"):
            raise ConfigError("STT_PROVIDER must be 'deepgram' or 'openai'")
        if self.stt_provider == "deepgram" and not self.deepgram_api_key:
            raise ConfigError("DEEPGRAM_API_KEY is required when STT_PROVIDER=deepgram")
        if not self.openai_api_key:
            raise ConfigError("OPENAI_API_KEY is required (text-to-speech)")


def _env(name: str, default: str | None = None) -> str | None:
    value = os.environ.get(name)
    return value if value not in (None, "") else default


def load_settings(env_file: str | None = ".env") -> Settings:
    """Read settings from the environment. Values already set in the
    environment win over the ``.env`` file."""
    if env_file:
        load_dotenv(env_file, override=False)

    settings = Settings(
        assistant_token=_env("ASSISTANT_TOKEN", "") or "",
        timezone=_env("ASSISTANT_TIMEZONE", "UTC"),
        claude_model=_env("CLAUDE_MODEL", "claude-opus-5-5"),
        claude_effort=_env("CLAUDE_EFFORT", "low"),
        history_turns=int(_env("HISTORY_TURNS", "10")),
        history_idle_reset_s=float(_env("HISTORY_IDLE_RESET_S", "300")),
        stt_provider=_env("STT_PROVIDER", "deepgram"),
        deepgram_api_key=_env("DEEPGRAM_API_KEY"),
        deepgram_model=_env("DEEPGRAM_MODEL", "nova-3"),
        openai_stt_model=_env("OPENAI_STT_MODEL", "gpt-4o-mini-transcribe"),
        openai_api_key=_env("OPENAI_API_KEY"),
        openai_tts_model=_env("OPENAI_TTS_MODEL", "gpt-4o-mini-tts"),
        openai_tts_voice=_env("OPENAI_TTS_VOICE", "alloy"),
        telegram_bot_token=_env("TELEGRAM_BOT_TOKEN"),
        telegram_chat_id=_env("TELEGRAM_CHAT_ID"),
        max_audio_bytes=int(_env("MAX_AUDIO_BYTES", str(5 * 1024 * 1024))),
    )
    settings.validate()
    return settings
