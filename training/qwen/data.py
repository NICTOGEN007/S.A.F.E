"""Builds the Qwen training / eval sets: generated rows + gold rows (repeated GOLD_REPEAT times), with a held-out slice."""
from __future__ import annotations

import json
import os
import random
from pathlib import Path

from . import gold as G

ROOT = Path(__file__).resolve().parents[1]
GEN = ROOT / "data" / "qwen" / "generated"
GOLD_REPEAT = 5
# Skills trained. Notes are left out for now (the user may add the note helper later):
# QWEN_SKILLS=voice,news,notes brings them back (then run qwen.gen_data --skills notes first).
SKILLS = tuple(os.environ.get("QWEN_SKILLS", "voice,news").split(","))


def load_generated() -> list[dict]:
    rows = []
    for s in SKILLS:
        p = GEN / f"{s}.jsonl"
        if p.exists():
            rows += [json.loads(l) for l in p.read_text(encoding="utf-8").splitlines() if l.strip()]
    return rows


def build(rng: random.Random, include_examples: bool = False, gold_hold: float = 0.15, gen_hold: float = 0.05):
    gold = G.load(include_examples)
    train, evalr = [], []
    for skill, grs in gold.items():
        if skill not in SKILLS:
            continue
        grs = list(grs)
        rng.shuffle(grs)
        k = round(len(grs) * gold_hold) if len(grs) >= 6 else 0
        for g in grs[:k]:
            evalr.append({**G.to_chat(skill, g, rng), "src": "gold"})
        for g in grs[k:]:
            for _ in range(GOLD_REPEAT):
                train.append({**G.to_chat(skill, g, rng), "src": "gold"})
    gen = load_generated()
    rng.shuffle(gen)
    k = max(1, int(len(gen) * gen_hold)) if len(gen) >= 20 else 0
    evalr += gen[:k]
    train += gen[k:]
    rng.shuffle(train)
    return train, evalr
