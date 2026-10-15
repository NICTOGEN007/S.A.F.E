"""Pi client settings, loaded from environment variables (and a ``.env`` file)."""

from __future__ import annotations

import os
from dataclasses import dataclass

from dotenv import load_dotenv


@dataclass(frozen=True)
class ClientSettings:
    server_url: str  # e.g. wss://assistant.example.com/ws
    token: str
    wake_word_model_path: str = "wake_word_model.pt"
    # Seconds to wait for you to start talking after the wake word.
    listen_timeout_s: float = 8.0
    # Hard cap on one utterance.
    max_utterance_s: float = 20.0
    # Seconds to wait for the server's answer.
    reply_timeout_s: float = 45.0
    input_device: int | None = None
    output_device: int | None = None


def _optional_int(value: str | None) -> int | None:
    return int(value) if value not in (None, "") else None


def load_client_settings(env_file: str | None = ".env") -> ClientSettings:
    if env_file:
        load_dotenv(env_file, override=False)
    server_url = os.environ.get("ASSISTANT_SERVER_URL", "")
    token = os.environ.get("ASSISTANT_TOKEN", "")
    if not server_url or not token:
        raise SystemExit("Set ASSISTANT_SERVER_URL and ASSISTANT_TOKEN (see .env.example).")
    if server_url.startswith("ws://") and not any(h in server_url for h in ("localhost", "127.0.0.1")):
        print("[Client] WARNING: ws:// is unencrypted. Use wss:// for a remote server.")
    return ClientSettings(
        server_url=server_url,
        token=token,
        wake_word_model_path=os.environ.get("WAKE_WORD_MODEL", "wake_word_model.pt"),
        listen_timeout_s=float(os.environ.get("LISTEN_TIMEOUT_S", "8")),
        max_utterance_s=float(os.environ.get("MAX_UTTERANCE_S", "20")),
        reply_timeout_s=float(os.environ.get("REPLY_TIMEOUT_S", "45")),
        input_device=_optional_int(os.environ.get("INPUT_DEVICE")),
        output_device=_optional_int(os.environ.get("OUTPUT_DEVICE")),
    )
