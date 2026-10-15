"""Phase 3: web search providers and tools, spending tracking and caps."""

from __future__ import annotations

import io
import json
import wave
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import httpx
import pytest
from fastapi.testclient import TestClient

from core.registry import ConfigError
from server.agent import ERROR_REPLY, Agent
from server.app import build_agent, create_app
from server.assistant_tools import build_search_tool
from server.budget import Budget, Prices, wav_seconds
from server.components import Components, build_llm, build_search
from server.memory.store import MemoryStore
from server.providers import LLM, SEARCH
from server.providers.llm.base import LLMRequestError, TokenUsage
from server.settings import ServerSettings
from server.tooling import ToolRunner
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeSearch, FakeSTT, FakeTTS

TZ = ZoneInfo("Asia/Kolkata")
AUTH = {"Authorization": f"Bearer {TOKEN}"}
OPUS = {"input": 4.0, "output": 20.0, "cache_read": 0.2, "cache_write": 5.0}


class Clock:
    def __init__(self, start: datetime) -> None:
        self.now = start

    def __call__(self) -> datetime:
        return self.now


def prices(**overrides) -> Prices:
    table = {"llm": {"claude-opus-5-5": OPUS}, "stt": {"deepgram": 0.006}, "tts": {"openai": 0.015},
             "search": {"builtin": 0.01, "tavily": 0.008}}
    table.update(overrides)
    return Prices.from_config(table)


@pytest.fixture
def clock():
    return Clock(datetime(2026, 10, 15, 9, 0, tzinfo=TZ))


@pytest.fixture
def notifier():
    return FakeNotifier()


@pytest.fixture
def budget(tmp_path, clock, notifier):
    return Budget(tmp_path / "usage.json", timezone="Asia/Kolkata", daily_usd=1.0, monthly_usd=5.0,
                  prices=prices(), notifier=notifier, clock=clock)


def make_wav(seconds: float) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        w.writeframes(b"\0\0" * int(16000 * seconds))
    return buf.getvalue()


# ---- prices -----------------------------------------------------------------------------


def test_llm_cost_and_model_prefix():
    p = prices()
    u = TokenUsage("claude-opus-5-5", input_tokens=1000, output_tokens=100, cache_read_tokens=10_000)
    assert p.llm_cost(u) == pytest.approx(0.004 + 0.002 + 0.002)
    assert p.llm_cost(TokenUsage("claude-opus-5-5-20261001", input_tokens=1_000_000)) == pytest.approx(4.0)
    assert p.llm_cost(TokenUsage("llama3.2", input_tokens=1000)) is None


def test_missing_cache_rate_falls_back_to_input():
    p = prices(llm={"gpt-4o-mini": {"input": 0.15, "output": 0.6}})
    assert p.llm_cost(TokenUsage("gpt-4o-mini", cache_read_tokens=1_000_000)) == pytest.approx(0.15)


def test_bad_price_keys_are_rejected():
    with pytest.raises(ConfigError):
        Prices.from_config({"llm": {"m": {"inptu": 1.0}}})
    with pytest.raises(ConfigError):
        Prices.from_config({"stt": {"deepgram": "cheap"}})


def test_wav_seconds():
    assert wav_seconds(make_wav(1.5)) == pytest.approx(1.5)
    assert wav_seconds(b"x" * 32000) == pytest.approx(1.0)  # not a WAV: assume 16 kHz 16-bit


# ---- budget -----------------------------------------------------------------------------


async def test_records_each_category(budget):
    await budget.record_llm([TokenUsage("claude-opus-5-5", input_tokens=10_000, output_tokens=500, web_searches=2)])
    await budget.record_stt("deepgram", make_wav(30))
    await budget.record_tts("openai", "x" * 2000)
    await budget.record_search("tavily")
    day = budget.day()
    assert day["llm"] == pytest.approx(0.04 + 0.01)
    assert day["search"] == pytest.approx(0.02 + 0.008)
    assert day["stt"] == pytest.approx(0.003)
    assert day["tts"] == pytest.approx(0.03)
    assert budget.spent_today() == pytest.approx(0.111)
    saved = json.loads(budget._file.path.read_text())
    assert saved["days"]["2026-10-15"]["llm"] == pytest.approx(0.05)


async def test_unpriced_providers_count_as_free_and_are_reported(budget):
    await budget.record_llm([TokenUsage("llama3.2", input_tokens=10**6)])
    await budget.record_stt("groq", make_wav(60))
    assert budget.spent_today() == 0
    assert "model llama3.2" in budget.summary() and "speech-to-text groq" in budget.summary()


async def test_daily_limit_then_reset_at_midnight(budget, clock):
    assert budget.limit_message() is None
    await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=50_000)])  # 1.00 USD
    assert "today's spending limit" in budget.limit_message()
    clock.now += timedelta(days=1)
    assert budget.limit_message() is None
    assert budget.spent_this_month() == pytest.approx(1.0)


async def test_monthly_limit(budget, clock):
    for _ in range(6):
        await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=49_000)])  # 0.98 a day
        clock.now += timedelta(days=1)
    assert "this month's spending limit" in budget.limit_message()
    clock.now = datetime(2026, 11, 1, 0, 30, tzinfo=TZ)
    assert budget.limit_message() is None


async def test_zero_means_no_limit(tmp_path, clock):
    budget = Budget(tmp_path / "u.json", daily_usd=0, monthly_usd=0, prices=prices(), clock=clock)
    await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=10**6)])
    assert budget.limit_message() is None


async def test_warning_and_limit_notices_are_sent_once(budget, notifier):
    await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=42_500)])  # 0.85
    await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=500)])
    assert len(notifier.sent) == 1 and "0.85 of today's 1.00 USD" in notifier.sent[0]
    await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=10_000)])
    assert len(notifier.sent) == 2 and "reached today's spending limit" in notifier.sent[1]


async def test_old_days_are_pruned(budget, clock):
    await budget.record_search("tavily")
    clock.now += timedelta(days=401)
    await budget.record_search("tavily")
    assert list(json.loads(budget._file.path.read_text())["days"]) == [budget.today()]


# ---- agent and server -----------------------------------------------------------------------


def make_settings(**overrides) -> ServerSettings:
    return ServerSettings(**{"assistant_token": TOKEN, "timezone": "Asia/Kolkata", **overrides})


async def test_agent_records_llm_cost_and_stops_at_the_limit(budget):
    llm = FakeLLM(usage=[TokenUsage("claude-opus-5-5", output_tokens=50_000)])
    agent = Agent(llm, make_settings(), budget=budget)
    assert await agent.reply("hi") == "It is noon."
    assert budget.spent_today() == pytest.approx(1.0)
    assert "spending limit" in await agent.reply("hi again")
    assert len(llm.calls) == 1


async def test_failed_request_still_counts_what_it_used(budget):
    class Failing:
        async def generate(self, *args, **kwargs):
            raise LLMRequestError("boom", [TokenUsage("claude-opus-5-5", input_tokens=100_000)])

    assert await Agent(Failing(), make_settings(), budget=budget).reply("hi") == ERROR_REPLY
    assert budget.spent_today() == pytest.approx(0.4)


async def test_spending_tool(budget, tmp_path):
    llm = FakeLLM("You've spent about a cent.", tool_calls=[("get_spending", {})])
    parts = Components(llm=llm, stt=FakeSTT(), tts=FakeTTS(), notifier=FakeNotifier())
    agent = build_agent(parts, make_settings(), MemoryStore(tmp_path / "m"), budget)
    await budget.record_search("tavily")
    await agent.reply("how much have you cost today?")
    assert "get_spending" in llm.tool_names
    assert llm.tool_results[0].text.startswith("Today: 0.008 USD of 1.00 USD")


def make_app(tmp_path, budget, stt=None):
    parts = Components(llm=FakeLLM(), stt=stt or FakeSTT(), tts=FakeTTS(), notifier=FakeNotifier(),
                       names={"stt": "deepgram", "tts": "openai", "search": "none"})
    app = create_app(make_settings(), parts, MemoryStore(tmp_path / "m"), run_scheduler=False, budget=budget)
    return app, parts


def test_server_records_speech_costs(tmp_path, budget):
    app, _ = make_app(tmp_path, budget)
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(make_wav(10))
        assert ws.receive_json()["type"] == "transcript"
        assert ws.receive_json() == {"type": "reply_chunk", "text": "It is noon.", "audio": True}
        ws.receive_bytes()
        assert ws.receive_json()["type"] == "reply_end"
    assert budget.day()["stt"] == pytest.approx(0.001)
    assert budget.day()["tts"] == pytest.approx(0.015 * len("It is noon.") / 1000)


async def test_server_at_limit_answers_for_free(tmp_path, budget):
    await budget.record_llm([TokenUsage("claude-opus-5-5", output_tokens=50_000)])
    app, parts = make_app(tmp_path, budget)
    with TestClient(app) as client, client.websocket_connect("/ws", headers=AUTH) as ws:
        ws.send_bytes(make_wav(1))
        reply = ws.receive_json()
        ws.send_json({"type": "text", "text": "hello"})
        reply2 = ws.receive_json()
    for r in (reply, reply2):
        assert r["type"] == "reply" and r["audio"] is False and "spending limit" in r["text"]
    assert parts.stt.calls == [] and parts.llm.calls == []


# ---- web search tool ----------------------------------------------------------------------


async def test_search_tool_formats_results_and_counts_cost(budget):
    search = FakeSearch()
    run = ToolRunner([build_search_tool(search, "tavily", 3, budget)])
    result = await run("web_search", {"query": "  weather   london "})
    assert search.queries == ["weather london"]
    assert result.text == "1. Sunny in London\nhttps://weather.example/london\n21 degrees and sunny."
    assert budget.day()["search"] == pytest.approx(0.008)


async def test_search_tool_errors_go_to_the_model():
    run = ToolRunner([build_search_tool(FakeSearch(fail=True), "tavily")])
    assert (await run("web_search", {"query": "x"})).is_error
    assert (await run("web_search", {"query": "   "})).is_error
    empty = ToolRunner([build_search_tool(FakeSearch(results=[]), "tavily")])
    assert (await empty("web_search", {"query": "x"})).text == "No results."


async def test_agent_gets_search_tool_and_instructions(tmp_path):
    llm = FakeLLM()
    parts = Components(llm=llm, stt=FakeSTT(), tts=FakeTTS(), notifier=FakeNotifier(), search=FakeSearch(),
                       names={"search": "tavily"})
    await build_agent(parts, make_settings(), None, None).reply("news?")
    assert llm.tool_names == ["web_search"]
    assert "Web search:" in llm.calls[0][0]

    builtin = FakeLLM()
    parts = Components(llm=builtin, stt=FakeSTT(), tts=FakeTTS(), notifier=FakeNotifier(), names={"search": "builtin"})
    await build_agent(parts, make_settings(), None, None).reply("news?")
    assert builtin.tool_names == [] and "Web search:" in builtin.calls[0][0]


# ---- config wiring -------------------------------------------------------------------------


async def test_builtin_search_needs_a_model_that_has_it(monkeypatch):
    monkeypatch.setenv("ANTHROPIC_API_KEY", "x")
    config = {"llm": {"provider": "claude"}, "search": {"provider": "builtin", "builtin": {"max_uses": 2}}}
    async with httpx.AsyncClient() as http:
        llm = build_llm(config, http)
        assert llm._web_search == {"type": "web_search_20250305", "name": "web_search", "max_uses": 2}
        assert build_search(config, http) is None
        with pytest.raises(ConfigError, match="builtin"):
            build_llm({"llm": {"provider": "echo"}, "search": {"provider": "builtin"}}, http)
        assert build_search({"search": {"provider": "none"}}, http) is None


@pytest.mark.parametrize("name", ["serpapi", "exa"])
def test_search_placeholders_fail_clearly(name):
    with pytest.raises(ConfigError, match="placeholder"):
        SEARCH.create(name, {})


async def test_search_provider_requests(monkeypatch):
    monkeypatch.setenv("TAVILY_API_KEY", "tv")
    monkeypatch.setenv("BRAVE_API_KEY", "br")
    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.url.host == "api.tavily.com":
            return httpx.Response(200, json={"results": [{"title": "T", "url": "https://t", "content": "tav"}]})
        if request.url.host == "api.search.brave.com":
            return httpx.Response(200, json={"web": {"results": [
                {"title": "B", "url": "https://b", "description": "<strong>bold</strong> &amp; more"}]}})
        return httpx.Response(200, json={"results": [{"title": "S", "url": "https://s", "content": "sx"}]})

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        tav = await SEARCH.create("tavily", {}, http=http).search("q", 3)
        brave = await SEARCH.create("brave", {"country": "IN"}, http=http).search("q", 3)
        sx = await SEARCH.create("searxng", {"base_url": "http://127.0.0.1:8888/"}, http=http).search("q", 3)
    assert tav[0].snippet == "tav" and brave[0].snippet == "bold & more" and sx[0].url == "https://s"
    tavily_req, brave_req, sx_req = seen
    assert tavily_req.headers["authorization"] == "Bearer tv"
    assert json.loads(tavily_req.content)["max_results"] == 3
    assert brave_req.headers["x-subscription-token"] == "br" and brave_req.url.params["country"] == "IN"
    assert str(sx_req.url) == "http://127.0.0.1:8888/search?q=q&format=json&language=en"


# ---- provider usage reporting ----------------------------------------------------------------


async def test_claude_builtin_search_pause_turn_and_usage():
    import anthropic
    import httpx2

    requests = []
    replies = [
        ("pause_turn", [{"type": "server_tool_use", "id": "srv1", "name": "web_search", "input": {"query": "q"}}],
         {"input_tokens": 100, "output_tokens": 10, "server_tool_use": {"web_search_requests": 1, "web_fetch_requests": 0}}),
        ("end_turn", [{"type": "text", "text": "It's 21 degrees"}, {"type": "text", "text": ", says the BBC."}],
         {"input_tokens": 200, "output_tokens": 20, "cache_read_input_tokens": 50,
          "server_tool_use": {"web_search_requests": 1, "web_fetch_requests": 0}}),
    ]

    def handler(request):
        requests.append(json.loads(request.read()))
        stop, content, usage = replies[len(requests) - 1]
        return httpx2.Response(200, json={
            "id": f"msg_{len(requests)}", "type": "message", "role": "assistant", "model": "claude-opus-5-5",
            "content": content, "stop_reason": stop, "stop_sequence": None, "usage": usage})

    client = anthropic.AsyncAnthropic(
        api_key="x", http_client=anthropic.DefaultAsyncHttpxClient(transport=httpx2.MockTransport(handler)))
    llm = LLM.create("claude", {}, client=client, web_search={"max_uses": 3})
    reply = await llm.generate("SYS", [{"role": "user", "content": "weather?"}])
    assert reply.text == "It's 21 degrees, says the BBC."
    assert requests[0]["tools"] == [{"type": "web_search_20250305", "name": "web_search", "max_uses": 3}]
    # The paused turn is sent back unchanged with no new user message.
    assert [m["role"] for m in requests[1]["messages"]] == ["user", "assistant"]
    assert [(u.input_tokens, u.output_tokens, u.cache_read_tokens, u.web_searches) for u in reply.usage] == [
        (100, 10, 0, 1), (200, 20, 50, 1)]


async def test_openai_compatible_reports_usage():
    def handler(request):
        return httpx.Response(200, json={
            "model": "gpt-4o-mini", "usage": {"prompt_tokens": 120, "completion_tokens": 8,
                                              "prompt_tokens_details": {"cached_tokens": 100}},
            "choices": [{"finish_reason": "stop", "message": {"content": "Hi"}}]})

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = LLM.create("openai_compatible", {"api_key_env": ""}, http=http)
        reply = await llm.generate("SYS", [{"role": "user", "content": "hi"}])
    assert reply.usage == [TokenUsage("gpt-4o-mini", input_tokens=20, output_tokens=8, cache_read_tokens=100)]


async def test_openai_compatible_failure_keeps_usage():
    calls = []

    def handler(request):
        calls.append(1)
        if len(calls) == 1:
            return httpx.Response(200, json={"usage": {"prompt_tokens": 50, "completion_tokens": 5}, "choices": [
                {"finish_reason": "tool_calls", "message": {"content": None, "tool_calls": [
                    {"id": "c1", "type": "function", "function": {"name": "web_search", "arguments": "{}"}}]}}]})
        return httpx.Response(500)

    async def run_tool(name, args):
        from server.providers.llm.base import ToolResult
        return ToolResult("ok")

    from server.providers.llm.base import ToolSpec
    spec = ToolSpec("web_search", "s", {"type": "object", "properties": {}})
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = LLM.create("openai_compatible", {"api_key_env": ""}, http=http)
        with pytest.raises(LLMRequestError) as exc:
            await llm.generate("SYS", [{"role": "user", "content": "hi"}], [spec], run_tool)
    assert exc.value.usage[0].input_tokens == 50
