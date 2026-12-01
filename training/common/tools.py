"""Loads the shared action list (tools.json). Training never keeps its own copy.

`android/app/src/main/assets/ai/tools.json` is owned by the app. It is loaded EXACTLY as written (flat
`{"name","description","parameters"}` with lowercase JSON-schema types, like Google's own LiteRT tools.json): types are
never converted here, because the app's engine renders its prompt from that same file. How the FunctionGemma chat
template renders those tools is checked against the real tokenizer in `functiongemma/fmt.py` (and printed by
`train.py`), never assumed.
"""
from __future__ import annotations

import json
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
TOOLS_JSON = REPO_ROOT / "android" / "app" / "src" / "main" / "assets" / "ai" / "tools.json"


def load_tools(path: str | Path | None = None) -> list[dict]:
    p = Path(path) if path else TOOLS_JSON
    if not p.exists():
        raise FileNotFoundError(
            f"{p} does not exist. The app's tools.json is the single source of truth for the action list; "
            "create it (or pass --tools PATH) before generating data."
        )
    raw = json.loads(p.read_text(encoding="utf-8"))
    if isinstance(raw, dict) and "tools" in raw:
        raw = raw["tools"]
    return raw


def fn_of(tool: dict) -> dict:
    """The function declaration whether the tool is flat or wrapped as {"function": {...}}."""
    return tool.get("function", tool)


def wrap_function(tool: dict) -> dict:
    """Structural wrap {"function": {...}} (Google's dataset layout). Does not touch any value, types included."""
    return tool if "function" in tool else {"function": tool}


def tool_names(tools: list[dict]) -> list[str]:
    return [fn_of(t)["name"] for t in tools]


def get_tool(tools: list[dict], name: str) -> dict:
    for t in tools:
        if fn_of(t)["name"] == name:
            return t
    raise KeyError(name)


def params_of(tool: dict) -> dict:
    return (fn_of(tool).get("parameters") or {}).get("properties", {}) or {}


def required_of(tool: dict) -> list[str]:
    return (fn_of(tool).get("parameters") or {}).get("required", []) or []
