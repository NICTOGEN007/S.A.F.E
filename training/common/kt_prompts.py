"""Reads the app's prompts out of Prompts.kt at run time, so training always uses the exact text the app sends.

Only a small, well-defined slice of Kotlin is understood: string literals joined with `+`, `\\n`/`\\"` escapes,
`${NAME.format(now)}` for a DateTimeFormatter constant, and `${...}` for anything else (kept as a placeholder).
"""
from __future__ import annotations

import re
from datetime import datetime
from pathlib import Path

from .tools import REPO_ROOT

PROMPTS_KT = REPO_ROOT / "android/app/src/main/java/com/studyplanner/app/ai/local/Prompts.kt"

_FMT_RE = re.compile(r'val\s+(\w+)\s*=\s*DateTimeFormatter\.ofPattern\("([^"]+)"')
_DAYS = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
_MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October",
           "November", "December"]


def java_format(pattern: str, dt: datetime) -> str:
    """Formats `dt` with a java.time pattern (English locale). Supports y M d H h m s a E and 'quoted' text."""
    out, i = [], 0
    while i < len(pattern):
        c = pattern[i]
        if c == "'":
            j = pattern.index("'", i + 1)
            out.append(pattern[i + 1:j] if j > i + 1 else "'")
            i = j + 1
            continue
        if not c.isalpha():
            out.append(c)
            i += 1
            continue
        j = i
        while j < len(pattern) and pattern[j] == c:
            j += 1
        n = j - i
        i = j
        if c == "y":
            out.append(f"{dt.year:04d}" if n != 2 else f"{dt.year % 100:02d}")
        elif c == "M":
            out.append(_MONTHS[dt.month - 1] if n >= 4 else _MONTHS[dt.month - 1][:3] if n == 3 else f"{dt.month:0{n}d}")
        elif c == "d":
            out.append(f"{dt.day:0{n}d}")
        elif c == "H":
            out.append(f"{dt.hour:0{n}d}")
        elif c == "h":
            out.append(f"{(dt.hour % 12) or 12:0{n}d}")
        elif c == "m":
            out.append(f"{dt.minute:0{n}d}")
        elif c == "s":
            out.append(f"{dt.second:0{n}d}")
        elif c == "a":
            out.append("AM" if dt.hour < 12 else "PM")
        elif c == "E":
            d = _DAYS[dt.weekday()]
            out.append(d if n >= 4 else d[:3])
        else:
            raise ValueError(f"unsupported java time pattern letter {c!r} in {pattern!r}")
    return "".join(out)


def formatters(kt: str) -> dict[str, str]:
    return dict(_FMT_RE.findall(kt))


def _literals(expr: str) -> str:
    """Joins the "..." literals of a `"a" + "b"` expression into one string, decoding Kotlin escapes."""
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', expr)
    s = "".join(parts)
    return (s.replace('\\"', '"').replace("\\n", "\n").replace("\\t", "\t").replace("\\\\", "\\")
            .replace("\\$", "$"))


def system_template(fn_name: str, kt_path: Path | str = PROMPTS_KT) -> str:
    """The `system = ...` text of `fun <fn_name>(...)`. `${X.format(now)}` stays as `{X}`; other `${..}` as `{..}`."""
    kt = Path(kt_path).read_text(encoding="utf-8")
    m = re.search(r"fun\s+%s\s*\(" % re.escape(fn_name), kt)
    if not m:
        raise KeyError(f"fun {fn_name} not found in {kt_path}")
    body = kt[m.end():]
    sm = re.search(r"system\s*=\s*", body)
    start = sm.end()
    # the expression runs until the `user =` argument that follows
    um = re.search(r",\s*\n\s*user\s*=", body[start:])
    expr = body[start:start + um.start()]
    text = _literals(expr)
    text = re.sub(r"\$\{(\w+)\.format\(\w+\)\}", r"{\1}", text)
    text = re.sub(r"\$\{([^}]*)\}", r"{\1}", text)
    return text


def action_system(now: datetime, kt_path: Path | str = PROMPTS_KT) -> str:
    """Byte-for-byte the developer text `Prompts.action(now)` builds in the app."""
    kt = Path(kt_path).read_text(encoding="utf-8")
    fmts = formatters(kt)
    tpl = system_template("action", kt_path)
    return re.sub(r"\{(\w+)\}", lambda mm: java_format(fmts[mm.group(1)], now), tpl)


def chat_system(now: datetime, kt_path: Path | str = PROMPTS_KT) -> str:
    kt = Path(kt_path).read_text(encoding="utf-8")
    fmts = formatters(kt)
    tpl = system_template("chat", kt_path)
    return re.sub(r"\{(\w+)\}", lambda mm: java_format(fmts[mm.group(1)], now), tpl)
