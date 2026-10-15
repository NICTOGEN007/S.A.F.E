"""Pi client settings and components, from the [client] sections of secure.config."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from core.config import provider_choice, require_env, section
from core.registry import ConfigError
from pi_client.providers import FALLBACK_VOICE, PLAYER, RECORDER, WAKE_WORD
from pi_client.providers.fallback_voice.base import FallbackVoice
from pi_client.providers.player.base import Player
from pi_client.providers.recorder.base import Recorder
from pi_client.providers.wake_word.base import WakeWordDetector


@dataclass(frozen=True)
class ClientSettings:
    server_url: str  # e.g. wss://assistant.example.com/ws
    token: str
    # Seconds to wait for the server's answer (or its next sentence).
    reply_timeout_s: float = 45.0
    # Say the wake word while it's talking to cut it off and ask something new.
    interrupt_with_wake_word: bool = True
    # Send audio while you talk, so it's transcribed by the time you stop.
    stream_audio: bool = True

    @classmethod
    def from_config(cls, config: dict[str, Any]) -> "ClientSettings":
        client = section(config, "client")
        server_url = client.get("server_url", "")
        if not server_url:
            raise ConfigError("Set server_url in the [client] section of secure.config.")
        if server_url.startswith("ws://") and not any(h in server_url for h in ("localhost", "127.0.0.1")):
            print("[Client] WARNING: ws:// is unencrypted. Use wss:// for a remote server.")
        return cls(
            server_url=server_url,
            token=require_env(client.get("token_env", "ASSISTANT_TOKEN"), "device token"),
            reply_timeout_s=float(client.get("reply_timeout_s", 45)),
            interrupt_with_wake_word=bool(client.get("interrupt_with_wake_word", True)),
            stream_audio=bool(client.get("stream_audio", True)),
        )


@dataclass
class ClientComponents:
    wake_word: WakeWordDetector
    recorder: Recorder
    player: Player
    fallback_voice: FallbackVoice


def build_client_components(config: dict[str, Any]) -> ClientComponents:
    def build(registry, dotted: str, default: str):
        name, options = provider_choice(config, dotted, default)
        return registry.create(name, options)

    return ClientComponents(
        wake_word=build(WAKE_WORD, "client.wake_word", "custom_cnn"),
        recorder=build(RECORDER, "client.recorder", "silero_vad"),
        player=build(PLAYER, "client.player", "sounddevice"),
        fallback_voice=build(FALLBACK_VOICE, "client.fallback_voice", "pyttsx3"),
    )
