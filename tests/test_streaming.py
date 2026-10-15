"""Phase 4: replies spoken sentence by sentence as they're written, and
interrupting a reply with the wake word."""

from __future__ import annotations

import asyncio
import json
import queue
import threading
import time
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

from server.agent import ERROR_REPLY, FALLBACK_REPLY, Agent
from server.app import create_app
from server.components import Components
from server.memory.store import MemoryStore
from server.providers import LLM
from server.providers.llm.base import LLMReply, ToolResult, ToolSpec, TokenUsage
from server.providers.llm.claude import _echo_content
from server.settings import ServerSettings
from server.speech_stream import SentenceSplitter
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeSTT, FakeTTS

AUTH = {"Authorization": f"Bearer {TOKEN}"}


def settings(**overrides) -> ServerSettings:
    return ServerSettings(**{"assistant_token": TOKEN, **overrides})


class StreamingLLM:
    """Streams ``pieces`` through on_text. With ``hang_after``, stops after
    that many pieces and waits forever (until cancelled)."""

    def __init__(self, pieces, refused=False, fail=False, hang_after=None):
        self.pieces, self.refused, self.fail, self.hang_after = pieces, refused, fail, hang_after
        self.started = asyncio.Event()

    async def generate(self, system, messages, tools=(), run_tool=None, on_text=None):
        for i, piece in enumerate(self.pieces):
            if self.hang_after is not None and i == self.hang_after:
                self.started.set()
                try:
                    await asyncio.Event().wait()
                except asyncio.CancelledError as exc:
                    exc.llm_usage = [TokenUsage("claude-opus-5-5", input_tokens=100)]
                    raise
            await on_text(piece)
        if self.fail:
            raise RuntimeError("model down")
        return LLMReply("".join(self.pieces), refused=self.refused)


# ---- sentence splitting -------------------------------------------------------------------


def split(text, step=5, **kw):
    s = SentenceSplitter(**kw)
    out = []
    for i in range(0, len(text), step):
        out += s.feed(text[i:i + step])
    rest = s.flush()
    return out + ([rest] if rest else [])


def test_splits_sentences_but_not_abbreviations_or_decimals():
    assert split("Dr. Smith says it costs 3.5 dollars. Is that right? Yes!") == [
        "Dr. Smith says it costs 3.5 dollars.", "Is that right?", "Yes!"]


def test_long_text_is_cut_at_a_comma():
    text = "word " * 20 + "end, " + "more " * 40
    parts = split(text, max_chars=120)
    assert parts[0].endswith("end,") and all(len(p) <= 120 for p in parts)
    assert " ".join(parts).split() == text.split()


def test_newlines_end_a_chunk():
    assert split("First line of text\nSecond line of text") == ["First line of text", "Second line of text"]


# ---- agent ---------------------------------------------------------------------------------


async def collect(agent, text):
    pieces = []

    async def on_text(piece):
        pieces.append(piece)

    result = await agent.reply(text, on_text=on_text)
    return result, pieces


async def test_agent_streams_and_saves(tmp_path):
    memory = MemoryStore(tmp_path / "m")
    agent = Agent(StreamingLLM(["It is ", "noon."]), settings(), memory)
    result, pieces = await collect(agent, "time?")
    assert result == "It is noon." and pieces == ["It is ", "noon."]
    assert memory.conversation_messages()[-1]["content"] == "It is noon."


async def test_non_streaming_provider_is_spoken_whole():
    result, pieces = await collect(Agent(FakeLLM("All at once."), settings()), "hi")
    assert result == "All at once." and pieces == ["All at once."]


@pytest.mark.parametrize("llm,apology", [
    (StreamingLLM(["Here is how to "], refused=True), FALLBACK_REPLY),
    (StreamingLLM(["Let me think. "], fail=True), ERROR_REPLY),
])
async def test_failure_after_partial_answer_appends_an_apology(tmp_path, llm, apology):
    memory = MemoryStore(tmp_path / "m")
    result, pieces = await collect(Agent(llm, settings(), memory), "hi")
    assert pieces[-1] == f" {apology}"
    assert result.endswith(apology)
    assert memory.conversation_messages() == []


async def test_interrupted_reply_saves_what_was_spoken(tmp_path):
    from server.budget import Budget, Prices

    memory = MemoryStore(tmp_path / "m")
    budget = Budget(tmp_path / "u.json", prices=Prices.from_config({"llm": {"claude-opus-5-5": {"input": 4.0}}}))
    llm = StreamingLLM(["The first part. ", "never said"], hang_after=1)
    agent = Agent(llm, settings(), memory, budget=budget)
    task = asyncio.create_task(collect(agent, "tell me a story"))
    await llm.started.wait()
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task
    assert memory.conversation_messages()[-1]["content"] == "The first part. [interrupted by the user]"
    assert budget.spent_today() == pytest.approx(0.0004)


# ---- server --------------------------------------------------------------------------------


def make_app(tmp_path, llm, **overrides):
    parts = Components(llm=llm, stt=FakeSTT(), tts=FakeTTS(), notifier=FakeNotifier())
    memory = MemoryStore(tmp_path / "m")
    return create_app(settings(**overrides), parts, memory, run_scheduler=False), memory


def test_reply_arrives_sentence_by_sentence(tmp_path):
    app, _ = make_app(tmp_path, StreamingLLM(["It's sunny ", "in London. Expect ", "rain tomorrow."]))
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "text", "text": "weather?"})
        assert ws.receive_json() == {"type": "reply_chunk", "text": "It's sunny in London.", "audio": True}
        assert ws.receive_bytes() == b"RIFFIt's sunny in London."
        assert ws.receive_json() == {"type": "reply_chunk", "text": "Expect rain tomorrow.", "audio": True}
        assert ws.receive_bytes() == b"RIFFExpect rain tomorrow."
        assert ws.receive_json() == {"type": "reply_end", "text": "It's sunny in London. Expect rain tomorrow."}


def test_streaming_can_be_turned_off(tmp_path):
    app, _ = make_app(tmp_path, StreamingLLM(["One. ", "Two."]), stream_replies=False)
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "text", "text": "count"})
        assert ws.receive_json() == {"type": "reply", "text": "One. Two.", "audio": True}


def test_cancel_stops_the_reply_and_the_next_request_works(tmp_path):
    llm = StreamingLLM(["The first part is here. ", "and the rest"], hang_after=1)
    app, memory = make_app(tmp_path, llm)
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "text", "text": "long story"})
        assert ws.receive_json()["type"] == "reply_chunk"  # the first sentence ends at the space
        ws.receive_bytes()
        ws.send_json({"type": "cancel"})
        assert ws.receive_json() == {"type": "cancelled"}
        llm.hang_after = None
        ws.send_json({"type": "text", "text": "again"})
        for _ in range(2):
            assert ws.receive_json()["type"] == "reply_chunk"
            ws.receive_bytes()
        assert ws.receive_json()["type"] == "reply_end"
    turns = memory.conversation_messages()
    assert turns[1]["content"] == "The first part is here. [interrupted by the user]"


def test_cancel_with_nothing_running_is_acknowledged(tmp_path):
    app, _ = make_app(tmp_path, FakeLLM())
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_json({"type": "cancel"})
        assert ws.receive_json() == {"type": "cancelled"}


# ---- Claude streaming ----------------------------------------------------------------------


def sse(events):
    return "".join(f"event: {e['type']}\ndata: {json.dumps(e)}\n\n" for e in events).encode()


def message_events(blocks, stop_reason, usage=None):
    """SSE events for one streamed message; ``blocks`` are text strings or tool_use dicts."""
    events = [{"type": "message_start", "message": {
        "id": "msg_1", "type": "message", "role": "assistant", "model": "claude-opus-5-5", "content": [],
        "stop_reason": None, "stop_sequence": None, "usage": {"input_tokens": 50, "output_tokens": 1}}}]
    for i, block in enumerate(blocks):
        if isinstance(block, str):
            events.append({"type": "content_block_start", "index": i, "content_block": {"type": "text", "text": ""}})
            for word in block.split(" "):
                events.append({"type": "content_block_delta", "index": i,
                               "delta": {"type": "text_delta", "text": word + " "}})
        else:
            events.append({"type": "content_block_start", "index": i,
                           "content_block": {**block, "input": {}}})
            events.append({"type": "content_block_delta", "index": i,
                           "delta": {"type": "input_json_delta", "partial_json": json.dumps(block["input"])}})
        events.append({"type": "content_block_stop", "index": i})
    events.append({"type": "message_delta", "delta": {"stop_reason": stop_reason, "stop_sequence": None},
                   "usage": usage or {"output_tokens": 20}})
    events.append({"type": "message_stop"})
    return sse(events)


async def test_claude_streams_text_through_a_tool_call():
    import anthropic
    import httpx2

    bodies = [
        message_events([{"type": "tool_use", "id": "tu1", "name": "remember_fact", "input": {"text": "likes tea"}}],
                       "tool_use"),
        message_events(["Got it, I'll remember."], "end_turn"),
    ]
    requests = []

    def handler(request):
        requests.append(json.loads(request.read()))
        return httpx2.Response(200, content=bodies[len(requests) - 1],
                               headers={"content-type": "text/event-stream"})

    client = anthropic.AsyncAnthropic(
        api_key="x", http_client=anthropic.DefaultAsyncHttpxClient(transport=httpx2.MockTransport(handler)))
    llm = LLM.create("claude", {}, client=client)
    seen, pieces = [], []

    async def run_tool(name, args):
        seen.append((name, args))
        return ToolResult("Saved.")

    async def on_text(piece):
        pieces.append(piece)

    spec = ToolSpec("remember_fact", "Save a fact.", {"type": "object", "properties": {"text": {"type": "string"}}})
    reply = await llm.generate("SYS", [{"role": "user", "content": "I like tea"}], [spec], run_tool, on_text)
    assert seen == [("remember_fact", {"text": "likes tea"})]
    assert "".join(pieces).strip() == "Got it, I'll remember." == reply.text
    assert all(r["stream"] is True for r in requests)
    assert requests[0]["fallbacks"] == "default"
    assert [u.input_tokens for u in reply.usage] == [50, 50]


def test_echo_after_fallback_drops_declined_model_internals():
    def block(type_, **kw):
        return SimpleNamespace(type=type_, **kw)

    content = [
        block("thinking", thinking=""), block("text", text="Part one "),
        block("tool_use", id="old"), block("server_tool_use", id="s1"), block("web_search_tool_result", tool_use_id="s1"),
        block("server_tool_use", id="s2"),  # no result: dropped
        block("fallback"),
        block("thinking", thinking=""), block("text", text="continued."), block("tool_use", id="new"),
    ]
    kept = [(b.type, getattr(b, "id", None)) for b in _echo_content(content)]
    assert kept == [("text", None), ("server_tool_use", "s1"), ("web_search_tool_result", None),
                    ("thinking", None), ("text", None), ("tool_use", "new")]
    plain = [block("text", text="hi")]
    assert _echo_content(plain) == plain


# ---- Pi client -----------------------------------------------------------------------------


class FakeConn:
    """Delivers ``script`` (the server's answer) once the command is sent."""

    def __init__(self):
        self.inbox = queue.Queue()
        self.sent = []
        self.script = []

    def send_audio(self, wav):
        self.sent.append("audio")
        for event in self.script:
            self.inbox.put(event)
        return True

    def send_cancel(self):
        self.sent.append("cancel")
        return True


class FakeWakeWord:
    def __init__(self):
        self.callback = None

    def start(self, on_detected):
        self.callback = on_detected

    def stop(self):
        self.callback = None


class FakePlayer:
    def __init__(self, play_s=0.0):
        self.played, self.cues = [], []
        self.play_s = play_s
        self.stopped = threading.Event()

    def play_wav(self, wav):
        self.played.append(wav)
        self.stopped.wait(self.play_s)

    def play_cue(self, name):
        self.cues.append(name)

    def stop(self):
        self.stopped.set()


def make_client(play_s=0.0, interrupt=True):
    from pi_client.main import VoiceClient
    from pi_client.settings import ClientComponents, ClientSettings

    parts = ClientComponents(
        wake_word=FakeWakeWord(),
        recorder=SimpleNamespace(record=lambda: b"RIFF"),
        player=FakePlayer(play_s),
        fallback_voice=SimpleNamespace(speak=lambda text: None),
    )
    cfg = ClientSettings("ws://x", TOKEN, reply_timeout_s=5, interrupt_with_wake_word=interrupt)
    return VoiceClient(cfg, parts, FakeConn())


def chunk(text):
    return {"type": "reply_chunk", "text": text, "audio": text.encode()}


def test_pi_plays_chunks_in_order():
    client = make_client()
    client.conn.script = [{"type": "transcript", "text": "hi"}, chunk("One."), chunk("Two."),
                          {"type": "reply_end", "text": "One. Two."}]
    assert client.handle_turn() is False
    assert client.parts.player.played == [b"One.", b"Two."]
    assert client.conn.sent == ["audio"]


def test_pi_wake_word_interrupts_and_ignores_the_rest():
    client = make_client(play_s=5)  # the first sentence would play for 5 seconds
    client.conn.script = [chunk("A long first sentence.")]

    def say_wake_word():
        while client.parts.wake_word.callback is None:  # listening starts with the first chunk
            time.sleep(0.01)
        client.parts.wake_word.callback()

    threading.Thread(target=say_wake_word, daemon=True).start()
    started = time.monotonic()
    assert client.handle_turn() is True
    assert time.monotonic() - started < 2  # playback was cut off
    assert client.conn.sent == ["audio", "cancel"] and client.awaiting_cancel

    # Leftovers of the interrupted reply are dropped; announcements are kept.
    for event in (chunk("Second sentence."), {"type": "reply_end", "text": ""},
                  {"type": "announcement", "text": "Reminder", "audio": None}, {"type": "cancelled"}):
        client.conn.inbox.put(event)
    client._drain_inbox()
    assert not client.awaiting_cancel
    assert [e["type"] for e in client.pending] == ["announcement"]
    assert client.parts.player.played == [b"A long first sentence."]


def test_pi_without_interrupt_does_not_listen_during_replies():
    client = make_client(interrupt=False)
    client.conn.script = [chunk("Hello."), {"type": "reply_end", "text": "Hello."}]
    assert client.handle_turn() is False
    assert client.parts.wake_word.callback is None


def test_pi_still_handles_a_whole_reply():
    client = make_client()
    client.conn.script = [{"type": "reply", "text": "Limit reached.", "audio": None}]
    spoken = []
    client.parts.fallback_voice.speak = spoken.append
    assert client.handle_turn() is False
    assert spoken == ["Limit reached."]


# ---- OpenAI-compatible / Ollama streaming ---------------------------------------------------


def openai_sse(chunks, usage=None):
    lines = [f"data: {json.dumps({'model': 'qwen2.5:7b', 'choices': [c]})}\n\n" for c in chunks]
    if usage:
        lines.append(f"data: {json.dumps({'model': 'qwen2.5:7b', 'choices': [], 'usage': usage})}\n\n")
    lines.append("data: [DONE]\n\n")
    return "".join(lines).encode()


async def test_ollama_streams_text_and_tool_calls():
    import httpx

    replies = [
        # Tool call split across chunks: name first, arguments in two pieces.
        openai_sse([
            {"delta": {"tool_calls": [{"index": 0, "id": "c1", "function": {"name": "remember_fact", "arguments": ""}}]}},
            {"delta": {"tool_calls": [{"index": 0, "function": {"arguments": '{"text": "likes'}}]}},
            {"delta": {"tool_calls": [{"index": 0, "function": {"arguments": ' tea"}'}}]}, "finish_reason": "tool_calls"},
        ], usage={"prompt_tokens": 300, "completion_tokens": 12}),
        openai_sse([{"delta": {"content": "Got it. "}}, {"delta": {"content": "I'll remember."}},
                    {"delta": {}, "finish_reason": "stop"}], usage={"prompt_tokens": 320, "completion_tokens": 6}),
    ]
    requests = []

    def handler(request):
        requests.append(json.loads(request.content))
        return httpx.Response(200, content=replies[len(requests) - 1], headers={"content-type": "text/event-stream"})

    seen, pieces = [], []

    async def run_tool(name, args):
        seen.append((name, args))
        return ToolResult("Saved as f1.")

    async def on_text(piece):
        pieces.append(piece)

    spec = ToolSpec("remember_fact", "Save a fact.", {"type": "object", "properties": {"text": {"type": "string"}}})
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = LLM.create("ollama", {}, http=http)
        reply = await llm.generate("SYS", [{"role": "user", "content": "I like tea"}], [spec], run_tool, on_text)
    assert seen == [("remember_fact", {"text": "likes tea"})]
    assert pieces == ["Got it. ", "I'll remember."] and reply.text == "Got it. I'll remember."
    assert requests[0]["stream"] is True and requests[0]["model"] == "qwen2.5:7b"
    assert requests[1]["messages"][-2]["tool_calls"][0]["function"] == {
        "name": "remember_fact", "arguments": '{"text": "likes tea"}'}
    assert requests[1]["messages"][-1] == {"role": "tool", "tool_call_id": "c1", "content": "Saved as f1."}
    assert [(u.model, u.input_tokens, u.output_tokens) for u in reply.usage] == [
        ("qwen2.5:7b", 300, 12), ("qwen2.5:7b", 320, 6)]


async def test_ollama_stream_without_ids_or_usage():
    import httpx

    body = openai_sse([
        {"delta": {"tool_calls": [{"function": {"name": "list_reminders", "arguments": "{}"}}]}, "finish_reason": "tool_calls"},
    ])
    calls = []

    def handler(request):
        calls.append(1)
        if len(calls) == 1:
            return httpx.Response(200, content=body)
        return httpx.Response(200, content=openai_sse([{"delta": {"content": "None."}}]))

    async def run_tool(name, args):
        return ToolResult("No reminders.")

    async def on_text(piece):
        pass

    spec = ToolSpec("list_reminders", "List.", {"type": "object", "properties": {}})
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        reply = await LLM.create("ollama", {}, http=http).generate("S", [{"role": "user", "content": "x"}],
                                                                    [spec], run_tool, on_text)
    assert reply.text == "None." and reply.usage[0].input_tokens == 0


async def test_streaming_can_be_disabled_per_provider():
    import httpx

    def handler(request):
        assert "stream" not in json.loads(request.content)
        return httpx.Response(200, json={"choices": [{"finish_reason": "stop", "message": {"content": "Whole."}}]})

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = LLM.create("ollama", {"stream": False}, http=http)
        result, pieces = await collect(Agent(llm, settings()), "hi")
    assert result == "Whole." and pieces == ["Whole."]


@pytest.mark.parametrize("stream", [True, False])
async def test_ollama_errors_keep_the_explanation(stream):
    import httpx

    def handler(request):
        return httpx.Response(404, json={"error": {"message": 'model "qwen2.5:7b" not found, try pulling it first'}})

    async def on_text(piece):
        pass

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = LLM.create("ollama", {"stream": stream}, http=http)
        with pytest.raises(Exception, match="not found, try pulling it first"):
            await llm.generate("S", [{"role": "user", "content": "x"}], on_text=on_text)


async def test_ollama_error_partway_through_a_stream():
    import httpx

    body = b'data: {"error": {"message": "out of memory"}}\n\n'
    async with httpx.AsyncClient(transport=httpx.MockTransport(lambda r: httpx.Response(200, content=body))) as http:
        llm = LLM.create("ollama", {}, http=http)

        async def on_text(piece):
            pass

        with pytest.raises(Exception, match="out of memory"):
            await llm.generate("S", [{"role": "user", "content": "x"}], on_text=on_text)


def test_missing_wake_word_model_says_what_to_do(tmp_path):
    from core.registry import ConfigError
    from pi_client.providers.wake_word.custom_cnn import CustomCNNWakeWord

    with pytest.raises(ConfigError, match="keyboard"):
        CustomCNNWakeWord(model_path=str(tmp_path / "missing.pt"))
