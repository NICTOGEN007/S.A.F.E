"""Swappable components ("providers").

Every replaceable part of the assistant (the AI model, speech-to-text,
text-to-speech, the trigger, ...) is looked up by name in a ``Registry``.
Built-in providers are imported lazily, so a provider's dependencies only need
to be installed if you actually select it in ``secure.config``.

To plug in your own implementation without touching this repo, set the
provider to an import path instead of a name:

    [llm]
    provider = "my_package.my_module:MyLLM"
"""

from __future__ import annotations

import importlib
import inspect
from typing import Any, Mapping


class ConfigError(RuntimeError):
    """A setting in secure.config or .env is missing or invalid."""


class Registry:
    def __init__(self, kind: str, builtins: Mapping[str, str]) -> None:
        """``builtins`` maps provider names to "module.path:ClassName"."""
        self.kind = kind
        self._builtins = dict(builtins)

    @property
    def names(self) -> list[str]:
        return sorted(self._builtins)

    def register(self, name: str, target: str) -> None:
        self._builtins[name] = target

    def resolve(self, name: str) -> type:
        target = self._builtins.get(name)
        if target is None:
            if ":" not in name:
                raise ConfigError(
                    f"Unknown {self.kind} provider {name!r}. "
                    f"Choose one of: {', '.join(self.names)} (or use 'module:Class')."
                )
            target = name
        module_name, _, attr = target.partition(":")
        try:
            module = importlib.import_module(module_name)
        except ImportError as exc:
            raise ConfigError(
                f"{self.kind} provider {name!r} needs a package that isn't installed: {exc}"
            ) from exc
        try:
            return getattr(module, attr)
        except AttributeError as exc:
            raise ConfigError(f"{module_name} has no {attr!r} (from {self.kind} provider {name!r})") from exc

    def create(self, name: str, options: Mapping[str, Any] | None = None, **deps: Any) -> Any:
        """Build provider ``name``. ``options`` come from its config table
        (e.g. ``[stt.deepgram]``); ``deps`` are shared objects such as an
        HTTP client."""
        cls = self.resolve(name)
        params = inspect.signature(cls).parameters
        takes_any = any(p.kind is p.VAR_KEYWORD for p in params.values())
        # Only hand a provider the shared objects it asks for by name.
        wanted = {k: v for k, v in deps.items() if takes_any or k in params}
        try:
            return cls(**wanted, **dict(options or {}))
        except TypeError as exc:
            raise ConfigError(f"Bad options for {self.kind} provider {name!r}: {exc}") from exc
