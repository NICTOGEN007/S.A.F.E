"""The tools the AI uses to read and change its memory."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import datetime
from typing import Any, Awaitable, Callable

from server.memory.store import REPEATS, MemoryActionError, MemoryStore
from server.providers.llm.base import ToolResult, ToolSpec

log = logging.getLogger(__name__)

MEMORY_INSTRUCTIONS = """\

Memory:
- Facts about the user are listed below. When the user tells you something \
lasting about themselves (their name, family and friends, preferences, routines, \
important dates), save it with remember_fact without being asked, and mention \
briefly that you'll remember it. Don't save one-off details, or secrets such as \
passwords, PINs or card numbers. If a saved fact changes, use update_fact rather \
than adding a duplicate. Use forget_fact when asked to forget something.
- Save a note when the user asks you to note or write something down. When the \
user asks about something they may have noted, use search_notes.
- Reminders: before calling create_reminder, read back what you'll remind them \
of and the exact day and time, and ask them to confirm. Only call \
create_reminder after they say yes. Use the current date and time at the start \
of each message to work out times like "tomorrow" or "in two hours"."""


@dataclass
class MemoryTool:
    spec: ToolSpec
    handler: Callable[[dict[str, Any]], Awaitable[str]]


def _obj(properties: dict[str, Any], required: list[str]) -> dict[str, Any]:
    return {"type": "object", "properties": properties, "required": required, "additionalProperties": False}


def _str(description: str) -> dict[str, str]:
    return {"type": "string", "description": description}


def _say(dt: datetime) -> str:
    return dt.strftime("%A %d %B at %I:%M %p")


def _reminder_line(r: dict) -> str:
    due = _say(datetime.fromisoformat(r["due"]))
    repeat = f", repeats {r['repeat']}" if r.get("repeat") else ""
    return f"[{r['id']}] {r['text']} — {due}{repeat} ({r['status']})"


def facts_block(store: MemoryStore) -> str:
    facts = store.facts()
    if not facts:
        return "\n\nWhat you know about the user: nothing saved yet."
    lines = "\n".join(f"- [{f['id']}] {f['text']}" for f in facts)
    return f"\n\nWhat you know about the user:\n{lines}"


def build_memory_tools(store: MemoryStore) -> list[MemoryTool]:
    def parse_due(value: str) -> datetime:
        try:
            due = datetime.fromisoformat(value)
        except ValueError as exc:
            raise MemoryActionError("due must be an ISO 8601 date and time, e.g. 2026-10-16T15:00") from exc
        return due if due.tzinfo else due.replace(tzinfo=store.tz)

    async def remember_fact(args):
        fact = await store.add_fact(args["text"])
        return f"Saved as {fact['id']}."

    async def update_fact(args):
        fact = await store.update_fact(args["id"], args["text"])
        return f"Updated {fact['id']}."

    async def forget_fact(args):
        fact = await store.forget_fact(args["id"])
        return f"Forgot: {fact['text']}"

    async def save_note(args):
        note = await store.add_note(args["text"])
        return f"Saved note {note['id']}."

    async def search_notes(args):
        found = store.search_notes(args.get("query", ""))
        if not found:
            return "No matching notes."
        return "\n".join(f"[{n['id']}] ({n['created'][:10]}) {n['text']}" for n in found)

    async def delete_note(args):
        note = await store.delete_note(args["id"])
        return f"Deleted note: {note['text'][:80]}"

    async def create_reminder(args):
        r = await store.add_reminder(args["text"], parse_due(args["due"]), args.get("repeat") or None)
        return f"Created {_reminder_line(r)}"

    async def list_reminders(args):
        items = store.reminders(include_finished=bool(args.get("include_finished")))
        return "\n".join(_reminder_line(r) for r in items) or "No reminders."

    async def cancel_reminder(args):
        r = await store.cancel_reminder(args["id"])
        return f"Cancelled {_reminder_line(r)}"

    async def snooze_reminder(args):
        r = await store.snooze_reminder(args["id"], int(args["minutes"]))
        return f"Snoozed: {_reminder_line(r)}"

    fact_id = _str("The fact's id, e.g. f3")
    note_id = _str("The note's id, e.g. n2")
    reminder_id = _str("The reminder's id, e.g. r7")
    return [
        MemoryTool(ToolSpec("remember_fact", "Save a lasting fact about the user.",
                            _obj({"text": _str("The fact, written about the user, e.g. 'User's sister is Aisha'")}, ["text"])), remember_fact),
        MemoryTool(ToolSpec("update_fact", "Replace a saved fact that has changed.",
                            _obj({"id": fact_id, "text": _str("The corrected fact")}, ["id", "text"])), update_fact),
        MemoryTool(ToolSpec("forget_fact", "Delete a saved fact.", _obj({"id": fact_id}, ["id"])), forget_fact),
        MemoryTool(ToolSpec("save_note", "Save a note the user dictated.",
                            _obj({"text": _str("The note's full text")}, ["text"])), save_note),
        MemoryTool(ToolSpec("search_notes", "Find the user's notes by keywords. An empty query returns the newest notes.",
                            _obj({"query": _str("Keywords to look for")}, ["query"])), search_notes),
        MemoryTool(ToolSpec("delete_note", "Delete a note.", _obj({"id": note_id}, ["id"])), delete_note),
        MemoryTool(ToolSpec("create_reminder",
                            "Schedule a spoken reminder. Only call after the user confirmed the text and time.",
                            _obj({
                                "text": _str("What to remind the user about"),
                                "due": _str("Local date and time in ISO 8601, e.g. 2026-10-16T15:00"),
                                "repeat": {"type": "string", "enum": sorted(REPEATS), "description": "Optional: repeat daily or weekly"},
                            }, ["text", "due"])), create_reminder),
        MemoryTool(ToolSpec("list_reminders", "List reminders, soonest first.",
                            _obj({"include_finished": {"type": "boolean", "description": "Also list delivered and cancelled ones"}}, [])), list_reminders),
        MemoryTool(ToolSpec("cancel_reminder", "Cancel a pending reminder.", _obj({"id": reminder_id}, ["id"])), cancel_reminder),
        MemoryTool(ToolSpec("snooze_reminder", "Push a reminder back by some minutes.",
                            _obj({"id": reminder_id, "minutes": {"type": "integer", "description": "Minutes from now"}}, ["id", "minutes"])), snooze_reminder),
    ]


class ToolRunner:
    """Looks up and runs memory tools for whichever AI provider is in use."""

    def __init__(self, tools: list[MemoryTool]) -> None:
        self._tools = {t.spec.name: t for t in tools}
        self.specs = [t.spec for t in tools]

    async def __call__(self, name: str, args: dict[str, Any]) -> ToolResult:
        tool = self._tools.get(name)
        if tool is None:
            return ToolResult(f"Unknown tool {name}.", is_error=True)
        try:
            text = await tool.handler(args)
        except (MemoryActionError, KeyError, TypeError, ValueError) as exc:
            detail = f"missing argument {exc}" if isinstance(exc, KeyError) else str(exc)
            log.info("Tool %s refused: %s", name, detail)
            return ToolResult(f"Error: {detail}", is_error=True)
        except Exception as exc:  # e.g. a memory file with a syntax error
            log.exception("Tool %s failed", name)
            return ToolResult(f"Error: {exc}", is_error=True)
        # Log the tool name only, not its arguments: they contain personal data.
        log.info("Memory tool %s ran", name)
        return ToolResult(text)
