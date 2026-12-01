"""Loads the user's gold rows (training/gold/*.jsonl) and turns them into chat rows."""
from __future__ import annotations

import json
import random
from pathlib import Path

from . import prompts as P

GOLD_DIR = Path(__file__).resolve().parents[1] / "gold"


def read_jsonl(path: Path) -> list[dict]:
    rows = []
    if not path.exists():
        return rows
    for i, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        try:
            rows.append(json.loads(line))
        except json.JSONDecodeError as e:
            raise SystemExit(f"{path.name} line {i} is not valid JSON: {e}")
    return rows


def load(include_examples: bool = False, gold_dir: Path = GOLD_DIR) -> dict[str, list[dict]]:
    out = {}
    for name in ("voice", "news", "notes"):
        rows = read_jsonl(gold_dir / f"{name}.jsonl")
        out[name] = [r for r in rows if include_examples or not r.get("example")]
    return out


def to_chat(skill: str, g: dict, rng: random.Random) -> dict:
    """One gold row -> {"skill", "messages": [system, user, assistant]} using the app's own prompt text."""
    if skill == "voice":
        msgs = P.messages(P.chat_system(P.random_now(rng)), g["question"].strip(), g["answer"].strip())
    elif skill == "news":
        if g["kind"] == "brief":
            msgs = P.messages(P.brief_system(), P.brief_user(g["stories"]), g["output"].strip())
        else:
            msgs = P.messages(P.article_system(), P.article_user(g["title"], g["text"]), g["output"].strip())
    else:
        if g["kind"] == "summary":
            msgs = P.messages(P.note_system(), P.note_user(g["note"]), g["output"].strip())
        else:
            msgs = P.messages(P.ask_note_system(), P.ask_note_user(g["note"], g["question"]), g["output"].strip())
    return {"skill": skill, "messages": msgs}
