"""Shared pieces for the per-tool template modules.

A template module `functiongemma/templates/<tool_name>.py` must define

    def generate(ctx) -> Example          # one training sentence with its exact label

and may define

    WEIGHT = 1.0                           # relative share of the dataset
    def validate_paraphrase(text, args) -> bool   # used to accept/reject Ollama paraphrases (omit = no paraphrasing)
    AS_SAID = ("time", "date")             # argument names the model copies from the sentence; gen_data drops a row
                                           # (or paraphrase) in which one of them no longer appears verbatim

Adding a new action = adding one such file (and the tool to tools.json). Most files only need a bank of phrases written
with `{a|b|c}` alternation, which `expand()` multiplies out.
"""
from __future__ import annotations

import itertools
import random
import re
import zlib
from dataclasses import dataclass, field
from datetime import datetime

from ..noise import add_noise, wrap_flavour


@dataclass
class Ctx:
    rng: random.Random
    split: str            # "train" or "eval"
    now: datetime         # the "current date and time" the app would put in the developer text


@dataclass
class Example:
    tool: str
    args: dict
    user: str
    protected: list[str] = field(default_factory=list)
    truth: dict = field(default_factory=dict)   # what the words really mean, when known (tests only): {"time": "HH:MM", "date": "YYYY-MM-DD"}


def in_eval(s: str) -> bool:
    """Deterministic ~12% of any bank (by hash) is reserved for the eval split, so eval has unseen tasks/phrases."""
    return zlib.crc32(s.lower().encode()) % 100 < 12


def pick(ctx: Ctx, items: list[str]) -> str:
    pool = [x for x in items if in_eval(x) == (ctx.split == "eval")]
    return ctx.rng.choice(pool or items)


_ALT = re.compile(r"\{([^{}]*\|[^{}]*)\}")


def expand(template: str, limit: int = 4000) -> list[str]:
    """'{turn|switch} on the {torch|light}' -> all 4 combinations. An empty alternative is allowed: '{please |}'."""
    parts = _ALT.split(template)
    # split() with one capture group: even indexes literal text, odd indexes the alternatives
    lists = [[p] if i % 2 == 0 else p.split("|") for i, p in enumerate(parts)]
    out = ["".join(c) for c in itertools.islice(itertools.product(*lists), limit)]
    return [re.sub(r"\s+", " ", o).strip() for o in out]


def expand_all(templates: list[str]) -> list[str]:
    seen, out = set(), []
    for t in templates:
        for e in expand(t):
            if e and e not in seen:
                seen.add(e)
                out.append(e)
    return out


def simple_example(tool: str, phrases: list[str], ctx: Ctx, args: dict | None = None, noise: float = 1.0) -> Example:
    """A tool with (almost) no arguments: pick a phrase, add flavour and noise."""
    phrase = pick(ctx, phrases)
    text = wrap_flavour(phrase, ctx.rng, 0.3)
    text = add_noise(text, ctx.rng, [], level=noise)
    return Example(tool, args or {}, text)


def squash(text: str) -> str:
    """Lower case with single spaces: how 'appears verbatim' is judged (case and spacing do not count)."""
    return re.sub(r"\s+", " ", text.lower()).strip()


def appears_verbatim(text: str, values: list[str]) -> bool:
    """Does every value occur word-for-word in `text` (case and spacing aside)? Used for labels the model copies."""
    low = squash(text)
    return all(squash(v) in low for v in values if v)


def keywords_ok(text: str, pattern: str, forbidden: str | None = None) -> bool:
    low = text.lower()
    return bool(re.search(pattern, low)) and not (forbidden and re.search(forbidden, low))
