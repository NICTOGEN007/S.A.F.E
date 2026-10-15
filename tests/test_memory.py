"""Memory: JSON files, daily reset, facts, notes, reminders, tools, scheduler."""

from __future__ import annotations

import json
import os
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import httpx
import pytest

from server.agent import Agent
from server.devices import DeviceHub
from server.memory.jsonfile import JsonFile, MemoryFileError
from server.memory.store import MemoryActionError, MemoryStore
from server.memory.tools import ToolRunner, build_memory_tools
from server.providers import LLM
from server.providers.llm.base import ToolResult, ToolSpec
from server.reminders import ReminderScheduler
from server.settings import ServerSettings
from tests.conftest import TOKEN
from tests.fakes import FakeLLM, FakeNotifier, FakeTTS

TZ = ZoneInfo("Asia/Kolkata")


class Clock:
    def __init__(self, start: datetime) -> None:
        self.now = start

    def __call__(self) -> datetime:
        return self.now


@pytest.fixture
def clock():
    return Clock(datetime(2026, 10, 15, 10, 0, tzinfo=TZ))


@pytest.fixture
def store(tmp_path, clock):
    return MemoryStore(tmp_path / "mem", timezone="Asia/Kolkata", clock=clock, history_turns=2, max_facts=3)


# ---- JSON file safety --------------------------------------------------------


def test_jsonfile_writes_atomically_with_backup(tmp_path):
    f = JsonFile(tmp_path / "x.json", {"items": []})
    f.write({"items": [1]})
    f.write({"items": [1, 2]})
    assert json.loads((tmp_path / "x.json").read_text()) == {"items": [1, 2]}
    assert json.loads((tmp_path / "x.json.bak").read_text()) == {"items": [1]}
    assert not (tmp_path / "x.json.tmp").exists()
    assert oct((tmp_path / "x.json").stat().st_mode & 0o777) == "0o600"


def test_jsonfile_picks_up_hand_edits(tmp_path):
    path = tmp_path / "x.json"
    f = JsonFile(path, {"items": []})
    f.write({"items": [1]})
    path.write_text('{"items": [1, 2, 3]}')
    os.utime(path, ns=(1, 1))  # make sure the mtime differs
    assert f.read()["items"] == [1, 2, 3]


def test_broken_hand_edit_keeps_last_good_copy_and_blocks_writes(tmp_path):
    path = tmp_path / "x.json"
    f = JsonFile(path, {"items": []})
    f.write({"items": [1]})
    path.write_text('{"items": [1,,]}')
    os.utime(path, ns=(1, 1))
    assert f.read()["items"] == [1]
    with pytest.raises(MemoryFileError, match="not valid JSON"):
        f.write({"items": [9]})
    assert path.read_text() == '{"items": [1,,]}'  # the user's edit is not overwritten


def test_corrupt_file_at_startup_fails_loudly(tmp_path):
    (tmp_path / "mem").mkdir()
    (tmp_path / "mem" / "facts.json").write_text("{oops")
    with pytest.raises(MemoryFileError):
        MemoryStore(tmp_path / "mem")


# ---- conversation: daily reset at 04:00 ------------------------------------------


async def test_conversation_persists_and_resets_at_4am(tmp_path, store, clock):
    clock.now = datetime(2026, 10, 15, 23, 0, tzinfo=TZ)
    await store.add_turn("q1", "a1")
    clock.now = datetime(2026, 10, 16, 3, 30, tzinfo=TZ)  # after midnight, before 4 AM
    assert [m["content"] for m in store.conversation_messages()] == ["q1", "a1"]
    # survives a restart
    reopened = MemoryStore(tmp_path / "mem", timezone="Asia/Kolkata", clock=clock)
    assert len(reopened.conversation_messages()) == 2
    clock.now = datetime(2026, 10, 16, 4, 0, tzinfo=TZ)
    assert store.conversation_messages() == []
    await store.add_turn("q2", "a2")
    assert [m["content"] for m in store.conversation_messages()] == ["q2", "a2"]


async def test_conversation_keeps_last_n_turns(store):
    for i in range(3):
        await store.add_turn(f"q{i}", f"a{i}")
    assert [m["content"] for m in store.conversation_messages()] == ["q1", "a1", "q2", "a2"]


# ---- facts and notes -----------------------------------------------------------


async def test_facts_add_update_forget_and_dedupe(store):
    f1 = await store.add_fact("  User's sister is   Aisha ")
    assert f1 == {**f1, "id": "f1", "text": "User's sister is Aisha"}
    assert (await store.add_fact("user's sister is aisha"))["id"] == "f1"  # no duplicate
    await store.update_fact("f1", "User's sister is Sara")
    assert store.facts()[0]["text"] == "User's sister is Sara"
    await store.forget_fact("f1")
    assert store.facts() == []
    with pytest.raises(MemoryActionError):
        await store.forget_fact("f1")


async def test_facts_limit(store):
    for i in range(3):
        await store.add_fact(f"fact {i}")
    with pytest.raises(MemoryActionError, match="full"):
        await store.add_fact("one too many")
    with pytest.raises(MemoryActionError, match="300"):
        await store.update_fact("f1", "x" * 301)


async def test_ids_survive_hand_edited_ids(store):
    await store.add_fact("a")
    await store.forget_fact("f1")
    assert (await store.add_fact("b"))["id"] == "f1"
    assert (await store.add_fact("c"))["id"] == "f2"


async def test_note_search(store):
    await store.add_note("The wifi password is on the back of the router")
    await store.add_note("Dentist is Dr. Rao on MG Road")
    await store.add_note("Router admin login is in the drawer")
    found = store.search_notes("where is the router password")
    assert [n["id"] for n in found] == ["n1", "n3"]
    assert store.search_notes("")[0]["id"] == "n3"  # newest first
    assert store.search_notes("banana") == []


# ---- reminders -------------------------------------------------------------------


async def test_reminder_lifecycle(store, clock):
    r = await store.add_reminder("Call the bank", clock.now + timedelta(hours=1))
    assert r["id"] == "r1" and r["status"] == "pending"
    assert store.due_reminders() == []
    clock.now += timedelta(hours=1)
    assert [x["id"] for x in store.due_reminders()] == ["r1"]
    await store.mark_delivered("r1")
    assert store.reminders() == []
    assert store.reminders(include_finished=True)[0]["status"] == "delivered"
    await store.snooze_reminder("r1", 10)  # "remind me again in 10 minutes"
    assert store.reminders()[0]["due"] == (clock.now + timedelta(minutes=10)).isoformat(timespec="seconds")


async def test_past_reminder_rejected(store, clock):
    with pytest.raises(MemoryActionError, match="passed"):
        await store.add_reminder("too late", clock.now - timedelta(hours=1))


async def test_repeating_reminder_reschedules(store, clock):
    await store.add_reminder("Take medicine", clock.now + timedelta(minutes=5), repeat="daily")
    clock.now += timedelta(days=2, minutes=10)  # server was down for two days
    r = await store.mark_delivered("r1")
    assert r["status"] == "pending"
    assert datetime.fromisoformat(r["due"]) == datetime(2026, 10, 18, 10, 5, tzinfo=TZ)


async def test_snoozing_a_repeating_reminder_adds_a_one_off(store, clock):
    await store.add_reminder("Take medicine", clock.now + timedelta(minutes=5), repeat="daily")
    snoozed = await store.snooze_reminder("r1", 15)
    assert snoozed["id"] == "r2" and snoozed["repeat"] is None
    assert store.reminders()[0]["id"] == "r1"  # original schedule untouched


async def test_cancel(store, clock):
    await store.add_reminder("x", clock.now + timedelta(hours=1))
    await store.cancel_reminder("r1")
    assert store.reminders() == []
    with pytest.raises(MemoryActionError, match="already"):
        await store.cancel_reminder("r1")


# ---- tools -------------------------------------------------------------------------


async def test_tools_create_reminder_in_local_time(store):
    run = ToolRunner(build_memory_tools(store))
    result = await run("create_reminder", {"text": "Call mom", "due": "2026-10-16T15:00"})
    assert not result.is_error and "r1" in result.text
    assert store.reminders()[0]["due"] == "2026-10-16T15:00:00+05:30"
    listed = await run("list_reminders", {})
    assert "Call mom" in listed.text and "Friday 16 October at 03:00 PM" in listed.text


async def test_tools_report_errors_to_the_model(store):
    run = ToolRunner(build_memory_tools(store))
    assert (await run("create_reminder", {"text": "x", "due": "tomorrow"})).is_error
    assert (await run("forget_fact", {"id": "f99"})).is_error
    assert (await run("remember_fact", {})).text == "Error: missing argument 'text'"
    assert (await run("no_such_tool", {})).is_error


async def test_agent_saves_fact_and_shows_it_next_turn(store):
    settings = ServerSettings(assistant_token=TOKEN, timezone="Asia/Kolkata")
    llm = FakeLLM("Nice to meet you, I'll remember that.", tool_calls=[("remember_fact", {"text": "User's name is Fahad"})])
    agent = Agent(llm, settings, store)
    await agent.reply("my name is Fahad")
    assert "remember_fact" in llm.tool_names and "create_reminder" in llm.tool_names
    assert store.facts()[0]["text"] == "User's name is Fahad"

    llm.tool_calls = []
    await agent.reply("what's my name?")
    system, messages = llm.calls[-1]
    assert "[f1] User's name is Fahad" in system
    assert "Only call\ncreate_reminder after they say yes" in system or "after they say yes" in system
    assert [m["role"] for m in messages] == ["user", "assistant", "user"]


# ---- provider tool loops ---------------------------------------------------------------


async def test_openai_compatible_tool_loop():
    requests = []

    def handler(request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content)
        requests.append(body)
        if len(requests) == 1:
            return httpx.Response(200, json={"choices": [{"finish_reason": "tool_calls", "message": {
                "content": None,
                "tool_calls": [{"id": "c1", "type": "function",
                                "function": {"name": "remember_fact", "arguments": '{"text": "likes tea"}'}}]}}]})
        return httpx.Response(200, json={"choices": [{"finish_reason": "stop", "message": {"content": "Noted!"}}]})

    seen = []

    async def run_tool(name, args):
        seen.append((name, args))
        return ToolResult("Saved as f1.")

    spec = ToolSpec("remember_fact", "Save a fact.", {"type": "object", "properties": {"text": {"type": "string"}}})
    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        llm = LLM.create("ollama", {}, http=http)
        reply = await llm.generate("SYS", [{"role": "user", "content": "I like tea"}], [spec], run_tool)
    assert reply.text == "Noted!"
    assert seen == [("remember_fact", {"text": "likes tea"})]
    assert requests[0]["tools"][0]["function"]["name"] == "remember_fact"
    assert requests[1]["messages"][-1] == {"role": "tool", "tool_call_id": "c1", "content": "Saved as f1."}


async def test_claude_tool_loop():
    import anthropic
    import httpx2

    requests = []

    def handler(request):
        body = json.loads(request.read())
        requests.append(body)
        if len(requests) == 1:
            content = [{"type": "tool_use", "id": "tu1", "name": "remember_fact", "input": {"text": "likes tea"}}]
            stop = "tool_use"
        else:
            content, stop = [{"type": "text", "text": "Noted!"}], "end_turn"
        return httpx2.Response(200, json={
            "id": f"msg_{len(requests)}", "type": "message", "role": "assistant", "model": "claude-opus-5-5",
            "content": content, "stop_reason": stop, "stop_sequence": None,
            "usage": {"input_tokens": 1, "output_tokens": 1}})

    client = anthropic.AsyncAnthropic(
        api_key="x", http_client=anthropic.DefaultAsyncHttpxClient(transport=httpx2.MockTransport(handler)))
    llm = LLM.create("claude", {}, client=client)

    async def run_tool(name, args):
        return ToolResult("Memory full.", is_error=True)

    spec = ToolSpec("remember_fact", "Save a fact.", {"type": "object", "properties": {"text": {"type": "string"}}})
    reply = await llm.generate("SYS", [{"role": "user", "content": "I like tea"}], [spec], run_tool)
    assert reply.text == "Noted!"
    assert requests[0]["tools"][0]["input_schema"]["properties"]["text"]["type"] == "string"
    second = requests[1]["messages"]
    assert second[1]["role"] == "assistant" and second[1]["content"][0]["type"] == "tool_use"
    assert second[2] == {"role": "user", "content": [
        {"type": "tool_result", "tool_use_id": "tu1", "content": "Memory full.", "is_error": True}]}


# ---- scheduler ---------------------------------------------------------------------------


class RecordingDevice:
    def __init__(self, fail=False):
        self.got, self.fail = [], fail

    async def send_spoken(self, kind, text, audio):
        if self.fail:
            raise ConnectionError("gone")
        self.got.append((kind, text, audio))


async def test_scheduler_delivers_to_pi_and_notifier(store, clock):
    hub, notifier, device = DeviceHub(), FakeNotifier(), RecordingDevice()
    hub.add(device)
    await store.add_reminder("Call the bank", clock.now + timedelta(minutes=1))
    scheduler = ReminderScheduler(store, hub, FakeTTS(), notifier)
    await scheduler.tick()
    assert device.got == [] and notifier.sent == []
    clock.now += timedelta(minutes=1)
    await scheduler.tick()
    assert device.got == [("announcement", "Reminder: Call the bank", b"RIFFReminder: Call the bank")]
    assert notifier.sent == ["Reminder: Call the bank"]
    await scheduler.tick()  # not delivered twice
    assert len(notifier.sent) == 1


async def test_scheduler_says_missed_and_retries_when_nothing_reachable(store, clock):
    await store.add_reminder("Call the bank", clock.now + timedelta(minutes=1))
    clock.now += timedelta(hours=3)
    hub = DeviceHub()
    hub.add(RecordingDevice(fail=True))
    scheduler = ReminderScheduler(store, hub, FakeTTS(), FakeNotifier(fail=True))
    await scheduler.tick()
    assert len(store.reminders()) == 1  # still pending: will retry
    notifier = FakeNotifier()
    await ReminderScheduler(store, DeviceHub(), FakeTTS(), notifier).tick()
    assert notifier.sent == ["Missed reminder from 10:01 AM: Call the bank"]
    assert store.reminders() == []
