"""The exact prompts the app gives the chat model, read from Prompts.kt at run time (system texts) plus builders for the
user turns that mirror Prompts.kt. Training on these keeps the fine-tune matched to the app. If the app's prompt changes
(for example the news brief moves from bullets to a paragraph), the data generator and the format filters follow it."""
from __future__ import annotations

import random
import re
import sys
from datetime import datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common import kt_prompts  # noqa: E402

MAX_BRIEF_STORIES = 14   # Prompts.MAX_BRIEF_STORIES
MAX_INPUT_WORDS = 1500   # Prompts.MAX_INPUT_WORDS


def trim_words(text: str, mx: int = MAX_INPUT_WORDS) -> str:
    words = list(re.finditer(r"\S+", text))
    if len(words) <= mx:
        return text
    return text[: words[mx - 1].end()].rstrip() + " …"


def chat_system(now: datetime) -> str:
    return kt_prompts.chat_system(now)


def brief_system() -> str:
    return kt_prompts.system_template("brief")


def article_system() -> str:
    return kt_prompts.system_template("article")


def note_system() -> str:
    return kt_prompts.system_template("note")


def ask_note_system() -> str:
    return kt_prompts.system_template("askNote")


def brief_kind() -> str:
    """'bullets' or 'paragraph', from the app's current brief prompt."""
    s = brief_system().lower()
    return "bullets" if "bullet" in s else "paragraph"


def brief_user(stories: list[dict]) -> str:
    lines = []
    for s in stories[:MAX_BRIEF_STORIES]:
        snip = (s.get("snippet") or "").strip()
        lines.append(f"- {s['title']} ({s['source']})" + (f": {snip[:300]}" if snip else ""))
    return "\n".join(lines)


def article_user(title: str, text: str) -> str:
    return f"{title}\n\n{trim_words(text)}"


def note_user(note: str) -> str:
    return trim_words(note)


def ask_note_user(note: str, question: str) -> str:
    return f"Note:\n{trim_words(note)}\n\nQuestion: {question.strip()}"


def random_now(rng: random.Random) -> datetime:
    return datetime(2026, 11, 27) + timedelta(days=rng.randint(0, 400), hours=rng.randint(0, 23), minutes=rng.randint(0, 59))


def messages(system: str, user: str, answer: str) -> list[dict]:
    return [{"role": "system", "content": system}, {"role": "user", "content": user}, {"role": "assistant", "content": answer}]
