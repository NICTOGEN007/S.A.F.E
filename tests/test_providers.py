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
from pi_client.providers import FALLBACK_VOICE, PLAYER, RECORDER, TRIGGER
from server.agent import Agent
from server.app import create_app
from server.components import build_llm
from server.providers import LLM, NOTIFY, STT, TTS
from server.settings import ServerSettings
from tests.conftest import TOKEN

ALL_REGISTRIES = [LLM, STT, TTS, NOTIFY, TRIGGER, RECORDER, PLAYER, FALLBACK_VOICE]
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
        ("client.trigger", TRIGGER), ("client.recorder", RECORDER),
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
    (TTS, "google_cloud"), (TTS, "azure"), (NOTIFY, "whatsapp"),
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
        assert ws.receive_json() == {"type": "reply_chunk", "text": "You said: hello from config", "audio": False}
        assert ws.receive_json() == {"type": "reply_end", "text": "You said: hello from config"}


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


async def test_ollama_unload_asks_ollama_to_free_the_model_now():
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["url"], seen["body"] = str(request.url), json.loads(request.content)
        return httpx.Response(200, json={"done": True})

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = build_llm({"llm": {"provider": "ollama", "ollama": {"model": "llama3.2"}}}, http)
        await llm.unload()
    assert seen["url"] == "http://127.0.0.1:11434/api/generate"
    assert seen["body"] == {"model": "llama3.2", "keep_alive": 0}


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
        '[client.trigger]\nprovider = "keyboard"\n'
        '[client.recorder]\nprovider = "fixed_duration"\n[client.recorder.fixed_duration]\nseconds = 2\n'
        '[client.player]\nprovider = "none"\n'
        '[client.fallback_voice]\nprovider = "print"\n'
    )
    config = load_config(str(cfg), env_file=None)
    assert ClientSettings.from_config(config).token == TOKEN
    parts = build_client_components(config)
    assert type(parts.trigger).__name__ == "KeyboardTrigger"
    assert type(parts.recorder).__name__ == "FixedDurationRecorder"


# ---- Piper (local text-to-speech) --------------------------------------------------------


class FakePiperVoice:
    """Stands in for a downloaded Piper voice: writes 0.1 s of silence."""

    def __init__(self):
        self.texts, self.configs = [], []

    def synthesize_wav(self, text, wav_file, syn_config=None):
        self.texts.append(text)
        self.configs.append(syn_config)
        wav_file.setnchannels(1)
        wav_file.setsampwidth(2)
        wav_file.setframerate(22050)
        wav_file.writeframes(b"\0\0" * 2205)


@pytest.fixture
def fake_piper(monkeypatch):
    piper = pytest.importorskip("piper")
    import piper.download_voices

    voice, loaded, downloads = FakePiperVoice(), [], []
    monkeypatch.setattr(piper.PiperVoice, "load", staticmethod(lambda path, **kw: loaded.append(path) or voice))

    def download_voice(name, directory, force_redownload=False):
        downloads.append(name)
        (directory / f"{name}.onnx").write_bytes(b"model")
        (directory / f"{name}.onnx.json").write_text("{}")

    monkeypatch.setattr(piper.download_voices, "download_voice", download_voice)
    return voice, loaded, downloads


async def test_piper_downloads_voice_once_and_returns_wav(tmp_path, fake_piper):
    import io
    import wave

    voice, loaded, downloads = fake_piper
    options = {"voice": "en_GB-alan-medium", "voices_dir": str(tmp_path / "voices"), "speed": 1.25}
    tts = TTS.create("piper", options)
    TTS.create("piper", options)  # second start: already downloaded
    assert downloads == ["en_GB-alan-medium"]
    assert loaded[0] == tmp_path / "voices" / "en_GB-alan-medium.onnx"

    audio = await tts.synthesize("Hello there.")
    with wave.open(io.BytesIO(audio)) as w:
        assert (w.getframerate(), w.getnframes()) == (22050, 2205)
    assert voice.texts == ["Hello there."]
    assert voice.configs[0].length_scale == pytest.approx(0.8)
    assert await tts.synthesize("   ") is None


def test_piper_missing_voice_without_download(tmp_path, fake_piper):
    with pytest.raises(ConfigError, match="download_voices en_US-amy-medium"):
        TTS.create("piper", {"voice": "en_US-amy-medium", "voices_dir": str(tmp_path), "auto_download": False})
    with pytest.raises(ConfigError, match="not found"):
        TTS.create("piper", {"voice": str(tmp_path / "custom.onnx")})
