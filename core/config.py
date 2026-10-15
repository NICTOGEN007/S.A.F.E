"""Loads ``secure.config`` (TOML syntax) plus secrets from ``.env``.

secure.config chooses providers and their options; it holds no secrets and is
safe to commit. Secrets (API keys, the device token) live in .env, and the
config refers to them by environment-variable name (``api_key_env = ...``).
"""

from __future__ import annotations

import os
from pathlib import Path
from typing import Any

from core.registry import ConfigError

try:
    import tomllib
except ModuleNotFoundError:  # Python < 3.11
    import tomli as tomllib  # type: ignore[no-redef]

DEFAULT_CONFIG_PATH = "secure.config"


def load_config(path: str | None = None, env_file: str | None = ".env") -> dict[str, Any]:
    """Read the config file. ``SECURE_CONFIG`` overrides the default path.
    Values already in the environment win over the .env file."""
    if env_file:
        from dotenv import load_dotenv

        load_dotenv(env_file, override=False)
    config_path = Path(path or os.environ.get("SECURE_CONFIG") or DEFAULT_CONFIG_PATH)
    if not config_path.exists():
        raise ConfigError(f"Config file {config_path} not found (copy it from the repo root).")
    try:
        with config_path.open("rb") as f:
            return tomllib.load(f)
    except tomllib.TOMLDecodeError as exc:
        raise ConfigError(f"{config_path} is not valid TOML: {exc}") from exc


def section(config: dict[str, Any], dotted: str) -> dict[str, Any]:
    """``section(cfg, "client.wake_word")`` -> that table, or {} if absent."""
    node: Any = config
    for key in dotted.split("."):
        node = node.get(key, {}) if isinstance(node, dict) else {}
    return node if isinstance(node, dict) else {}


def provider_choice(config: dict[str, Any], dotted: str, default: str) -> tuple[str, dict[str, Any]]:
    """Return (provider name, that provider's options) for a component.

    For ``[stt] provider = "deepgram"`` this returns
    ("deepgram", <the [stt.deepgram] table>). A custom "module:Class"
    provider reads its options from an ``options`` table instead."""
    table = section(config, dotted)
    name = str(table.get("provider", default))
    options = table.get(name, table.get("options", {}) if ":" in name else {})
    if not isinstance(options, dict):
        raise ConfigError(f"[{dotted}.{name}] must be a table")
    return name, dict(options)


def require_env(name: str, purpose: str) -> str:
    value = os.environ.get(name, "")
    if not value:
        raise ConfigError(f"{name} is not set ({purpose}). Add it to .env.")
    return value
