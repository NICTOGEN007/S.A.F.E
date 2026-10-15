"""Phase 5: audio streamed while the user talks, transcribed live."""

from __future__ import annotations

import asyncio
import io
import json
import wave
from types import SimpleNamespace
from urllib.parse import parse_qs, urlparse

import numpy as np
import pytest
from fastapi.testclient import TestClient

from server.app import create_app
from server.budget import Budget, Prices
from server.components import Components
from server.memory.store import MemoryStore
from server.providers import STT
from server.settings import ServerSettings
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeSTT, FakeTTS

AUTH = {"Authorization": f"Bearer {TOKEN}"}
CHUNK = b"\x01\x00" * 8000  # 0.5 s of 16 kHz 16-bit audio


class LiveSTT:
    """Transcribes streamed chunks; ``fail_after`` chunks it raises."""

    def __init__(self, fail_after=None):
        self.chunks, self.rates = [], []
        self.fail_after = fail_after
        self.recordings = []

    async def transcribe_stream(self, audio, sample_rate):
        self.rates.append(sample_rate)
        async for chunk in audio:
            self.chunks.append(chunk)
            if self.fail_after is not None and len(self.chunks) >= self.fail_after:
                raise ConnectionError("live connection dropped")
        return "what time is it"

    async def transcribe(self, wav):
        self.recordings.append(wav)
        return "from the recording"


def make_app(tmp_path, stt, budget=None, **overrides):
    parts = Components(llm=FakeLLM(), stt=stt, tts=FakeTTS(), notifier=FakeNotifier(),
                       names={"stt": "deepgram", "tts": "piper", "search": "none"})
    settings = ServerSettings(**{"assistant_token": TOKEN, **overrides})
    return create_app(settings, parts, MemoryStore(tmp_path / "m"), run_scheduler=False, budget=budget)


def stream(ws, chunks, rate=16000, end="audio_end"):
    ws.send_json({"type": "audio_start", "sample_rate": rate})
    for chunk in chunks:
        ws.send_bytes(chunk)
    ws.send_json({"type": end})


def expect_reply(ws, transcript):
    assert ws.receive_json() == {"type": "transcript", "text": transcript}
    assert ws.receive_json()["type"] == "reply_chunk"
    ws.receive_bytes()
    assert ws.receive_json()["type"] == "reply_end"


def test_live_transcription(tmp_path):
    stt = LiveSTT()
    budget = Budget(tmp_path / "u.json", prices=Prices.from_config({"stt": {"deepgram": 0.006}}))
    with TestClient(make_app(tmp_path, stt, budget)) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        stream(ws, [CHUNK, CHUNK, CHUNK])
        expect_reply(ws, "what time is it")
    assert stt.chunks == [CHUNK] * 3 and stt.rates == [16000]
    assert budget.day()["stt"] == pytest.approx(0.006 * 1.5 / 60)


def test_provider_without_live_mode_gets_a_wav(tmp_path):
    stt = FakeSTT("hello")
    with TestClient(make_app(tmp_path, stt)) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        stream(ws, [CHUNK, CHUNK], rate=22050)
        expect_reply(ws, "hello")
    with wave.open(io.BytesIO(stt.calls[0])) as w:
        assert (w.getframerate(), w.getsampwidth(), w.getnframes()) == (22050, 2, 16000)


def test_live_failure_falls_back_to_the_whole_recording(tmp_path):
    stt = LiveSTT(fail_after=1)
    with TestClient(make_app(tmp_path, stt)) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        stream(ws, [CHUNK, CHUNK, CHUNK])
        expect_reply(ws, "from the recording")
    with wave.open(io.BytesIO(stt.recordings[0])) as w:
        assert w.getnframes() == 3 * 8000  # nothing lost


def test_aborted_stream_is_dropped(tmp_path):
    stt = LiveSTT()
    with TestClient(make_app(tmp_path, stt)) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        stream(ws, [CHUNK], end="audio_abort")
        ws.send_json({"type": "text", "text": "next"})
        assert ws.receive_json()["type"] == "reply_chunk"  # no transcript or error from the aborted one


def test_over_long_stream_is_refused(tmp_path):
    stt = LiveSTT()
    app = make_app(tmp_path, stt, max_audio_bytes=len(CHUNK) * 2)
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        stream(ws, [CHUNK, CHUNK, CHUNK, CHUNK])
        assert ws.receive_json() == {"type": "error", "message": "Recording is too long."}
        ws.send_json({"type": "text", "text": "still there?"})
        assert ws.receive_json()["type"] == "reply_chunk"


@pytest.mark.parametrize("rate", [0, 4000, 96000, "fast"])
def test_bad_sample_rate(tmp_path, rate):
    with TestClient(make_app(tmp_path, LiveSTT())) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "audio_start", "sample_rate": rate})
        assert ws.receive_json()["type"] == "error"


# ---- Deepgram live API -------------------------------------------------------------------


def fake_deepgram_server(seen, supports_finalize=True):
    async def handler(ws):
        seen["path"] = ws.request.path
        seen["auth"] = ws.request.headers["Authorization"]
        async for message in ws:
            if isinstance(message, bytes):
                seen["audio"] += message
                await ws.send(json.dumps({"type": "Results", "is_final": False,
                                          "channel": {"alternatives": [{"transcript": "remind"}]}}))
                continue
            kind = json.loads(message)["type"]
            seen.setdefault("control", []).append(kind)
            if kind == "Finalize" and supports_finalize:
                await ws.send(json.dumps({"type": "Results", "is_final": True,
                                          "channel": {"alternatives": [{"transcript": "Remind me to call mum"}]}}))
                await ws.send(json.dumps({"type": "Results", "is_final": True, "from_finalize": True,
                                          "channel": {"alternatives": [{"transcript": "at five."}]}}))
            elif kind == "CloseStream":
                seen["closed"] = True
                if not supports_finalize:
                    for text in ("Remind me to call mum", "at five."):
                        await ws.send(json.dumps({"type": "Results", "is_final": True,
                                                  "channel": {"alternatives": [{"transcript": text}]}}))
                    await ws.send(json.dumps({"type": "Metadata"}))
                    await ws.close()
    return handler


@pytest.mark.parametrize("supports_finalize", [True, False])
async def test_deepgram_live_protocol(monkeypatch, supports_finalize):
    from websockets.asyncio.server import serve

    for var in ("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"):
        monkeypatch.delenv(var, raising=False)
    monkeypatch.setenv("DEEPGRAM_API_KEY", "dg-key")
    seen = {"audio": b""}

    async with serve(fake_deepgram_server(seen, supports_finalize), "127.0.0.1", 0) as server:
        port = server.sockets[0].getsockname()[1]
        stt = STT.create("deepgram", {"ws_url": f"ws://127.0.0.1:{port}/v1/listen", "finalize_timeout_s": 0.3},
                         http=None)

        async def audio():
            for _ in range(3):
                yield CHUNK
                await asyncio.sleep(0.01)

        started = asyncio.get_running_loop().time()
        text = await stt.transcribe_stream(audio(), 16000)
        took = asyncio.get_running_loop().time() - started
        for _ in range(50):  # the connection is closed in the background
            if seen.get("closed"):
                break
            await asyncio.sleep(0.02)

    assert text == "Remind me to call mum at five."
    assert seen["control"] == ["Finalize", "CloseStream"] and seen.get("closed")
    if supports_finalize:
        assert took < 0.3  # didn't wait for the connection to close
    assert seen["auth"] == "Token dg-key" and seen["audio"] == CHUNK * 3
    query = parse_qs(urlparse(seen["path"]).query)
    assert query["encoding"] == ["linear16"] and query["sample_rate"] == ["16000"]
    assert query["model"] == ["nova-3"] and query["channels"] == ["1"]


# ---- Pi client ---------------------------------------------------------------------------


def test_pcm16_conversion():
    from pi_client.providers.recorder.wav import to_pcm16

    pcm = to_pcm16(np.array([0.0, 1.0, -1.0, 2.0], dtype="float32"))
    assert np.frombuffer(pcm, "<i2").tolist() == [0, 32767, -32767, 32767]


class StreamingRecorder:
    sample_rate = 16000

    def __init__(self, pieces, result=b"RIFF"):
        self.pieces, self.result = pieces, result

    def record(self, on_audio=None):
        for piece in self.pieces:
            on_audio(piece)
        return self.result


def make_client(recorder, stream_audio=True):
    from pi_client.main import VoiceClient
    from pi_client.settings import ClientComponents, ClientSettings
    from tests.test_streaming import FakeConn, FakePlayer, FakeWakeWord

    class Conn(FakeConn):
        def send_event(self, event):
            self.sent.append(event["type"])
            if event["type"] == "audio_end":
                for e in self.script:
                    self.inbox.put(e)
            return True

        def send_audio(self, data):
            self.sent.append("chunk" if not data.startswith(b"RIFF") else "audio")
            if data.startswith(b"RIFF"):
                for e in self.script:
                    self.inbox.put(e)
            return True

    parts = ClientComponents(wake_word=FakeWakeWord(), recorder=recorder, player=FakePlayer(),
                             fallback_voice=SimpleNamespace(speak=lambda text: None))
    client = VoiceClient(ClientSettings("ws://x", TOKEN, reply_timeout_s=5, stream_audio=stream_audio),
                         parts, Conn())
    client.conn.script = [{"type": "reply", "text": "ok", "audio": b"wav"}]
    return client


def test_pi_streams_while_recording():
    client = make_client(StreamingRecorder([b"a", b"b"]))
    assert client.handle_turn() is False
    assert client.conn.sent == ["audio_start", "chunk", "chunk", "audio_end"]


def test_pi_aborts_when_it_was_not_speech():
    client = make_client(StreamingRecorder([b"a"], result=None))
    client.handle_turn()
    assert client.conn.sent == ["audio_start", "chunk", "audio_abort"]


def test_pi_streaming_can_be_turned_off():
    client = make_client(StreamingRecorder([b"a"]), stream_audio=False)
    client.parts.recorder.record = lambda: b"RIFF"
    client.handle_turn()
    assert client.conn.sent == ["audio"]
