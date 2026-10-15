"""Base class for providers that are stubbed out but not written yet."""

from __future__ import annotations

import inspect

from core.registry import ConfigError


class Placeholder:
    """Selecting a placeholder provider fails at startup with a pointer to
    the file to fill in. To implement one: write the methods in its file,
    then remove ``Placeholder`` from the class's bases."""

    def __init__(self, **options) -> None:
        cls = type(self)
        raise ConfigError(
            f"{cls.__name__} ({inspect.getfile(cls)}) is a placeholder that hasn't been "
            "implemented yet. Fill in the TODOs in that file, or choose another provider "
            "in secure.config."
        )
