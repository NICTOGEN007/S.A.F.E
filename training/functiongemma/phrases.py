"""Python port of the app's time / date phrase reader (ReminderParser.parseTimePhrase / resolveDate in
android/app/src/main/java/com/studyplanner/app/ai/local/ReminderParser.kt).

The action model copies the time and the day exactly as the user said them ("half past 10", "8.55pm", "20/4",
"next monday") and the app turns those words into a real time and date. Training and eval need the same reading, to
check that every phrase the generator writes is one the app understands and to compare a model's phrase with the label
by meaning ("6pm" == "18:00"). The two implementations are tied together by one fixture,
`android/app/src/test/resources/ai/phrases.json`, read by a Kotlin unit test and by `tests/test_phrases.py`. Change
the Kotlin reader and this file together, and update the fixture.
"""
from __future__ import annotations

import re
from datetime import date, datetime, timedelta

_I = re.I

DAY_NAMES = {
    "monday": 0, "mon": 0, "tuesday": 1, "tue": 1, "tues": 1, "wednesday": 2, "wed": 2,
    "thursday": 3, "thu": 3, "thur": 3, "thurs": 3, "friday": 4, "fri": 4, "saturday": 5, "sat": 5, "sunday": 6, "sun": 6,
}
_MONTH_FULL = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"]
MONTHS = {m: i + 1 for i, m in enumerate(_MONTH_FULL)} | {m[:3]: i + 1 for i, m in enumerate(_MONTH_FULL)} | {"sept": 9}
NUMBER_WORDS = {"one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
                "eleven": 11, "twelve": 12}
DEFAULT_MINUTE = 9 * 60

_DAY = "|".join(sorted(DAY_NAMES, key=len, reverse=True))
_MONTH = "|".join(sorted(MONTHS, key=len, reverse=True))
_HOUR_WORD = "|".join(NUMBER_WORDS)

# ---- clock times
CLOCK = re.compile(r"\b(?:at\s+|@\s*)?(\d{1,2})(?:[:.](\d{2}))?(?:\s*o'?clock)?\s*([ap])\.?\s?m\b\.?", _I)
CLOCK_24 = re.compile(r"\b(?:at\s+|@\s*)?([01]?\d|2[0-3]):([0-5]\d)\b", _I)
CLOCK_24_DOT = re.compile(r"(?:\bat\s+|@\s*)([01]?\d|2[0-3])\.([0-5]\d)\b(?!\.?\d)", _I)
CLOCK_BARE = re.compile(r"\bat\s+(\d{1,2})(?!\s*[:\d])\b", _I)
NUMBER_WORD = re.compile(r"\btwenty[\s-]five\b|\b(%s)\b" % _HOUR_WORD, _I)
SPOKEN = re.compile(r"\b(?:at\s+)?(half|quarter|five|ten|twenty[\s-]five|twenty|\d{1,2}(?:\s+minutes?)?)\s+(past|to)\s+(\d{1,2}|%s)\b" % _HOUR_WORD, _I)
AMPM_AFTER = re.compile(r"^\s*(?:o'?clock\s*)?([ap])\.?\s?m\b\.?", _I)
PERIOD_AFTER = re.compile(r"^\s*(?:o'?clock\s*)?(?:(?:in the|this|at)\s+(morning|afternoon|evening|night)|(tonight))\b", _I)
EVENING_WORDS = re.compile(r"\b(?:tonight|evening|afternoon|night)\b", _I)
MORNING_WORDS = re.compile(r"\bmorning\b", _I)
NOON = re.compile(r"\b(?:at\s+)?(?:12\s+)?(noon|midday|midnight)\b", _I)
PART_OF_DAY = re.compile(r"\b(?:in the|this)\s+(morning|afternoon|evening)\b|\b(tonight)\b", _I)

# ---- days
DAY_AFTER = re.compile(r"\bthe day after tomorrow\b|\bday after tomorrow\b", _I)
TOMORROW = re.compile(r"\b(?:tomorrow|tmrw|tomorow|tommorow|2morrow)\b", _I)
TODAY = re.compile(r"\b(?:today|tonight|this evening|this afternoon|this morning)\b", _I)
ISO_DATE = re.compile(r"\b(?:on\s+)?(\d{4})-(\d{2})-(\d{2})\b")
DAY_MONTH = re.compile(r"\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?(%s)\b\.?(?:\s*,?\s*(\d{4}))?" % _MONTH, _I)
MONTH_DAY = re.compile(r"\b(?:on\s+)?(%s)\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:\s*,?\s*(\d{4}))?" % _MONTH, _I)
NEXT_DOW = re.compile(r"\b(?:(next|this|on|coming)\s+)?(%s)\b" % _DAY, _I)
NUMERIC_DATE = re.compile(r"\b(\d{1,2})[/-](\d{1,2})(?:[/-](\d{4}|\d{2}))?\b")
DAY_OF_MONTH = re.compile(r"\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)\b", _I)


def _clean(text: str) -> str:
    return re.sub(r"\s+", " ", text.strip().lower())


# ---------------------------------------------------------------- clock times
def _period_after(rest: str, start: int):
    m = PERIOD_AFTER.search(rest[start:])
    if not m:
        return None, start
    return (m.group(1) or m.group(2)).lower(), start + len(m.group(0))


def _with_period(h: int, period: str) -> int:
    if h > 12 or h == 0:
        return h
    if period == "morning":
        return 0 if h == 12 else h
    if period == "night":
        return 0 if h == 12 else h if h <= 5 else h + 12
    return 12 if h == 12 else h + 12  # afternoon, evening, tonight


def _resolve_hour(h: int, ampm: str | None, period: str | None, rest: str) -> int:
    if ampm is not None:
        return h % 12 + (12 if ampm == "p" else 0)
    if h > 12 or h == 0:
        return h
    per = period
    if per is None:
        if EVENING_WORDS.search(rest):
            per = "evening"
        elif MORNING_WORDS.search(rest):
            per = "morning"
    if per is not None:
        return _with_period(h, per)
    return 12 if h == 12 else h + 12 if h <= 6 else h


def _spoken_clock(rest: str, phrase: bool):
    m = SPOKEN.search(rest)
    if not m:
        return None
    token = m.group(1).lower()
    past = m.group(2).lower() == "past"
    digits = int(re.match(r"\d*", token).group(0) or 0) if token[:1].isdigit() else None
    if token == "half":
        minutes = 30
    elif token == "quarter":
        minutes = 15
    elif token == "five":
        minutes = 5
    elif token == "ten":
        minutes = 10
    elif token.startswith("twenty"):
        minutes = 25 if len(token) > 6 else 20
    else:
        minutes = digits
    hw = m.group(3).lower()
    h = int(hw) if hw.isdigit() else NUMBER_WORDS[hw]
    end = m.end()
    ampm = period = None
    after = rest[end:]
    am = AMPM_AFTER.search(after)
    if am:
        ampm = am.group(1).lower()
        end += len(am.group(0))
    else:
        p = PERIOD_AFTER.search(after)
        if p:
            period = (p.group(1) or p.group(2)).lower()
            end += len(p.group(0))
    if digits is not None and not phrase and ampm is None and period is None:
        return None
    if (digits is not None and not 1 <= digits <= 59) or (token == "half" and not past) or h > 23 or (ampm is not None and not 1 <= h <= 12):
        return (None, end)
    base = _resolve_hour(h, ampm, period, rest) * 60
    return ((base + (minutes if past else -minutes)) % (24 * 60), end)


def _find_clock(rest: str, phrase: bool):
    """-> (minute | None, end) for the first clock time in `rest`, or None if there is none. minute None = unreadable."""
    sp = _spoken_clock(rest, phrase)
    if sp is not None:
        return sp
    m = CLOCK.search(rest)
    if m:
        h = int(m.group(1))
        mi = int(m.group(2) or 0)
        ok = 1 <= h <= 12 and 0 <= mi <= 59
        return ((h % 12 + (12 if m.group(3).lower() == "p" else 0)) * 60 + mi if ok else None, m.end())
    m = CLOCK_24.search(rest) or CLOCK_24_DOT.search(rest)
    if m:
        h = int(m.group(1))
        period, end = _period_after(rest, m.end())
        hour = _with_period(h, period) if period is not None and 1 <= h <= 12 else h
        return (hour * 60 + int(m.group(2)), end)
    m = NOON.search(rest)
    if m:
        return (0 if m.group(1).lower() == "midnight" else 12 * 60, m.end())
    m = CLOCK_BARE.search(rest)
    if m:
        h = int(m.group(1))
        if h > 23:
            return (None, m.end())
        period, end = _period_after(rest, m.end())
        return (_resolve_hour(h, None, period, rest) * 60, end)
    return None


def _part_of_day(word: str) -> int:
    return {"morning": 9 * 60, "afternoon": 15 * 60, "evening": 19 * 60}.get(word.lower(), 20 * 60)


def parse_time_phrase(text: str) -> int | None:
    """Minute of the day for a time as said ("6pm", "half past 10", "20.35", "noon", "7 in the evening"), or None."""
    t = _clean(text or "")
    if not t:
        return None
    t = NUMBER_WORD.sub(lambda m: m.group(0) if not m.group(1) else str(NUMBER_WORDS[m.group(1).lower()]), t)
    s = t if t.startswith("at ") or t.startswith("@") else "at " + t
    found = _find_clock(s, phrase=True)
    if found is not None:
        return found[0]
    p = PART_OF_DAY.search(s)
    if p:
        return _part_of_day(p.group(1) or p.group(2))
    return None


def normalize_time(text: str | None) -> str | None:
    """"HH:MM" for a time as said, "HH:MM" or None. A missing time (None / empty) is the app's default, 09:00."""
    if text is None or not str(text).strip():
        return None
    m = parse_time_phrase(str(text))
    return None if m is None else f"{m // 60:02d}:{m % 60:02d}"


# ---------------------------------------------------------------- days
def _date_of(day: int, month: int, year: int | None, today: date) -> date | None:
    try:
        if year is not None:
            return date(year, month, day)
        d = date(today.year, month, day)
        return d if d >= today else date(today.year + 1, month, day)
    except ValueError:
        return None


def _numeric_date(m, today: date) -> date | None:
    y = m.group(3)
    year = None if not y else (2000 + int(y) if len(y) == 2 else int(y))
    return _date_of(int(m.group(1)), int(m.group(2)), year, today)


def _day_of_month(day: int, today: date) -> date | None:
    for k in range(13):
        mo = today.month - 1 + k
        y, mo = today.year + mo // 12, mo % 12 + 1
        try:
            d = date(y, mo, day)
        except ValueError:
            continue
        if d >= today:
            return d
    return None


def _next_weekday(target: int, today: date, minute: int, now: datetime, strict: bool) -> date:
    ahead = (target - today.weekday()) % 7
    if ahead == 0 and (strict or minute <= now.hour * 60 + now.minute):
        ahead = 7
    return today + timedelta(days=ahead)


def resolve_date(text: str | None, minute: int, now: datetime) -> date | None:
    """The day for a date as said: today, tomorrow, weekdays ("next monday"), "YYYY-MM-DD", "20/4", "march 3rd", "the 15th"."""
    if text is None:
        return None
    t = _clean(text).removesuffix(".").strip()
    t = re.sub(r"^(?:on|by|later)\s+", "", t).removesuffix(" itself")
    if not t:
        return None
    today = now.date()

    def whole(rx):
        m = rx.search(t)
        return m if m and m.start() == 0 and m.end() == len(t) else None

    m = whole(ISO_DATE)
    if m:
        try:
            return date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
        except ValueError:
            return None
    m = whole(NUMERIC_DATE)
    if m:
        return _numeric_date(m, today)
    m = whole(DAY_MONTH)
    if m:
        return _date_of(int(m.group(1)), MONTHS[m.group(2).lower()], int(m.group(3)) if m.group(3) else None, today)
    m = whole(MONTH_DAY)
    if m:
        return _date_of(int(m.group(2)), MONTHS[m.group(1).lower()], int(m.group(3)) if m.group(3) else None, today)
    m = whole(DAY_OF_MONTH)
    if m:
        return _day_of_month(int(m.group(1)), today)
    if whole(DAY_AFTER) or t == "the day after tomorrow":
        return today + timedelta(days=2)
    if whole(TOMORROW):
        return today + timedelta(days=1)
    if whole(TODAY):
        return today
    m = whole(NEXT_DOW)
    if m:
        return _next_weekday(DAY_NAMES[m.group(2).lower()], today, minute, now, strict=(m.group(1) or "").lower() == "next")
    return None


def normalize_date(text: str | None, now: datetime, time_text: str | None = None) -> str | None:
    """"YYYY-MM-DD" for a date as said, or None when missing or unreadable. `time_text` is the reminder's time as said
    (it decides whether today's weekday still counts); a missing or unreadable time is 09:00."""
    if text is None or not str(text).strip():
        return None
    m = parse_time_phrase(time_text) if time_text else None
    d = resolve_date(str(text), DEFAULT_MINUTE if m is None else m, now)
    return None if d is None else d.isoformat()
