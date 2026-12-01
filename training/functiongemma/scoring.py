"""Scores a model's calls against the labels. No torch here, so it is easy to test.

Three levels of "right", reported side by side:
  * exact       the function name and every argument identical to the label, character for character;
  * normalized  like exact, but a reminder's `time` and `date` are compared by MEANING after the app's own reader
                (functiongemma/phrases.py: "6pm" == "18:00", "tmrw" == "tomorrow", "20/4" read against the row's
                "now") and `title` ignoring case and spacing. This is the number that matters: the app does the same
                normalizing, so a phrase it reads the same way is a right answer;
  * lenient     old measure: lower-cased text with punctuation stripped.
"""
from __future__ import annotations

import re
from collections import defaultdict
from datetime import datetime

from functiongemma import callparse, phrases

_NOW = re.compile(r"given in YYYY-MM-DDTHH:MM:SS format: (\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)")


def norm(v):
    if isinstance(v, str):
        return re.sub(r"[^a-z0-9: ]", "", v.lower()).strip()
    if isinstance(v, list):
        return [norm(x) for x in v]
    return v


def lenient_args(a):
    return {k: norm(v) for k, v in sorted(a.items())}


def row_now(row) -> datetime | None:
    """The 'current date and time' the row's developer text told the model (None if it can't be found)."""
    dev = (row.get("messages") or [None])[0]
    m = _NOW.search(dev["content"]) if dev else None
    return datetime.fromisoformat(m.group(1)) if m else None


def _squash(s) -> str:
    return re.sub(r"\s+", " ", str(s)).strip().lower()


def normalize_args(name: str, args: dict, now: datetime | None) -> dict:
    """Arguments reduced to what the app would act on. Only create_reminder has as-said fields."""
    if name != "create_reminder":
        return {k: (_squash(v) if isinstance(v, str) else v) for k, v in sorted(args.items())}
    now = now or datetime(2026, 11, 27)
    out = {}
    for k, v in sorted(args.items()):
        if k == "title":
            out[k] = _squash(v)
        elif k == "time":
            n = phrases.normalize_time(v)
            out[k] = n if n is not None else "?" + _squash(v)      # unreadable: only the same words match
        elif k == "date":
            n = phrases.normalize_date(v, now, args.get("time"))
            out[k] = n if n is not None else "?" + _squash(v)
        else:
            out[k] = v
    return out


def args_equal_normalized(name: str, got: dict, want: dict, now: datetime | None) -> bool:
    return normalize_args(name, got, now) == normalize_args(name, want, now)


def score(rows, outputs):
    per = defaultdict(lambda: {"n": 0, "name_ok": 0, "exact": 0, "normalized": 0, "lenient": 0})
    neg = {"n": 0, "false_trigger": 0}
    pos_miss = 0
    n_pos = 0
    failures = []
    for r, o in zip(rows, outputs):
        want = r["messages"][2]
        calls = callparse.parse_calls(o)
        if "tool_calls" not in want:
            neg["n"] += 1
            if calls:
                neg["false_trigger"] += 1
                failures.append({"user": r["messages"][1]["content"], "want": "no call", "got": calls})
            continue
        n_pos += 1
        w = want["tool_calls"][0]["function"]
        p = per[w["name"]]
        p["n"] += 1
        if not calls:
            pos_miss += 1
            failures.append({"user": r["messages"][1]["content"], "want": w, "got": o.strip()[:120]})
            continue
        g = calls[0]
        if g["name"] != w["name"]:
            failures.append({"user": r["messages"][1]["content"], "want": w, "got": g})
            continue
        p["name_ok"] += 1
        if g["arguments"] == w["arguments"]:
            p["exact"] += 1
            p["normalized"] += 1
            p["lenient"] += 1
        elif args_equal_normalized(w["name"], g["arguments"], w["arguments"], row_now(r)):
            p["normalized"] += 1
            if lenient_args(g["arguments"]) == lenient_args(w["arguments"]):
                p["lenient"] += 1
            failures.append({"user": r["messages"][1]["content"], "want": w, "got": g, "note": "normalized only"})
        elif lenient_args(g["arguments"]) == lenient_args(w["arguments"]):
            p["lenient"] += 1
            failures.append({"user": r["messages"][1]["content"], "want": w, "got": g, "note": "lenient only"})
        else:
            failures.append({"user": r["messages"][1]["content"], "want": w, "got": g})
    tot = {k: sum(v[k] for v in per.values()) for k in ("n", "name_ok", "exact", "normalized", "lenient")}
    res = {
        "positives": n_pos, "name_match": round(tot["name_ok"] / max(1, n_pos), 4),
        "exact_match": round(tot["exact"] / max(1, n_pos), 4),
        "normalized_match": round(tot["normalized"] / max(1, n_pos), 4),
        "lenient_match": round(tot["lenient"] / max(1, n_pos), 4), "miss_rate_on_positives": round(pos_miss / max(1, n_pos), 4),
        "negatives": neg["n"], "false_trigger_rate": round(neg["false_trigger"] / max(1, neg["n"]), 4),
        "per_tool": {k: {**v, "exact_rate": round(v["exact"] / max(1, v["n"]), 3), "normalized_rate": round(v["normalized"] / max(1, v["n"]), 3)}
                     for k, v in per.items()},
    }
    return res, failures
