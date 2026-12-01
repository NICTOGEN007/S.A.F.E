"""Automatic quality filters for generated Qwen rows. Pure functions, unit-tested."""
from __future__ import annotations

import re

STOP = set("""a an and are as at be been but by can could did do does for from had has have he her his i if in into is it its
me my no not of on or our she so than that the their them then there these they this to was we were what when where which who
will with would you your about after all also any because before between both each how just more most much now only other
over said say says some such their too up very what's""".split())

_THINK = re.compile(r"</?think>", re.I)
_URL = re.compile(r"https?://|www\.", re.I)
_BULLET = re.compile(r"^\s*[-*•]\s+\S")
NOT_SAID = re.compile(r"(doesn'?t|does not|didn'?t|did not|isn'?t|is not|nothing)\s+(say|mention|state|specify|tell|include|in the note)"
                      r"|the note (says nothing|doesn'?t)|not (said|mentioned|stated|specified) in the note", re.I)


def content_words(text: str) -> list[str]:
    toks = re.findall(r"[a-z0-9][a-z0-9'.:/-]*", text.lower())
    out = []
    for t in toks:
        t = t.strip(".'-:/")
        if t and t not in STOP and len(t) > 1:
            out.append(t)
    return out


def _stem(w: str) -> str:
    for suf in ("ing", "ed", "es", "s", "ly"):
        if w.endswith(suf) and len(w) - len(suf) >= 4:
            return w[: -len(suf)]
    return w


def grounded_fraction(answer: str, source: str) -> float:
    """Share of the answer's content words (stem-tolerant) that occur in the source text."""
    src_tokens = {_stem(t) for t in content_words(source)} | set(re.findall(r"\d+", source))
    words = content_words(answer)
    if not words:
        return 1.0
    hit = sum(1 for w in words if _stem(w) in src_tokens or w in src_tokens or any(s.startswith(_stem(w)) for s in src_tokens if len(_stem(w)) >= 5))
    return hit / len(words)


def basic_ok(text: str, min_words: int = 2, max_words: int = 200) -> tuple[bool, str]:
    if _THINK.search(text):
        return False, "think tag"
    if _URL.search(text):
        return False, "url"
    n = len(text.split())
    if n < min_words:
        return False, "too short"
    if n > max_words:
        return False, "too long"
    if re.search(r"as an ai|language model|i'?m (just )?an ai|openai|qwen|alibaba", text, re.I):
        return False, "ai boilerplate"
    if re.search(r"[一-鿿]", text):
        return False, "non-english characters"
    if text.count("**") or re.search(r"^#{1,6} ", text, re.M):
        return False, "markdown"
    return True, ""


def voice_ok(q: str, a: str) -> tuple[bool, str]:
    ok, why = basic_ok(a, 1, 70)
    if not ok:
        return ok, why
    if len(q.split()) < 2 or len(q) > 300:
        return False, "bad question"
    if len(re.findall(r"[.!?](\s|$)", a)) > 5:
        return False, "too many sentences"
    if "\n" in a.strip():
        return False, "multi-line"
    if re.search(r"\b(certainly|sure thing|great question|of course)\b", a, re.I):
        return False, "filler opener"
    return True, ""


def bullets_ok(text: str, source: str, lo: int = 3, hi: int = 5, max_words: int = 28, min_ground: float = 0.55) -> tuple[bool, str]:
    ok, why = basic_ok(text, 8, 180)
    if not ok:
        return ok, why
    lines = [l for l in text.strip().splitlines() if l.strip()]
    if not lo <= len(lines) <= hi:
        return False, f"{len(lines)} bullets"
    for l in lines:
        if not l.startswith("- "):
            return False, "line does not start with '- '"
        if len(l[2:].split()) > max_words or len(l[2:].split()) < 3:
            return False, "bullet length"
    if len({l.lower() for l in lines}) != len(lines):
        return False, "duplicate bullet"
    g = grounded_fraction(text, source)
    if g < min_ground:
        return False, f"not grounded ({g:.2f})"
    return True, ""


def paragraph_ok(text: str, source: str, lo: int = 35, hi: int = 110, min_ground: float = 0.5) -> tuple[bool, str]:
    ok, why = basic_ok(text, lo, hi)
    if not ok:
        return ok, why
    if "\n" in text.strip() or _BULLET.match(text):
        return False, "not a single paragraph"
    if not text.strip().endswith((".", "!", "?")):
        return False, "does not end cleanly"
    g = grounded_fraction(text, source)
    if g < min_ground:
        return False, f"not grounded ({g:.2f})"
    return True, ""


def news_ok(kind: str, output: str, source: str, brief_kind: str) -> tuple[bool, str]:
    if kind == "brief":
        if brief_kind == "paragraph":
            return paragraph_ok(output, source)
        return bullets_ok(output, source, 4, 6)
    return bullets_ok(output, source, 3, 5)


def is_not_said(answer: str) -> bool:
    return bool(NOT_SAID.search(answer)) and len(answer.split()) <= 18


def note_answer_ok(note: str, question: str, answer: str, answerable: bool) -> tuple[bool, str]:
    ok, why = basic_ok(answer, 2, 80)
    if not ok:
        return ok, why
    if is_not_said(answer):
        return (not answerable, "said 'not in note' for an answerable question") if answerable else (True, "")
    if not answerable:
        return False, "answered an unanswerable question"
    g = grounded_fraction(answer, note + " " + question)
    if g < 0.6:
        return False, f"not grounded in the note ({g:.2f})"
    return True, ""


def dedupe(rows: list[dict], key=lambda r: re.sub(r"\W+", " ", r["messages"][1]["content"].lower()).strip()) -> list[dict]:
    seen, out = set(), []
    for r in rows:
        k = key(r)
        if k in seen:
            continue
        seen.add(k)
        out.append(r)
    return out
