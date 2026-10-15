"""Server tests with fake STT/TTS/Claude, so they run without API keys."""

from __future__ import annotations

from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from server.agent import ERROR_REPLY, FALLBACK_REPLY, Agent, Conversation
from server.app import create_app
from server.config import ConfigError, Settings

TOKEN = "t" * 40
AUTH = {"Authorization": f"Bearer {TOKEN}"}


def make_settings(**overrides) -> Settings:
    values = dict(assistant_token=TOKEN, deepgram_api_key="dg", openai_api_key="oa")
    values.update(overrides)
    return Settings(**values)


class FakeSTT:
    def __init__(self, text: str = "what time is it") -> None:
        self.text = text
        self.calls: list[bytes] = []

    async def transcribe(self, wav_bytes: bytes) -> str:
        self.calls.append(wav_bytes)
        return self.text


class FakeTTS:
    async def synthesize(self, text: str) -> bytes:
        return b"RIFF" + text.encode()


class FakeMessages:
    def __init__(self, text: str = "It is noon.", stop_reason: str = "end_turn") -> None:
        self.text = text
        self.stop_reason = stop_reason
        self.requests: list[dict] = []

    async def create(self, **kwargs):
        self.requests.append(kwargs)
        return SimpleNamespace(
            stop_reason=self.stop_reason,
            content=[SimpleNamespace(type="thinking"), SimpleNamespace(type="text", text=self.text)],
        )


def fake_claude(messages: FakeMessages):
    return SimpleNamespace(beta=SimpleNamespace(messages=messages))


@pytest.fixture
def client_and_fakes():
    settings = make_settings()
    stt, messages = FakeSTT(), FakeMessages()
    app = create_app(settings, stt=stt, tts=FakeTTS(), agent=Agent(settings, fake_claude(messages)))
    with TestClient(app) as client:
        yield client, stt, messages


def test_health(client_and_fakes):
    client, _, _ = client_and_fakes
    assert client.get("/health").json() == {"status": "ok"}


@pytest.mark.parametrize("headers", [{}, {"Authorization": "Bearer wrong"}, {"Authorization": TOKEN}])
def test_rejects_bad_token(client_and_fakes, headers):
    client, _, _ = client_and_fakes
    with pytest.raises(WebSocketDisconnect) as exc:
        with client.websocket_connect("/ws", headers=headers) as ws:
            ws.receive_json()
    assert exc.value.code == 1008


def test_audio_turn(client_and_fakes):
    client, stt, messages = client_and_fakes
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"RIFFfakewav")
        assert ws.receive_json() == {"type": "transcript", "text": "what time is it"}
        assert ws.receive_json() == {"type": "reply", "text": "It is noon.", "audio": True}
        assert ws.receive_bytes() == b"RIFFIt is noon."
    assert stt.calls == [b"RIFFfakewav"]
    request = messages.requests[0]
    assert request["model"] == "claude-opus-5-5"
    assert request["output_config"] == {"effort": "low"}
    assert request["messages"][-1]["content"].endswith("] what time is it")


def test_text_turn_remembers_conversation(client_and_fakes):
    client, _, messages = client_and_fakes
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        for text in ("hello", "and again"):
            ws.send_json({"type": "text", "text": text})
            assert ws.receive_json()["type"] == "reply"
            ws.receive_bytes()
    second = messages.requests[1]["messages"]
    assert [m["role"] for m in second] == ["user", "assistant", "user"]
    assert second[1]["content"] == "It is noon."


def test_empty_transcript():
    settings = make_settings()
    app = create_app(settings, stt=FakeSTT(""), tts=FakeTTS(), agent=Agent(settings, fake_claude(FakeMessages())))
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"RIFF")
        assert ws.receive_json() == {"type": "empty"}


def test_oversized_audio_rejected():
    settings = make_settings(max_audio_bytes=10)
    stt = FakeSTT()
    app = create_app(settings, stt=stt, tts=FakeTTS(), agent=Agent(settings, fake_claude(FakeMessages())))
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(b"x" * 11)
        assert ws.receive_json()["type"] == "error"
    assert stt.calls == []


def test_bad_json(client_and_fakes):
    client, _, _ = client_and_fakes
    with client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_text("not json")
        assert ws.receive_json() == {"type": "error", "message": "Invalid JSON."}


async def test_refusal_returns_fallback_and_is_not_remembered():
    settings = make_settings()
    agent = Agent(settings, fake_claude(FakeMessages(stop_reason="refusal")))
    conversation = agent.new_conversation()
    assert await agent.reply(conversation, "something") == FALLBACK_REPLY
    assert conversation.messages == []


async def test_empty_answer_is_an_error():
    agent = Agent(make_settings(), fake_claude(FakeMessages(text="")))
    assert await agent.reply(agent.new_conversation(), "hi") == ERROR_REPLY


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
    with pytest.raises(ConfigError):
        make_settings(stt_provider="deepgram", deepgram_api_key=None).validate()
    make_settings(stt_provider="openai", deepgram_api_key=None).validate()
