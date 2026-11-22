"""Server tests with fake providers, so they run without API keys."""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from core.registry import ConfigError
from server.agent import ERROR_REPLY, FALLBACK_REPLY, Agent
from server.app import create_app
from server.components import Components
from server.memory.store import MemoryStore
from server.settings import ServerSettings
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeSTT, FakeTTS

AUTH = {"Authorization": f"Bearer {TOKEN}"}


def make_settings(**overrides) -> ServerSettings:
    return ServerSettings(**{"assistant_token": TOKEN, **overrides})


@pytest.fixture
def memory(tmp_path):
    return MemoryStore(tmp_path / "memory")


@pytest.fixture
def make_app(memory):
    def make(settings=None, stt=None, tts=None, llm=None):
        parts = Components(llm=llm or FakeLLM(), stt=stt or FakeSTT(), tts=tts or FakeTTS(), notifier=FakeNotifier())
        return create_app(settings or make_settings(), parts, memory, run_scheduler=False), parts
    return make


@pytest.fixture
def client_and_parts(make_app):
    app, parts = make_app()
    with TestClient(app) as client:
        yield client, parts


def test_health(client_and_parts):
    client, _ = client_and_parts
    assert client.get("/health").json() == {"status": "ok"}


@pytest.mark.parametrize("path", ["/docs", "/redoc", "/openapi.json"])
def test_api_description_is_not_published(client_and_parts, path):
    client, _ = client_and_parts
    assert client.get(path).status_code == 404


@pytest.mark.parametrize("headers", [{}, {"Authorization": "Bearer wrong"}, {"Authorization": TOKEN}])
def test_rejects_bad_token(client_and_parts, headers):
    client, _ = client_and_parts
    with pytest.raises(WebSocketDisconnect) as exc:
        with client.websocket_connect("/ws", headers=headers) as ws:
            ws.receive_json()
    assert exc.value.code == 1008


def test_audio_turn(client_and_parts):
    client, parts = client_and_parts
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"RIFFfakewav")
        assert ws.receive_json() == {"type": "transcript", "text": "what time is it"}
        assert ws.receive_json() == {"type": "reply_chunk", "text": "It is noon.", "audio": True}
        assert ws.receive_bytes() == b"RIFFIt is noon."
        assert ws.receive_json() == {"type": "reply_end", "text": "It is noon."}
    assert parts.stt.calls == [b"RIFFfakewav"]
    system, messages = parts.llm.calls[0]
    assert "voice assistant" in system
    assert messages[-1]["content"].endswith("] what time is it")


def test_text_turn_remembers_conversation(client_and_parts, memory):
    client, parts = client_and_parts
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        for text in ("hello", "and again"):
            ws.send_json({"type": "text", "text": text})
            assert ws.receive_json()["type"] == "reply_chunk"
            ws.receive_bytes()
            assert ws.receive_json()["type"] == "reply_end"
    second = parts.llm.calls[1][1]
    assert [m["role"] for m in second] == ["user", "assistant", "user"]
    assert second[1]["content"] == "It is noon."
    assert len(memory.conversation_messages()) == 4  # saved to conversation.json


def test_text_only_tts(make_app):
    class SilentTTS:
        async def synthesize(self, text):
            return None

    app, _ = make_app(tts=SilentTTS())
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "text", "text": "hi"})
        assert ws.receive_json() == {"type": "reply_chunk", "text": "It is noon.", "audio": False}
        assert ws.receive_json() == {"type": "reply_end", "text": "It is noon."}


def test_empty_transcript(make_app):
    app, _ = make_app(stt=FakeSTT(""))
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"RIFF")
        assert ws.receive_json() == {"type": "empty"}


def test_oversized_audio_rejected(make_app):
    app, parts = make_app(settings=make_settings(max_audio_bytes=10))
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"x" * 11)
        assert ws.receive_json()["type"] == "error"
    assert parts.stt.calls == []


def test_bad_json(client_and_parts):
    client, _ = client_and_parts
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_text("not json")
        assert ws.receive_json() == {"type": "error", "message": "Invalid JSON."}


async def test_refusal_returns_fallback_and_is_not_remembered(memory):
    agent = Agent(FakeLLM(refused=True), make_settings(), memory)
    assert await agent.reply("something") == FALLBACK_REPLY
    assert memory.conversation_messages() == []


@pytest.mark.parametrize("llm", [FakeLLM(text=""), FakeLLM(fail=True)])
async def test_model_failure_is_spoken_apology(llm):
    agent = Agent(llm, make_settings())
    assert await agent.reply("hi") == ERROR_REPLY


async def test_custom_system_prompt():
    llm = FakeLLM()
    agent = Agent(llm, make_settings(system_prompt="Be a pirate."))
    await agent.reply("hi")
    assert llm.calls[0][0] == "Be a pirate."


def test_settings_validation():
    with pytest.raises(ConfigError):
        make_settings(assistant_token="short").validate()
    with pytest.raises(ConfigError):
        make_settings(timezone="Mars/Base").validate()
    with pytest.raises(ConfigError):
        make_settings(day_starts_at="4am").validate()
    make_settings(timezone="Asia/Kolkata", day_starts_at="04:00").validate()


def test_idle_unload_minutes_comes_from_the_config(monkeypatch):
    monkeypatch.setenv("ASSISTANT_TOKEN", TOKEN)
    assert ServerSettings.from_config({"server": {"idle_unload_minutes": 2}}).idle_unload_s == 120
    assert ServerSettings.from_config({}).idle_unload_s == 300
