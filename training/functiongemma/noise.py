"""Typos, casing and punctuation noise for user sentences. Protected substrings (task, time, date words, note text)
are never touched, so the label stays exactly right."""
from __future__ import annotations

import random
import re

_ABBR = {"please": ["pls", "plz"], "reminder": ["reminder", "remindr"], "remind": ["remind", "remnd"], "tomorrow": ["tmrw"],
         "the": ["the", "da"], "you": ["you", "u"], "can": ["can", "cn"]}


def _typo(word: str, rng: random.Random) -> str:
    if len(word) < 4 or not word.isalpha():
        return word
    i = rng.randrange(1, len(word) - 1)
    k = rng.random()
    if k < 0.4:  # swap neighbours
        return word[:i] + word[i + 1] + word[i] + word[i + 2:] if i + 2 <= len(word) else word
    if k < 0.7:  # drop a letter
        return word[:i] + word[i + 1:]
    if k < 0.9:  # double a letter
        return word[:i] + word[i] + word[i:]
    return word[:i] + rng.choice("qwertyuiopasdfghjklzxcvbnm") + word[i + 1:]


def _split_protected(text: str, protected: list[str]):
    """Yields (chunk, is_protected). Finds protected strings case-insensitively, longest first."""
    prot = sorted({p for p in protected if p}, key=len, reverse=True)
    if not prot:
        yield text, False
        return
    pat = re.compile("|".join(re.escape(p) for p in prot), re.I)
    pos = 0
    for m in pat.finditer(text):
        if m.start() > pos:
            yield text[pos:m.start()], False
        yield m.group(0), True
        pos = m.end()
    if pos < len(text):
        yield text[pos:], False


def add_noise(text: str, rng: random.Random, protected: list[str] | None = None, level: float = 1.0) -> str:
    """Randomly: lower-case, drop punctuation, typo carrier words, chat abbreviations, extra spaces."""
    protected = protected or []
    out = []
    typo_p = 0.07 * level
    abbr_p = 0.15 * level
    for chunk, is_p in _split_protected(text, protected):
        if is_p:
            out.append(chunk)
            continue
        words = re.split(r"(\s+)", chunk)
        for i, w in enumerate(words):
            core = w.strip(",.?!:;")
            if not core or w.isspace():
                continue
            low = core.lower()
            if low in _ABBR and rng.random() < abbr_p:
                new = rng.choice(_ABBR[low])
            elif rng.random() < typo_p:
                new = _typo(core, rng)
            else:
                continue
            words[i] = w.replace(core, new, 1)
        out.append("".join(words))
    s = "".join(out)
    r = rng.random()
    if r < 0.30:
        s = _lower_unprotected(s, protected)
    elif r < 0.36:
        s = s.upper() if not protected else s
    s = s.strip()
    r = rng.random()
    if r < 0.45:
        s = s.rstrip(".?!,")
    elif r < 0.55 and not s.endswith(("?", ".", "!")):
        s += rng.choice([".", "!"])
    if rng.random() < 0.04:
        s = s.replace(" ", "  ", 1)
    return re.sub(r"[ ]+$", "", s)


def _lower_unprotected(s: str, protected: list[str]) -> str:
    return "".join(c if p else c.lower() for c, p in _split_protected(s, protected))


# Phrases that give the Indian-English / texting flavour. Added around a carrier sentence.
IN_PREFIX = ["kindly ", "please ", "pls ", "hey ", "hi ", "ok ", "okay ", "can you ", "could you ", "will you ", "do one thing, ",
             "bro ", "sir ", "hello ", "hey s.a.f.e ", "can you please ", "just "]
IN_SUFFIX = [" please", " pls", " only", " na", " ok", " thanks", " sir", " yaar", " thank you", " quickly", " now", " once"]


def wrap_flavour(s: str, rng: random.Random, p: float = 0.3) -> str:
    if rng.random() < p:
        if rng.random() < 0.6:
            s = rng.choice(IN_PREFIX) + s
        else:
            s = s + rng.choice(IN_SUFFIX)
    return s
