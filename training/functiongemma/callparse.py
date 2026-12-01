"""Parse / render FunctionGemma function-call text: <start_function_call>call:NAME{key:<escape>v<escape>,...}<end_function_call>."""
from __future__ import annotations

import re

SC, EC, ESC = "<start_function_call>", "<end_function_call>", "<escape>"


def _parse_value(s: str, i: int):
    """Parses one value at s[i:]; returns (value, next_index)."""
    if s.startswith(ESC, i):
        j = s.index(ESC, i + len(ESC))
        return s[i + len(ESC):j], j + len(ESC)
    if s[i] == "[":
        i += 1
        items = []
        while i < len(s) and s[i] != "]":
            v, i = _parse_value(s, i)
            items.append(v)
            if i < len(s) and s[i] == ",":
                i += 1
        return items, i + 1
    if s[i] == "{":
        d, i = _parse_dict(s, i + 1)
        return d, i
    m = re.match(r"[^,}\]]*", s[i:])
    raw = m.group(0).strip()
    i += m.end()
    if raw in ("true", "false"):
        return raw == "true", i
    try:
        return (int(raw) if re.fullmatch(r"-?\d+", raw) else float(raw)), i
    except ValueError:
        return raw, i


def _parse_dict(s: str, i: int):
    out = {}
    while i < len(s) and s[i] != "}":
        m = re.match(r"\s*([\w\-.]+)\s*:", s[i:])
        if not m:
            raise ValueError(f"bad argument at {s[i:i+30]!r}")
        key = m.group(1)
        i += m.end()
        out[key], i = _parse_value(s, i)
        if i < len(s) and s[i] == ",":
            i += 1
    return out, i + 1


def parse_calls(text: str) -> list[dict]:
    """All function calls in a model output as [{"name":..., "arguments": {...}}]. Malformed calls are skipped."""
    calls = []
    for raw in re.findall(re.escape(SC) + r"(.*?)" + re.escape(EC), text, re.S):
        raw = raw.strip()
        m = re.match(r"call:([\w.\-]+)\s*\{", raw)
        if not m:
            continue
        try:
            args, _ = _parse_dict(raw, m.end())
        except (ValueError, IndexError):
            continue
        calls.append({"name": m.group(1), "arguments": args})
    return calls


def parse_text(text: str) -> str | None:
    """The plain reply if the output has no call at all."""
    if SC in text:
        return None
    return re.sub(r"<end_of_turn>|<start_function_response>|<eos>|<pad>", "", text).strip()


def _render_value(v) -> str:
    if isinstance(v, list):
        return "[" + ",".join(_render_value(x) for x in v) + "]"
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, (int, float)):
        return str(v)
    return f"{ESC}{v}{ESC}"


def render_call(name: str, args: dict) -> str:
    body = ",".join(f"{k}:{_render_value(v)}" for k, v in sorted(args.items()))
    return f"{SC}call:{name}{{{body}}}{EC}"
