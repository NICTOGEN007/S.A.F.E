"""Turns a dataset row into (prompt, completion) with the real FunctionGemma chat template.

The tools are passed to the template EXACTLY as loaded from tools.json (flat, lowercase types) first. Only if the
template cannot take that shape do we fall back to the {"function": {...}} wrapper (no value is ever changed).
`describe_template()` prints what the template did with the tools (e.g. whether it upper-cases "string"), because the
app's engine renders the same tools.json with its own copy of that template and the two must agree.
"""
from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common.tools import wrap_function  # noqa: E402


def _render(tok, messages, tools, add_generation_prompt):
    return tok.apply_chat_template(messages, tools=tools, tokenize=False, add_generation_prompt=add_generation_prompt)


def pick_tool_shape(tok, row) -> str:
    """'flat' if the template renders tools as loaded, else 'wrapped'. Verified by looking for the declaration."""
    name = (row["tools"][0].get("function") or row["tools"][0])["name"]
    try:
        s = _render(tok, row["messages"][:2], row["tools"], True)
        if f"declaration:{name}" in s or name in s:
            return "flat"
    except Exception:
        pass
    s = _render(tok, row["messages"][:2], [wrap_function(t) for t in row["tools"]], True)
    if name not in s:
        raise RuntimeError("the chat template did not render the tools in either shape")
    return "wrapped"


def prompt_completion(tok, row, shape: str = "flat") -> tuple[str, str]:
    tools = row["tools"] if shape == "flat" else [wrap_function(t) for t in row["tools"]]
    msgs = row["messages"]
    full = _render(tok, msgs, tools, False)
    prompt = _render(tok, msgs[:-1], tools, True)
    if not full.startswith(prompt):
        raise RuntimeError("prompt is not a prefix of the full text; check the chat template")
    return prompt, full[len(prompt):]


def describe_template(tok, row, shape: str) -> str:
    p, c = prompt_completion(tok, row, shape)
    return f"tool shape: {shape}\n--- PROMPT ---\n{p}\n--- COMPLETION ---\n{c}\n"
