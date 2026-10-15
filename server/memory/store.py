"""Everything the assistant remembers, as four JSON files in one folder:

  facts.json         things about you (the AI saves these itself)
  notes.json         things you ask it to note down
  reminders.json     reminders, pending and past
  conversation.json  today's chat; starts fresh at ``day_starts_at`` each day
"""

from __future__ import annotations

import asyncio
import copy
import re
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any, Callable
from zoneinfo import ZoneInfo

from server.memory.jsonfile import JsonFile

REPEATS = {"daily": timedelta(days=1), "weekly": timedelta(weeks=1)}


class MemoryActionError(ValueError):
    """A memory request that can't be done (bad id, limit reached...). The
    message is shown to the AI so it can explain to the user."""


def _iso(dt: datetime) -> str:
    return dt.isoformat(timespec="seconds")


def _next_id(items: list[dict], prefix: str) -> str:
    numbers = [
        int(m.group(1))
        for item in items
        if (m := re.fullmatch(rf"{prefix}(\d+)", str(item.get("id", ""))))
    ]
    return f"{prefix}{max(numbers, default=0) + 1}"


# Words too common to tell notes apart.
STOP_WORDS = frozenset(
    "a an and are at be by did do does for from had has have how i in is it its me my "
    "of on or the this that to was we what when where which who why with you your".split()
)


def _words(text: str) -> set[str]:
    return set(re.findall(r"[a-z0-9']+", text.lower())) - STOP_WORDS


class MemoryStore:
    def __init__(
        self,
        directory: str | Path,
        timezone: str = "UTC",
        day_starts_at: str = "04:00",
        history_turns: int = 20,
        max_facts: int = 200,
        max_fact_chars: int = 300,
        max_notes: int = 1000,
        max_note_chars: int = 2000,
        max_pending_reminders: int = 200,
        clock: Callable[[], datetime] | None = None,
    ) -> None:
        directory = Path(directory)
        directory.mkdir(parents=True, exist_ok=True)
        directory.chmod(0o700)
        self.tz = ZoneInfo(timezone)
        hours, minutes = (int(x) for x in day_starts_at.split(":"))
        self._day_offset = timedelta(hours=hours, minutes=minutes)
        self._history_turns = history_turns
        self._max_facts, self._max_fact_chars = max_facts, max_fact_chars
        self._max_notes, self._max_note_chars = max_notes, max_note_chars
        self._max_pending = max_pending_reminders
        self._clock = clock or (lambda: datetime.now(self.tz))
        self._lock = asyncio.Lock()
        self._facts = JsonFile(directory / "facts.json", {"version": 1, "facts": []})
        self._notes = JsonFile(directory / "notes.json", {"version": 1, "notes": []})
        self._reminders = JsonFile(directory / "reminders.json", {"version": 1, "reminders": []})
        self._conversation = JsonFile(directory / "conversation.json", {"version": 1, "day": None, "turns": []})
        for f in (self._facts, self._notes, self._reminders, self._conversation):
            f.read()  # fail at startup on a corrupt file

    def now(self) -> datetime:
        return self._clock().astimezone(self.tz)

    def memory_day(self, now: datetime | None = None) -> date:
        """The "day" a moment belongs to: with day_starts_at = 04:00, 1 AM
        still counts as the previous day."""
        return ((now or self.now()) - self._day_offset).date()

    async def _update(self, file: JsonFile, change: Callable[[dict[str, Any]], Any]) -> Any:
        async with self._lock:
            data = copy.deepcopy(file.read())
            result = change(data)
            file.write(data)
            return result

    # ---- conversation ---------------------------------------------------

    def conversation_messages(self) -> list[dict]:
        data = self._conversation.read()
        if data.get("day") != self.memory_day().isoformat():
            return []
        return [{"role": t["role"], "content": t["content"]} for t in data.get("turns", [])]

    async def add_turn(self, user_text: str, assistant_text: str) -> None:
        today = self.memory_day().isoformat()

        def change(data):
            if data.get("day") != today:
                data["day"], data["turns"] = today, []
            data["turns"] += [
                {"role": "user", "content": user_text},
                {"role": "assistant", "content": assistant_text},
            ]
            del data["turns"][: max(0, len(data["turns"]) - self._history_turns * 2)]

        await self._update(self._conversation, change)

    # ---- facts ----------------------------------------------------------

    def facts(self) -> list[dict]:
        return list(self._facts.read()["facts"])

    def _check_fact(self, text: str) -> str:
        text = " ".join(text.split())
        if not text:
            raise MemoryActionError("The fact is empty.")
        if len(text) > self._max_fact_chars:
            raise MemoryActionError(f"Facts are limited to {self._max_fact_chars} characters; shorten it.")
        return text

    async def add_fact(self, text: str) -> dict:
        text = self._check_fact(text)

        def change(data):
            facts = data["facts"]
            for fact in facts:
                if fact["text"].lower() == text.lower():
                    return fact
            if len(facts) >= self._max_facts:
                raise MemoryActionError(
                    f"Memory is full ({self._max_facts} facts). Ask the user which fact to forget first."
                )
            now = _iso(self.now())
            fact = {"id": _next_id(facts, "f"), "text": text, "created": now, "updated": now}
            facts.append(fact)
            return fact

        return await self._update(self._facts, change)

    async def update_fact(self, fact_id: str, text: str) -> dict:
        text = self._check_fact(text)

        def change(data):
            for fact in data["facts"]:
                if fact["id"] == fact_id:
                    fact["text"], fact["updated"] = text, _iso(self.now())
                    return fact
            raise MemoryActionError(f"No fact with id {fact_id}.")

        return await self._update(self._facts, change)

    async def forget_fact(self, fact_id: str) -> dict:
        def change(data):
            for i, fact in enumerate(data["facts"]):
                if fact["id"] == fact_id:
                    return data["facts"].pop(i)
            raise MemoryActionError(f"No fact with id {fact_id}.")

        return await self._update(self._facts, change)

    # ---- notes ----------------------------------------------------------

    def notes(self) -> list[dict]:
        return list(self._notes.read()["notes"])

    async def add_note(self, text: str) -> dict:
        text = text.strip()
        if not text:
            raise MemoryActionError("The note is empty.")
        if len(text) > self._max_note_chars:
            raise MemoryActionError(f"Notes are limited to {self._max_note_chars} characters.")

        def change(data):
            if len(data["notes"]) >= self._max_notes:
                raise MemoryActionError(f"Notes are full ({self._max_notes}). Delete some first.")
            note = {"id": _next_id(data["notes"], "n"), "text": text, "created": _iso(self.now())}
            data["notes"].append(note)
            return note

        return await self._update(self._notes, change)

    def search_notes(self, query: str, limit: int = 5) -> list[dict]:
        """Notes sharing the most words with ``query``; newest first on ties.
        An empty query returns the newest notes."""
        notes = self.notes()
        wanted = _words(query)
        if not wanted:
            return notes[-limit:][::-1]
        scored = [(len(wanted & _words(n["text"])), i, n) for i, n in enumerate(notes)]
        scored = [s for s in scored if s[0] > 0]
        scored.sort(key=lambda s: (s[0], s[1]), reverse=True)
        return [n for _, _, n in scored[:limit]]

    async def delete_note(self, note_id: str) -> dict:
        def change(data):
            for i, note in enumerate(data["notes"]):
                if note["id"] == note_id:
                    return data["notes"].pop(i)
            raise MemoryActionError(f"No note with id {note_id}.")

        return await self._update(self._notes, change)

    # ---- reminders --------------------------------------------------------

    def reminders(self, include_finished: bool = False) -> list[dict]:
        items = self._reminders.read()["reminders"]
        if not include_finished:
            items = [r for r in items if r["status"] == "pending"]
        return sorted(items, key=lambda r: r["due"])

    async def add_reminder(self, text: str, due: datetime, repeat: str | None = None) -> dict:
        text = " ".join(text.split())
        if not text:
            raise MemoryActionError("The reminder has no text.")
        if repeat not in (None, *REPEATS):
            raise MemoryActionError(f"repeat must be one of: {', '.join(REPEATS)}.")
        due = due.astimezone(self.tz)
        if due < self.now() - timedelta(minutes=1):
            raise MemoryActionError("That time has already passed; ask the user for a future time.")

        def change(data):
            items = data["reminders"]
            if sum(r["status"] == "pending" for r in items) >= self._max_pending:
                raise MemoryActionError(f"Too many pending reminders ({self._max_pending}).")
            reminder = {
                "id": _next_id(items, "r"),
                "text": text,
                "due": _iso(due),
                "repeat": repeat,
                "status": "pending",
                "created": _iso(self.now()),
                "delivered": None,
            }
            items.append(reminder)
            return reminder

        return await self._update(self._reminders, change)

    def _find(self, data: dict, reminder_id: str) -> dict:
        for r in data["reminders"]:
            if r["id"] == reminder_id:
                return r
        raise MemoryActionError(f"No reminder with id {reminder_id}.")

    async def cancel_reminder(self, reminder_id: str) -> dict:
        def change(data):
            r = self._find(data, reminder_id)
            if r["status"] != "pending":
                raise MemoryActionError(f"Reminder {reminder_id} is already {r['status']}.")
            r["status"] = "cancelled"
            return r

        return await self._update(self._reminders, change)

    async def snooze_reminder(self, reminder_id: str, minutes: int) -> dict:
        if not 1 <= minutes <= 7 * 24 * 60:
            raise MemoryActionError("Snooze between 1 minute and 7 days.")

        def change(data):
            r = self._find(data, reminder_id)
            if r["status"] == "cancelled":
                raise MemoryActionError(f"Reminder {reminder_id} was cancelled.")
            due = _iso(self.now() + timedelta(minutes=minutes))
            if r.get("repeat"):
                # Snooze one occurrence: add a one-off copy and leave the
                # repeating schedule untouched.
                copy_ = {**r, "id": _next_id(data["reminders"], "r"), "repeat": None,
                         "due": due, "status": "pending", "delivered": None}
                data["reminders"].append(copy_)
                return copy_
            r["status"], r["due"] = "pending", due
            return r

        return await self._update(self._reminders, change)

    def due_reminders(self, now: datetime | None = None) -> list[dict]:
        now = now or self.now()
        return [r for r in self.reminders() if datetime.fromisoformat(r["due"]) <= now]

    async def mark_delivered(self, reminder_id: str, now: datetime | None = None) -> dict:
        now = now or self.now()

        def change(data):
            r = self._find(data, reminder_id)
            r["delivered"] = _iso(now)
            step = REPEATS.get(r.get("repeat") or "")
            if step:
                due = datetime.fromisoformat(r["due"])
                while due <= now:
                    due += step
                r["due"] = _iso(due)
            else:
                r["status"] = "delivered"
            return r

        return await self._update(self._reminders, change)
