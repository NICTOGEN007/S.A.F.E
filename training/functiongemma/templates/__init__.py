"""Template registry. `load(tool_names)` imports `functiongemma/templates/<tool>.py` for every tool in tools.json and
fails loudly (listing what is missing) if a tool has no template. Add an action = add one file here."""
from __future__ import annotations

import importlib
import pkgutil
from . import negatives  # noqa: F401  (the "no call" examples are not a tool)

_NEG = "negatives"


def available() -> list[str]:
    return sorted(m.name for m in pkgutil.iter_modules(__path__) if not m.name.startswith("_") and m.name != _NEG)


def missing(tool_names: list[str]) -> list[str]:
    have = set(available())
    return [t for t in tool_names if t not in have]


def load(tool_names: list[str]) -> dict:
    gone = missing(tool_names)
    if gone:
        raise RuntimeError(
            "No phrase template for tool(s): " + ", ".join(gone) + ". Add functiongemma/templates/<tool>.py for each "
            "(copy turn_on_flashlight.py as a starting point).")
    return {t: importlib.import_module(f"{__name__}.{t}") for t in tool_names}
