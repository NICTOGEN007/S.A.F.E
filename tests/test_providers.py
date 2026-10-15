"""Provider registry and secure.config tests."""

from __future__ import annotations

import importlib
import json
from pathlib import Path

import httpx
import pytest
from fastapi.testclient import TestClient

from core.config import load_config, provider_choice, section
from core.registry import ConfigError, Registry
from pi_client.providers import FALLBACK_VOICE, PLAYER, RECORDER, WAKE_WORD
from server.agent import Agent
from server.app import create_app
from server.components import build_llm
from server.providers import LLM, NOTIFY, STT, TTS
from server.settings import ServerSettings
from tests.conftest import TOKEN

ALL_REGISTRIES = [LLM, STT, TTS, NOTIFY, WAKE_WORD, RECORDER, PLAYER, FALLBACK_VOICE]
REPO = Path(__file__).resolve().parent.parent


@pytest.mark.parametrize("registry", ALL_REGISTRIES, ids=lambda r: r.kind)
def test_every_builtin_points_at_a_real_class(registry):
    """Catches typos in the registry tables without importing optional deps."""
    for name in registry.names:
        module_name, _, attr = registry._builtins[name].partition(":")
        source = (REPO / (module_name.replace(".", "/") + ".py")).read_text()
        assert f"class {attr}" in source, f"{registry.kind}/{name}"


def test_shipped_config_only_names_known_providers():
    config = load_config(str(REPO / "secure.config"), env_file=None)
    for dotted, registry in [
        ("llm", LLM), ("stt", STT), ("tts", TTS), ("notify", NOTIFY),
        ("client.wake_word", WAKE_WORD), ("client.recorder", RECORDER),
        ("client.player", PLAYER), ("client.fallback_voice", FALLBACK_VOICE),
    ]:
        table = section(config, dotted)
        assert table["provider"] in registry.names
        for key, value in table.items():
            if isinstance(value, dict):
                assert key in registry.names, f"[{dotted}.{key}] is not a {registry.kind} provider"


PLACEHOLDERS = [
    (LLM, "gemini"), (STT, "assemblyai"), (STT, "speechmatics"), (STT, "gladia"),
    (STT, "google_cloud"), (STT, "azure"), (STT, "elevenlabs"), (TTS, "elevenlabs"),
    (TTS, "google_cloud"), (TTS, "azure"), (TTS, "piper"), (NOTIFY, "whatsapp"),
    (WAKE_WORD, "openwakeword"), (WAKE_WORD, "porcupine"),
]


@pytest.mark.parametrize("registry,name", PLACEHOLDERS, ids=lambda x: getattr(x, "kind", x))
def test_placeholders_fail_fast_with_a_pointer(registry, name):
    with pytest.raises(ConfigError, match="placeholder"):
        registry.create(name, {"anything": 1}, http=None)


def test_unknown_provider_lists_choices():
    with pytest.raises(ConfigError, match="claude"):
        LLM.create("nope")


def test_bad_option_is_a_config_error():
    with pytest.raises(ConfigError, match="Bad options"):
        LLM.create("echo", {"no_such_option": 1})


def test_missing_api_key_is_a_config_error(monkeypatch):
    monkeypatch.delenv("DEEPGRAM_API_KEY", raising=False)
    with pytest.raises(ConfigError, match="DEEPGRAM_API_KEY"):
        STT.create("deepgram", {}, http=None)


def test_deps_only_go_to_providers_that_ask():
    registry = Registry("test", {"echo": "server.providers.llm.echo:EchoLLM"})
    assert registry.create("echo", {}, http=object()) is not None  # EchoLLM takes no http


def test_custom_provider_from_import_path(tmp_path):
    cfg = tmp_path / "c.config"
    cfg.write_text('[llm]\nprovider = "tests.fakes:FakeLLM"\n[llm.options]\ntext = "custom!"\n')
    name, options = provider_choice(load_config(str(cfg), env_file=None), "llm", "claude")
    assert (name, options) == ("tests.fakes:FakeLLM", {"text": "custom!"})


async def test_echo_llm():
    llm = LLM.create("echo")
    agent = Agent(llm, ServerSettings(assistant_token=TOKEN))
    assert await agent.reply("testing one two") == "You said: testing one two"


def test_server_built_entirely_from_config(tmp_path, monkeypatch):
    """Swap every server component via config alone: echo AI, custom STT, no TTS."""
    cfg = tmp_path / "c.config"
    cfg.write_text(
        '[llm]\nprovider = "echo"\n'
        '[stt]\nprovider = "tests.fakes:FakeSTT"\n[stt.options]\ntext = "hello from config"\n'
        '[tts]\nprovider = "none"\n'
        '[notify]\nprovider = "console"\n'
        f'[memory]\ndir = "{tmp_path / "mem"}"\n'
    )
    monkeypatch.setenv("SECURE_CONFIG", str(cfg))
    app = create_app()
    with TestClient(app) as client, client.websocket_connect("/ws", headers={"Authorization": f"Bearer {TOKEN}"}) as ws:
        ws.send_bytes(b"RIFF")
        assert ws.receive_json() == {"type": "transcript", "text": "hello from config"}
        assert ws.receive_json() == {"type": "reply", "text": "You said: hello from config", "audio": False}


async def test_openai_compatible_llm_request_shape():
    """The local-LLM path (Ollama, LM Studio, llama.cpp) against a stub server."""
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["url"] = str(request.url)
        seen["auth"] = request.headers.get("authorization")
        seen["body"] = json.loads(request.content)
        return httpx.Response(200, json={"choices": [{"message": {"content": " Hi! "}, "finish_reason": "stop"}]})

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = build_llm({"llm": {"provider": "ollama", "ollama": {"model": "llama3.2"}}}, http)
        reply = await llm.generate("SYS", [{"role": "user", "content": "hello"}])
    assert reply.text == "Hi!"
    assert seen["url"] == "http://127.0.0.1:11434/v1/chat/completions"
    assert seen["auth"] is None  # local server: no key sent
    assert seen["body"]["model"] == "llama3.2"
    assert seen["body"]["messages"][0] == {"role": "system", "content": "SYS"}


async def test_claude_llm_request_shape(monkeypatch):
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["beta"] = request.headers.get("anthropic-beta")
        seen["body"] = json.loads(request.content)
        return httpx.Response(200, json={
            "id": "msg_1", "type": "message", "role": "assistant", "model": "claude-opus-5-5",
            "content": [{"type": "text", "text": "Canberra."}], "stop_reason": "end_turn",
            "stop_sequence": None, "usage": {"input_tokens": 1, "output_tokens": 1},
        })

    anthropic = importlib.import_module("anthropic")
    client = anthropic.AsyncAnthropic(
        api_key="x", http_client=anthropic.DefaultAsyncHttpxClient(transport=_httpx2_mock(handler))
    )
    llm = LLM.create("claude", {"effort": "low"}, client=client)
    reply = await llm.generate("SYS", [{"role": "user", "content": "capital of Australia?"}])
    assert reply.text == "Canberra."
    assert seen["beta"] == "server-side-fallback-2026-07-01"
    assert seen["body"]["model"] == "claude-opus-5-5"
    assert seen["body"]["output_config"] == {"effort": "low"}
    assert seen["body"]["fallbacks"] == "default"


def _httpx2_mock(handler):
    """The Anthropic SDK uses httpx2; adapt an httpx-style handler to it."""
    import httpx2

    def adapt(request):
        response = handler(httpx.Request(request.method, str(request.url), headers=dict(request.headers), content=request.read()))
        return httpx2.Response(response.status_code, json=response.json())

    return httpx2.MockTransport(adapt)


def test_pi_components_from_config(tmp_path):
    from pi_client.settings import ClientSettings, build_client_components

    cfg = tmp_path / "c.config"
    cfg.write_text(
        '[client]\nserver_url = "ws://127.0.0.1:8765/ws"\n'
        '[client.wake_word]\nprovider = "keyboard"\n'
        '[client.recorder]\nprovider = "fixed_duration"\n[client.recorder.fixed_duration]\nseconds = 2\n'
        '[client.player]\nprovider = "none"\n'
        '[client.fallback_voice]\nprovider = "print"\n'
    )
    config = load_config(str(cfg), env_file=None)
    assert ClientSettings.from_config(config).token == TOKEN
    parts = build_client_components(config)
    assert type(parts.wake_word).__name__ == "KeyboardWakeWord"
    assert type(parts.recorder).__name__ == "FixedDurationRecorder"
