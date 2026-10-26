"""Wrong-token lockout and the 'speak: false' option the phone's chat uses."""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from server.app import create_app
from server.auth_guard import AuthGuard
from server.components import Components
from server.memory.store import MemoryStore
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeSTT, FakeTTS
from tests.test_server import AUTH, make_settings


class Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


def test_locks_out_after_repeated_failures():
    clock = Clock()
    guard = AuthGuard(max_failures=3, window_s=60, lockout_s=300, clock=clock)
    for _ in range(2):
        guard.record_failure("1.2.3.4")
    assert not guard.blocked("1.2.3.4")
    guard.record_failure("1.2.3.4")
    assert guard.blocked("1.2.3.4")
    assert not guard.blocked("5.6.7.8")  # someone else is unaffected
    clock.now += 299
    assert guard.blocked("1.2.3.4")
    clock.now += 2
    assert not guard.blocked("1.2.3.4")  # lockout over, record cleared


def test_old_failures_do_not_add_up():
    clock = Clock()
    guard = AuthGuard(max_failures=3, window_s=60, lockout_s=300, clock=clock)
    guard.record_failure("a")
    guard.record_failure("a")
    clock.now += 61
    guard.record_failure("a")
    assert not guard.blocked("a")


def test_success_clears_the_record():
    guard = AuthGuard(max_failures=2)
    guard.record_failure("a")
    guard.record_success("a")
    guard.record_failure("a")
    assert not guard.blocked("a")


def test_memory_is_bounded(monkeypatch):
    monkeypatch.setattr("server.auth_guard.MAX_TRACKED", 50)
    guard = AuthGuard()
    for i in range(500):
        guard.record_failure(f"10.0.{i // 250}.{i % 250}")
    assert len(guard._failures) <= 50


@pytest.fixture
def memory(tmp_path):
    return MemoryStore(tmp_path / "memory")


@pytest.fixture
def parts():
    return Components(llm=FakeLLM(), stt=FakeSTT(), tts=FakeTTS(), notifier=FakeNotifier())


def test_server_turns_away_a_guessing_client(parts, memory):
    guard = AuthGuard(max_failures=2)
    app = create_app(make_settings(), parts, memory, run_scheduler=False, auth_guard=guard)
    with TestClient(app) as client:
        for _ in range(2):
            with pytest.raises(WebSocketDisconnect):
                with client.websocket_connect("/ws", headers={"Authorization": "Bearer nope"}) as ws:
                    ws.receive_json()
        # Even the right token is refused while locked out.
        with pytest.raises(WebSocketDisconnect):
            with client.websocket_connect("/ws", headers=AUTH) as ws:
                ws.receive_json()


def test_forwarded_address_is_used_behind_the_proxy(parts, memory):
    """Behind Caddy the peer is 127.0.0.1: one guesser must not lock out everyone."""
    guard = AuthGuard(max_failures=2)
    app = create_app(make_settings(), parts, memory, run_scheduler=False, auth_guard=guard)
    with TestClient(app, client=("127.0.0.1", 5000)) as client:
        for _ in range(2):
            with pytest.raises(WebSocketDisconnect):
                with client.websocket_connect(
                    "/ws", headers={"Authorization": "Bearer nope", "X-Forwarded-For": "203.0.113.9"}
                ) as ws:
                    ws.receive_json()
        assert guard.blocked("203.0.113.9")
        assert not guard.blocked("127.0.0.1")
        # A different visitor, through the same proxy, still gets in.
        with client.websocket_connect("/ws", headers={**AUTH, "X-Forwarded-For": "198.51.100.7"}) as ws:
            ws.send_json({"type": "text", "text": "hi", "speak": False})
            assert ws.receive_json()["type"] == "reply_chunk"


def test_a_spoofed_forwarded_header_is_ignored_from_a_remote_peer(parts, memory):
    guard = AuthGuard(max_failures=2)
    app = create_app(make_settings(), parts, memory, run_scheduler=False, auth_guard=guard)
    with TestClient(app, client=("198.51.100.20", 5000)) as client:
        for _ in range(2):
            with pytest.raises(WebSocketDisconnect):
                with client.websocket_connect(
                    "/ws", headers={"Authorization": "Bearer nope", "X-Forwarded-For": "1.1.1.1"}
                ) as ws:
                    ws.receive_json()
        assert guard.blocked("198.51.100.20")
        assert not guard.blocked("1.1.1.1")


def test_text_without_speech(parts, memory):
    app = create_app(make_settings(), parts, memory, run_scheduler=False)
    with TestClient(app) as client:
        with client.websocket_connect("/ws", headers=AUTH) as ws:
            ws.send_json({"type": "text", "text": "hello", "speak": False})
            assert ws.receive_json() == {"type": "reply_chunk", "text": "It is noon.", "audio": False}
            assert ws.receive_json() == {"type": "reply_end", "text": "It is noon."}
            # And by default it still speaks.
            ws.send_json({"type": "text", "text": "again"})
            assert ws.receive_json() == {"type": "reply_chunk", "text": "It is noon.", "audio": True}
            assert ws.receive_bytes() == b"RIFFIt is noon."
            assert ws.receive_json()["type"] == "reply_end"


def test_text_without_speech_when_not_streaming(parts, memory):
    app = create_app(make_settings(stream_replies=False), parts, memory, run_scheduler=False)
    with TestClient(app) as client:
        with client.websocket_connect("/ws", headers=AUTH) as ws:
            ws.send_json({"type": "text", "text": "hello", "speak": False})
            assert ws.receive_json() == {"type": "reply", "text": "It is noon.", "audio": False}
