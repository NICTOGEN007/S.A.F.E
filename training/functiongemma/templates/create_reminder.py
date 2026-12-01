"""create_reminder(title, time?, date?, repeat_days?)

The model COPIES the time and the day exactly as the user said them; the app turns the words into a real time and date
(functiongemma/phrases.py is the Python port of that reader, and both are checked against one fixture). So here:
  * time  -> the time words as they appear in the sentence ("6pm", "half past 10", "20.35", "noon", "7 in the evening").
             Left out when the sentence has no time (the app then uses 9:00).
  * date  -> the day words as they appear ("today", "tomorrow", "friday", "next monday", "20/4", "march 3rd", "the 15th").
             Left out for repeating reminders and when no day was said.
  * repeat_days -> subset of mon..sun, in week order (a closed set, so it IS mapped: "weekends" -> sat, sun).
  * title -> the task, short, sentence case, without time or day words, never starting with "About" or "To".
Every as-said value is checked to appear word for word (case aside) in the sentence before a row is kept.
"""
from __future__ import annotations

import re
from datetime import timedelta

from ._base import Example, appears_verbatim, expand_all, pick, squash
from .. import timeutil
from ..noise import add_noise, wrap_flavour

TOOL = "create_reminder"
WEIGHT = 5.0
AS_SAID = ("time", "date")

DAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
DAY3 = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]
MONTHS = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"]

# ---------------------------------------------------------------- task bank
_PEOPLE = ["mum", "mom", "dad", "Ravi", "Priya", "grandma", "my sister", "Anita", "Rahul", "Dr Mehta", "the landlord", "Karan", "Neha", "uncle"]
_V_CALL = ["call", "phone", "text", "message", "email", "ring"]
_ITEMS = ["milk", "eggs", "vegetables", "groceries", "a gift", "bread", "medicine", "flowers", "a charger", "stamps", "printer ink", "notebooks"]
_DOCS = ["the report", "assignment 2", "the lab record", "the project file", "the application form", "the scholarship form",
         "the resume", "the feedback form", "the tax forms", "the permission slip", "the visa documents", "the essay"]
_BILLS = ["rent", "the electricity bill", "the phone bill", "the wifi bill", "exam fees", "the water bill", "college fees", "insurance",
          "the credit card bill", "the gas bill", "the bus pass fee"]
_SUBJ = ["maths", "physics", "chemistry", "biology", "history", "economics", "english", "algorithms", "networks", "statistics"]
_PLACES = ["the library", "the bank", "the gym", "the post office", "the pharmacy", "the doctor", "the dentist", "the principal's office"]

TASKS_V = (
    [f"{v} {p}" for v in _V_CALL for p in _PEOPLE]
    + [f"buy {i}" for i in _ITEMS] + [f"pick up {i}" for i in _ITEMS[:8]] + [f"order {i}" for i in _ITEMS[:6]]
    + [f"submit {d}" for d in _DOCS] + [f"finish {d}" for d in _DOCS] + [f"send {d}" for d in _DOCS[:8]] + [f"print {d}" for d in _DOCS[:6]]
    + [f"pay {b}" for b in _BILLS] + [f"revise {s}" for s in _SUBJ] + [f"study {s}" for s in _SUBJ] + [f"practice {s}" for s in _SUBJ[:6]]
    + [f"go to {p}" for p in _PLACES] + [f"visit {p}" for p in _PLACES] + [f"return books to {p}" for p in _PLACES[:1]]
    + ["take vitamins", "take my medicine", "take the tablets", "drink water", "go for a walk", "go for a run", "do yoga", "stretch",
       "water the plants", "feed the cat", "feed the dog", "charge my phone", "charge the laptop", "wash clothes", "do the laundry",
       "clean my room", "take out the trash", "cook dinner", "prepare lunch", "pack my bag", "pack the tiffin", "iron the uniform",
       "set up the lab", "join the zoom class", "join the meeting", "attend the webinar", "watch the lecture", "backup the laptop",
       "update my resume", "apply for the internship", "check my email", "check the results", "renew the bus pass", "book train tickets",
       "book the doctor appointment", "bring the id card", "carry the umbrella", "lock the door", "switch off the geyser", "turn off the stove",
       "take a break", "sleep early", "wake up the roommate", "call home", "call mum", "send the assignment", "buy a birthday gift",
       "check the attendance", "review my notes", "make flashcards", "solve the practice paper", "read chapter 4", "meditate",
       "take the bike for service", "refill the water bottle", "attend tuition", "go to tuition", "go to the temple", "pick up the parcel",
       "collect the marksheet", "meet the professor", "talk to the warden", "take photos of the notes"]
)
TASKS_N = (
    [f"{s} class" for s in _SUBJ] + [f"{s} exam" for s in _SUBJ] + [f"{s} tuition" for s in _SUBJ[:5]] + [f"{s} assignment" for s in _SUBJ]
    + ["dentist appointment", "doctor appointment", "team meeting", "project meeting", "mum's birthday", "dad's birthday", "Ravi's birthday",
       "lab session", "group study", "football practice", "cricket match", "gym session", "yoga class", "bus at the stop", "train to Delhi",
       "interview", "viva", "placement drive", "dinner with friends", "movie with Priya", "tea break", "medicine time", "vitamin time",
       "assignment deadline", "fees deadline", "form deadline", "rent due date", "wifi recharge", "phone recharge", "haircut",
       "mess dinner", "seminar", "guest lecture", "club meeting", "coding contest", "hackathon", "science fair", "library due date"]
)

_STOP = {"the", "a", "an", "my", "to", "for", "of", "and", "at", "in", "on", "up", "with"}


def _sentence_case(t: str) -> str:
    return t[:1].upper() + t[1:]


# ---------------------------------------------------------------- when: date + time
def _ordinal(d: int) -> str:
    suf = "th" if 10 <= d % 100 <= 20 else {1: "st", 2: "nd", 3: "rd"}.get(d % 10, "th")
    return f"{d}{suf}"


def _explicit_date(ctx):
    """A calendar date 3..300 days ahead, written the way people say it. Returns (iso, surface, exact).
    `exact` is False for "the 15th", which only names a day of the month."""
    rng = ctx.rng
    d = (ctx.now + timedelta(days=rng.randint(3, 300))).date()
    mon = MONTHS[d.month - 1]
    num = rng.choice([_ordinal(d.day), f"{d.day}"])
    form = rng.choice(["dmy", "dmy", "mdy", "mdy", "short", "iso", "slash", "slash", "the_of", "nth_of", "day_only"])
    exact = True
    if form == "dmy":
        s = f"{num} {mon}"
    elif form == "mdy":
        s = f"{mon} {num}"
    elif form == "short":
        s = rng.choice([f"{d.day} {mon[:3]}", f"{mon[:3]} {d.day}"])
    elif form == "iso":
        s = d.isoformat()
    elif form == "slash":
        s = f"{d.day}/{d.month}"  # day first, as written in India
    elif form == "the_of":
        s = f"the {_ordinal(d.day)} of {mon}"
    elif form == "nth_of":
        s = f"{_ordinal(d.day)} of {mon}"
    else:
        s, exact = f"the {_ordinal(d.day)}", False
    return d.isoformat(), s, exact


def _date_part(ctx):
    """-> (label | None, surface | None, kind, iso | None). The label is the day words as said; the surface may carry a
    leading "on". kind in none/today/tomorrow/weekday/explicit; iso is the real date when it is known exactly."""
    rng = ctx.rng
    r = rng.random()
    if r < 0.22:
        return None, None, "none", None
    if r < 0.37:
        surf = rng.choice(["today", "today", "today", "later today", "today itself"])
        return "today", surf, "today", ctx.now.date().isoformat()
    if r < 0.62:
        word = rng.choice(["tomorrow", "tomorrow", "tomorrow", "tmrw", "tomorow", "tommorow"])
        return word, word, "tomorrow", (ctx.now + timedelta(days=1)).date().isoformat()
    if r < 0.88:
        i = rng.randrange(7)
        name = DAYS[i]
        label = rng.choice([name, name, name, f"this {name}", f"next {name}", f"coming {name}", DAY3[i]])
        surf = rng.choice([label, label, f"on {label}"]) if not label.startswith(("this ", "next ", "coming ")) else label
        return label, surf, "weekday", None
    iso, surf, exact = _explicit_date(ctx)
    return surf, rng.choice([surf, f"on {surf}", f"on {surf}"]), "explicit", iso if exact else None


def _repeat(ctx):
    """-> (days list, surface)"""
    rng = ctx.rng
    r = rng.random()
    if r < 0.26:
        return DAY3[:], rng.choice(["every day", "daily", "everyday", "each day", "every single day", "all days"])
    if r < 0.40:
        return DAY3[:5], rng.choice(["on weekdays", "every weekday", "weekdays", "every weekday", "monday to friday", "mon to fri",
                                     "from monday to friday", "all weekdays", "on all weekdays"])
    if r < 0.52:
        return DAY3[5:], rng.choice(["on weekends", "every weekend", "weekends", "every weekend", "saturday and sunday", "every saturday and sunday",
                                     "sat and sun"])
    k = rng.choice([1, 1, 2, 2, 3])
    idx = sorted(rng.sample(range(7), k))
    names = [DAYS[i] for i in idx]
    plural = rng.random() < 0.35
    names_s = [n + "s" for n in names] if plural else names
    if rng.random() < 0.15:
        names_s = [DAY3[i] for i in idx]
    if k == 1:
        s = rng.choice([f"every {names_s[0]}", f"every {names_s[0]}", f"on {names_s[0]}" if plural else f"every {names_s[0]}"])
    else:
        body = ", ".join(names_s[:-1]) + " and " + names_s[-1]
        s = rng.choice([f"every {body}", f"on {body}", f"every {body}"] if not plural else [f"on {body}", f"every {body}", body])
    return [DAY3[i] for i in idx], s


def _time_part(ctx, date_kind):
    """-> (h, m, surface, style). Picks a plausible hour first, then a way to say it."""
    rng = ctx.rng
    r = rng.random()
    if r < 0.12:
        h = rng.choice([5, 6, 7, 8])          # early
    elif r < 0.45:
        h = rng.randint(9, 15)
    elif r < 0.85:
        h = rng.randint(16, 21)
    else:
        h = rng.choice([22, 23, 0, 12, 12, 1, 2, 3, 4])
    m = rng.choices([0, 30, 15, 45, 5, 10, 20, 25, 35, 40, 50, 55, 1, 59, 7, 42], weights=[40, 15, 8, 8, 3, 3, 3, 3, 3, 3, 3, 3, 1, 1, 2, 2])[0]
    if h == 12 and m == 0 and rng.random() < 0.5:
        return 12, 0, "noon", "noon"
    if h == 0 and m == 0 and rng.random() < 0.5:
        return 0, 0, "midnight", "midnight"
    allow_tonight = date_kind in ("none", "today")
    text, style = timeutil.render(h, m, rng, allow_tonight=allow_tonight, bare=True)
    return h, m, text, style


def _combine(ctx, kind, date_surf, time_surf, h):
    """Join date and time words in a natural order. -> (when-phrase, date label override or None).
    Any part may be missing. "tonight" can stand in for "today" and then it is the date as said."""
    rng = ctx.rng
    if time_surf is None:
        return (date_surf or ""), None
    bare_start = time_surf.startswith(("half", "quarter", "noon", "midnight"))
    if date_surf is None:
        return (rng.choice([f"at {time_surf}", time_surf]) if bare_start else rng.choice([f"at {time_surf}", f"at {time_surf}", time_surf])), None
    pre = "at " if rng.random() < 0.7 else ""
    if kind == "today" and (h >= 21 or h < 4) and re.match(r"^\d{1,2}([:.]\d\d)? ?(pm|am)?$", time_surf) and rng.random() < 0.3:
        return f"tonight at {time_surf}", "tonight"
    order = rng.random()
    if order < 0.45:
        return f"{date_surf} {pre}{time_surf}", None
    if order < 0.80:
        return f"{pre}{time_surf} {date_surf}", None
    return f"{date_surf}, {pre}{time_surf}", None


# ---------------------------------------------------------------- carriers
# {W} when-phrase, {V} imperative task ("call mum"), {N} noun task ("dentist appointment")
CARRIERS_ONCE = expand_all([
    "remind me to {V} {W}",
    "remind me {W} to {V}",
    "remind me {W} about {N}",
    "remind me about {N} {W}",
    "remind me of {N} {W}",
    "set a reminder to {V} {W}",
    "set a reminder {W} to {V}",
    "set a reminder for {N} {W}",
    "set reminder {W}: {V}",
    "set a reminder for {W} to {V}",
    "reminder {W}: {V}",
    "reminder: {V} {W}",
    "reminder for {N} {W}",
    "add a reminder to {V} {W}",
    "create a reminder to {V} {W}",
    "create a reminder for {N} {W}",
    "make a reminder {W} to {V}",
    "{W} remind me to {V}",
    "{W} reminder to {V}",
    "{V} {W}, remind me",
    "ping me {W} to {V}",
    "notify me {W} to {V}",
    "alert me {W} to {V}",
    "don't let me forget to {V} {W}",
    "dont forget to remind me to {V} {W}",
    "i need to {V} {W}, remind me",
    "i have to {V} {W}, remind me",
    "can you remind me to {V} {W}",
    "can you remind me {W} to {V}",
    "could you set a reminder to {V} {W}",
    "please remind me to {V} {W}",
    "kindly remind me to {V} {W}",
    "do remind me to {V} {W}",
    "remind me to {V} {W} only",
    "remind me {W} for {N}",
    "remember to remind me to {V} {W}",
    "i want a reminder to {V} {W}",
    "need a reminder for {N} {W}",
    "schedule a reminder to {V} {W}",
    "schedule {N} reminder {W}",
    "put a reminder {W}: {V}",
    "reminder me to {V} {W}",
    "remind me {W}, {V}",
])
CARRIERS_REPEAT = expand_all([
    "remind me {R} {W} to {V}",
    "remind me to {V} {R} {W}",
    "remind me to {V} {W} {R}",
    "set a reminder {R} {W} to {V}",
    "set a repeating reminder to {V} {W} {R}",
    "set a recurring reminder {R} {W}: {V}",
    "reminder {R} {W}: {V}",
    "{R} {W} remind me to {V}",
    "repeat a reminder to {V} {R} {W}",
    "create a recurring reminder for {N} {R} {W}",
    "remind me about {N} {R} {W}",
    "add a daily reminder to {V} {W}",  # only used with daily; filtered below
    "every time remind me to {V} {R} {W}",
    "please remind me {R} {W} to {V}",
    "can you remind me to {V} {R} {W}",
])
_NEEDS_WHEN = re.compile(r"\bfor \{W\}|\{W\} for\b|\{W\} about|\{W\} of\b")


def _tidy(text: str) -> str:
    text = re.sub(r"\s+([,:;])", r"\1", text)
    text = re.sub(r"([:;,])\s*([:;,])", r"\1", text)
    return re.sub(r"\s+", " ", text).strip()


def _build(ctx):
    """Picks everything about one sentence. -> dict with the plain text, label args and the strings to protect."""
    rng = ctx.rng
    repeating = rng.random() < 0.22
    use_noun = rng.random() < 0.3
    task_v = pick(ctx, TASKS_V)
    task_n = pick(ctx, TASKS_N)
    no_time = rng.random() < (0.12 if repeating else 0.17)
    truth: dict = {}

    if repeating:
        days, rsurf = _repeat(ctx)
        kind, label_date, date_surf, iso = "none", None, None, None
    else:
        label_date, date_surf, kind, iso = _date_part(ctx)
        days, rsurf = None, None
    if no_time:
        h = m = None
        tsurf = style = None
    else:
        h, m, tsurf, style = _time_part(ctx, kind)
        if style != "bare":
            truth["time"] = timeutil.hhmm(h, m)
    when, override = _combine(ctx, kind, date_surf, tsurf, h)
    if override:
        label_date, iso = override, ctx.now.date().isoformat()
    if label_date and iso:
        truth["date"] = iso

    if repeating:
        pool = [c for c in CARRIERS_REPEAT if not ("daily" in c and rsurf not in ("daily", "every day"))]
    else:
        pool = list(CARRIERS_ONCE)
    if not when:
        pool = [c for c in pool if not _NEEDS_WHEN.search(c)]
    tpl = pick(ctx, pool)
    task = task_n if ("{N}" in tpl or (use_noun and "{V}" not in tpl)) else task_v
    surf_task = task if rng.random() < 0.6 else task[:1].lower() + task[1:]
    text = tpl.replace("{W}", when).replace("{V}", surf_task).replace("{N}", surf_task)
    if rsurf:
        text = text.replace("{R}", rsurf)
    text = _tidy(text)

    args = {"title": _sentence_case(task)}
    if tsurf:
        args["time"] = tsurf
    if label_date:
        args["date"] = label_date
    if days:
        args["repeat_days"] = days
    prot = [surf_task, tsurf, date_surf, rsurf, when]
    return {"text": text, "args": args, "prot": [p for p in prot if p], "truth": truth}


def generate(ctx):
    rng = ctx.rng
    b = _build(ctx)
    must_copy = [b["args"]["title"]] + [b["args"][k] for k in AS_SAID if k in b["args"]]
    plain = b["text"]
    # Flavour and noise never touch the protected words, but a stray full stop at the end of "6 p.m." could still
    # break a phrase: so every attempt is checked, and a sentence that cannot be kept word for word stays plain.
    for _ in range(8):
        text = add_noise(wrap_flavour(plain, rng, 0.25), rng, b["prot"], level=1.0)
        if appears_verbatim(text, must_copy):
            break
    else:
        text = plain
    assert appears_verbatim(text, must_copy), (text, must_copy)
    return Example(TOOL, b["args"], text, [], b["truth"])


# ---------------------------------------------------------------- paraphrase validator
def _content_words(title: str) -> list[str]:
    return [w for w in re.findall(r"[a-z0-9']+", title.lower()) if w not in _STOP and len(w) > 1]


def _word_present(w: str, tokens: list[str], low: str) -> bool:
    if w in tokens or w.rstrip("s") in [t.rstrip("s") for t in tokens]:
        return True
    stem = w[:5] if len(w) >= 6 else w
    return any(t.startswith(stem) for t in tokens)


_TIMEISH = re.compile(r"\d\s?([ap]\.?m\b)|\b\d{1,2}[:.]\d{2}\b|\bnoon\b|\bmidnight\b|o'clock|\bhalf past\b|\bquarter (past|to)\b|"
                      r"\bin the (morning|afternoon|evening)\b|\btonight\b|\bat \d{1,2}\b")
_DATEISH = re.compile(r"\b\d{1,2}/\d{1,2}\b|\d{4}-\d\d-\d\d|\b(" + "|".join(MONTHS) + r")\b|\b\d{1,2}(st|nd|rd|th)\b")


def validate_paraphrase(text: str, args: dict) -> bool:
    """Keeps a reworded sentence only if the task is still there, the as-said time and day still appear word for word
    (and nothing else was added), and the repeat days still say the same thing."""
    low = squash(text)
    tokens = re.findall(r"[a-z0-9']+", low)
    if len(text) > 220 or "\n" in text:
        return False
    for w in _content_words(args["title"]):
        if not _word_present(w, tokens, low):
            return False
    if not appears_verbatim(text, [args.get("time"), args.get("date")]):
        return False
    if "time" not in args and _TIMEISH.search(low):
        return False
    day_hits = {DAYS[i] for i in range(7) if re.search(r"\b%s(s)?\b|\b%s\b" % (DAYS[i], DAY3[i]), low)}
    has_tom = bool(re.search(r"tomorrow|tmrw|tomorow|tommorow|2morrow", low))
    has_today = bool(re.search(r"\btoday\b|\btonight\b|this (morning|afternoon|evening)|later today", low))
    rep = args.get("repeat_days")
    if rep:
        want = {DAYS[DAY3.index(d)] for d in rep}
        if len(rep) == 7:
            if not re.search(r"every ?day|daily|each day|all days|every single day", low):
                return False
        elif rep == DAY3[:5]:
            if not (re.search(r"weekday|monday to friday|mon(day)? ?(to|-|through) ?fri", low) or want <= day_hits):
                return False
        elif rep == DAY3[5:]:
            if not (re.search(r"weekend", low) or want <= day_hits or {"saturday", "sunday"} <= day_hits):
                return False
        elif not want <= day_hits or (day_hits - want):
            return False
        return not has_tom
    date = args.get("date")
    if date is None:
        return not (day_hits or has_tom or has_today or _DATEISH.search(low))
    d = squash(date)
    label_days = {DAYS[i] for i in range(7) if re.search(r"\b%s\b|\b%s\b" % (DAYS[i], DAY3[i]), d)}
    if label_days:
        return day_hits <= label_days and not has_tom
    if re.search(r"tomorrow|tmrw|tomorow|tommorow|2morrow", d):
        return not day_hits
    if d in ("today", "tonight"):
        return not day_hits and not has_tom
    return not day_hits and not has_tom  # a calendar date: it appears verbatim and no weekday was added
