"""Time words <-> "HH:MM". The ground truth is always computed in code from a real (hour, minute): the generator picks
a time first and then chooses a way to SAY it, so the label can never disagree with the sentence."""
from __future__ import annotations

import random
import re

NUM = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve"]
MIN_WORDS = {5: "five", 10: "ten", 20: "twenty", 25: "twenty five"}


def hhmm(h: int, m: int) -> str:
    assert 0 <= h < 24 and 0 <= m < 60
    return f"{h:02d}:{m:02d}"


def h12(h: int) -> int:
    return (h % 12) or 12


def period_of(h: int) -> str:
    """The word people use after a bare hour: morning / afternoon / evening / night."""
    if 5 <= h < 12:
        return "morning"
    if 12 <= h < 17:
        return "afternoon"
    if 17 <= h < 21:
        return "evening"
    return "night"


def _ampm(h: int, style: str) -> str:
    a = "am" if h < 12 else "pm"
    return {"plain": a, "caps": a.upper(), "dots": "a.m." if a == "am" else "p.m."}[style]


def all_forms(h: int, m: int) -> list[tuple[str, str]]:
    """Every (style, text) way of writing this time that we generate or accept. Text is lower case."""
    out: list[tuple[str, str]] = []
    H = h12(h)
    per = period_of(h)
    ap = "am" if h < 12 else "pm"
    # numeric with am/pm
    if m == 0:
        out += [("ampm", f"{H}{ap}"), ("ampm", f"{H} {ap}"), ("ampm", f"{H}:00 {ap}"), ("ampm", f"{H}:00{ap}"),
                ("ampm", f"{H}.00 {ap}"), ("ampm_dots", f"{H} {_ampm(h, 'dots')}"),
                ("words", f"{NUM[H]} {ap}"), ("words", f"{NUM[H]} o'clock {ap}")]
        out += [("period", f"{H} in the {per}"), ("period", f"{NUM[H]} in the {per}"),
                ("period", f"{H} o'clock in the {per}"), ("period", f"{H} at night" if per == "night" else f"{H} in the {per}")]
        if h >= 17:
            out.append(("tonight", f"{H} tonight"))
        if h == 12:
            out.append(("noon", "noon"))
            out.append(("noon", "12 noon"))
        if h == 0:
            out.append(("midnight", "midnight"))
            out.append(("midnight", "12 midnight"))
    else:
        mm = f"{m:02d}"
        out += [("ampm", f"{H}:{mm} {ap}"), ("ampm", f"{H}:{mm}{ap}"), ("ampm", f"{H}.{mm} {ap}"),
                ("ampm", f"{H}.{mm}{ap}"), ("ampm_dots", f"{H}:{mm} {_ampm(h, 'dots')}"),
                ("period", f"{H}:{mm} in the {per}")]
    # 24-hour
    mm = f"{m:02d}"
    out += [("h24", f"{h:02d}:{mm}"), ("h24", f"{h:02d}.{mm}"), ("h24", f"{h:02d}:{mm} hrs")]
    if h < 10:
        out.append(("h24", f"{h}:{mm}"))
    # spoken minutes
    if m == 30:
        out += [("half", f"half past {H} {ap}"), ("half", f"half past {NUM[H]} {ap}"),
                ("half", f"half past {H} in the {per}"), ("half", f"half past {NUM[H]} in the {per}")]
        if h >= 17:
            out.append(("half", f"half past {H} tonight"))
    if m == 15:
        out += [("quarter", f"quarter past {H} {ap}"), ("quarter", f"quarter past {NUM[H]} in the {per}"),
                ("quarter", f"quarter past {H} in the {per}")]
    # "to" forms name the NEXT hour, so am/pm and the day-part come from that hour: 11:45 is "quarter to 12 pm".
    nh = (h + 1) % 24
    N = h12(nh)
    ap_n = "am" if nh < 12 else "pm"
    per_n = period_of(nh)
    if m == 45:
        out += [("quarter", f"quarter to {N} {ap_n}"), ("quarter", f"quarter to {NUM[N]} in the {per_n}"),
                ("quarter", f"quarter to {N} in the {per_n}")]
    if m in MIN_WORDS:
        out += [("past", f"{MIN_WORDS[m]} past {H} {ap}"), ("past", f"{MIN_WORDS[m]} past {NUM[H]} in the {per}"),
                ("past", f"{MIN_WORDS[m]} past {H} in the {per}")]
    if m > 30 and (60 - m) in MIN_WORDS:
        out += [("to", f"{MIN_WORDS[60 - m]} to {N} {ap_n}"), ("to", f"{MIN_WORDS[60 - m]} to {N} in the {per_n}"),
                ("to", f"{MIN_WORDS[60 - m]} to {NUM[N]} in the {per_n}")]
    return out


# Styles used when generating, with weights. Others in all_forms() are only for validating paraphrases.
GEN_WEIGHTS = {"ampm": 40, "ampm_dots": 3, "words": 4, "h24": 12, "period": 10, "half": 6, "quarter": 4, "past": 3, "to": 2,
               "noon": 100, "midnight": 100, "tonight": 5}


def bare_forms(h: int, m: int) -> list[tuple[str, str]]:
    """Ways people say a time with no am/pm or day-part. The app guesses the half of the day (1 to 6 evening, 7 to 11
    morning), so these are only copied as said and never used to check what the time really is."""
    H = h12(h)
    nh = (h + 1) % 24
    N = h12(nh)
    out: list[tuple[str, str]] = []
    if m == 0:
        out += [("bare", f"{H}"), ("bare", f"{H} o'clock"), ("bare", f"{NUM[H]} o'clock")]
    if m == 30:
        out += [("bare", f"half past {H}"), ("bare", f"half past {NUM[H]}"), ("bare", f"{H}:30")]
    if m == 15:
        out += [("bare", f"quarter past {H}"), ("bare", f"quarter past {NUM[H]}")]
    if m == 45:
        out += [("bare", f"quarter to {N}"), ("bare", f"quarter to {NUM[N]}")]
    return out


def render(h: int, m: int, rng: random.Random, *, allow_tonight: bool = True, bare: bool = False) -> tuple[str, str]:
    """A spoken form of h:m. Returns (text, style). Unambiguous (am/pm, 24 h or a day-part word), except that `bare`
    lets the occasional no-am/pm form through (style "bare"); callers must not trust those for the real time."""
    forms = [(s, t) for s, t in all_forms(h, m) if s in GEN_WEIGHTS and (allow_tonight or s != "tonight")]
    if bare and rng.random() < 0.12:
        b = bare_forms(h, m)
        if b:
            style, text = rng.choice(b)
            return text, style
    weights = [GEN_WEIGHTS[s] for s, _ in forms]
    s, t = rng.choices(forms, weights=weights, k=1)[0]
    # casing / spacing variants
    if s in ("ampm",) and rng.random() < 0.12:
        t = t.upper()
    return t, s


def time_mentioned(text: str, h: int, m: int) -> bool:
    """Is this time written in the text in any common form? (Used by the paraphrase validator.)"""
    low = " " + re.sub(r"\s+", " ", text.lower().replace("a.m.", "am").replace("p.m.", "pm")) + " "
    cands = {t.replace("a.m.", "am").replace("p.m.", "pm") for _, t in all_forms(h, m)}
    H = h12(h)
    per = period_of(h)
    ap = "am" if h < 12 else "pm"
    if m == 0:  # loose forms
        cands |= {f"{H} {per}", f"{H}pm" if ap == "pm" else f"{H}am"}
        if per == "morning":
            cands.add(f"{H} this morning")
    for c in cands:
        pat = r"(?<![\w:.])" + re.escape(c) + r"(?![\w:])(?!\s?[ap]\.?m\b)"
        pat2 = r"(?<![\w:.])" + re.escape(c) + r"(?=[.,?!]\s)(?!\s?[ap]\.?m\b)"
        if re.search(pat, low) or re.search(pat2, low):
            return True
    return False
