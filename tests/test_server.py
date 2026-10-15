"""Server tests with fake providers, so they run without API keys."""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from core.registry import ConfigError
from server.agent import ERROR_REPLY, FALLBACK_REPLY, Agent, Conversation
from server.app import create_app
from server.components import Components
from server.settings import ServerSettings
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeSTT, FakeTTS

AUTH = {"Authorization": f"Bearer {TOKEN}"}


def make_settings(**overrides) -> ServerSettings:
    return ServerSettings(**{"assistant_token": TOKEN, **overrides})


def make_app(settings=None, stt=None, tts=None, llm=None):
    parts = Components(llm=llm or FakeLLM(), stt=stt or FakeSTT(), tts=tts or FakeTTS(), notifier=FakeNotifier())
    return create_app(settings or make_settings(), parts), parts


@pytest.fixture
def client_and_parts():
    app, parts = make_app()
    with TestClient(app) as client:
        yield client, parts


def test_health(client_and_parts):
    client, _ = client_and_parts
    assert client.get("/health").json() == {"status": "ok"}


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
        assert ws.receive_json() == {"type": "reply", "text": "It is noon.", "audio": True}
        assert ws.receive_bytes() == b"RIFFIt is noon."
    assert parts.stt.calls == [b"RIFFfakewav"]
    system, messages = parts.llm.calls[0]
    assert "voice assistant" in system
    assert messages[-1]["content"].endswith("] what time is it")


def test_text_turn_remembers_conversation(client_and_parts):
    client, parts = client_and_parts
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        for text in ("hello", "and again"):
            ws.send_json({"type": "text", "text": text})
            assert ws.receive_json()["type"] == "reply"
            ws.receive_bytes()
    second = parts.llm.calls[1][1]
    assert [m["role"] for m in second] == ["user", "assistant", "user"]
    assert second[1]["content"] == "It is noon."


def test_text_only_tts():
    class SilentTTS:
        async def synthesize(self, text):
            return None

    app, _ = make_app(tts=SilentTTS())
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "text", "text": "hi"})
        assert ws.receive_json() == {"type": "reply", "text": "It is noon.", "audio": False}


def test_empty_transcript():
    app, _ = make_app(stt=FakeSTT(""))
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"RIFF")
        assert ws.receive_json() == {"type": "empty"}


def test_oversized_audio_rejected():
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


async def test_refusal_returns_fallback_and_is_not_remembered():
    agent = Agent(FakeLLM(refused=True), make_settings())
    conversation = agent.new_conversation()
    assert await agent.reply(conversation, "something") == FALLBACK_REPLY
    assert conversation.messages == []


@pytest.mark.parametrize("llm", [FakeLLM(text=""), FakeLLM(fail=True)])
async def test_model_failure_is_spoken_apology(llm):
    agent = Agent(llm, make_settings())
    assert await agent.reply(agent.new_conversation(), "hi") == ERROR_REPLY


async def test_custom_system_prompt():
    llm = FakeLLM()
    agent = Agent(llm, make_settings(system_prompt="Be a pirate."))
    await agent.reply(agent.new_conversation(), "hi")
    assert llm.calls[0][0] == "Be a pirate."


def test_history_is_trimmed_and_resets_when_idle():
    conversation = Conversation(max_turns=2, idle_reset_s=60)
    for i in range(3):
        conversation.add_turn(f"q{i}", f"a{i}")
    assert [m["content"] for m in conversation.messages] == ["q1", "a1", "q2", "a2"]
    conversation.last_activity -= 61
    conversation.touch()
    assert conversation.messages == []


def test_settings_validation():
    with pytest.raises(ConfigError):
        make_settings(assistant_token="short").validate()
    with pytest.raises(ConfigError):
        make_settings(timezone="Mars/Base").validate()
    make_settings(timezone="Asia/Kolkata").validate()
