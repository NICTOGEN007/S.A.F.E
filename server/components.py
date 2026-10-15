"""Builds the providers chosen in secure.config."""

from __future__ import annotations

import inspect
from dataclasses import dataclass, field
from typing import Any

import httpx

from core.config import provider_choice, section
from core.registry import ConfigError
from server.providers import LLM, NOTIFY, SEARCH, STT, TTS
from server.providers.llm.base import LLMProvider
from server.providers.notify.base import Notifier
from server.providers.search.base import SearchProvider
from server.providers.stt.base import STTProvider
from server.providers.tts.base import TTSProvider

BUILTIN_SEARCH = "builtin"
NO_SEARCH = "none"


@dataclass
class Components:
    llm: LLMProvider
    stt: STTProvider
    tts: TTSProvider
    notifier: Notifier
    # A separate web search provider, or None for "builtin" or "none".
    search: SearchProvider | None = None
    # Config names of the chosen providers ("llm", "stt", "tts", "notify",
    # "search"), used to look up prices in [budget.prices].
    names: dict[str, str] = field(default_factory=dict)
    search_max_results: int = 5


def build_llm(config: dict[str, Any], http: httpx.AsyncClient) -> LLMProvider:
    name, options = provider_choice(config, "llm", "claude")
    search_name, search_options = provider_choice(config, "search", NO_SEARCH)
    if search_name != BUILTIN_SEARCH:
        return LLM.create(name, options, http=http)
    if "web_search" not in inspect.signature(LLM.resolve(name)).parameters:
        raise ConfigError(
            f'[search] provider = "builtin" needs an AI model with its own web search, and {name!r} has '
            'none. Choose tavily, brave, searxng or duckduckgo instead (see docs/search-and-budget.md).'
        )
    return LLM.create(name, options, http=http, web_search=search_options)


def build_stt(config: dict[str, Any], http: httpx.AsyncClient) -> STTProvider:
    name, options = provider_choice(config, "stt", "deepgram")
    return STT.create(name, options, http=http)


def build_tts(config: dict[str, Any], http: httpx.AsyncClient) -> TTSProvider:
    name, options = provider_choice(config, "tts", "openai")
    return TTS.create(name, options, http=http)


def build_notifier(config: dict[str, Any], http: httpx.AsyncClient) -> Notifier:
    name, options = provider_choice(config, "notify", "console")
    return NOTIFY.create(name, options, http=http)


def build_search(config: dict[str, Any], http: httpx.AsyncClient) -> SearchProvider | None:
    """A separate search provider, or None when searching is off or done by the AI model."""
    name, options = provider_choice(config, "search", NO_SEARCH)
    if name in (BUILTIN_SEARCH, NO_SEARCH):
        return None
    return SEARCH.create(name, options, http=http)


def build_components(config: dict[str, Any], http: httpx.AsyncClient) -> Components:
    names = {part: provider_choice(config, part, default)[0] for part, default in
             (("llm", "claude"), ("stt", "deepgram"), ("tts", "openai"), ("notify", "console"), ("search", NO_SEARCH))}
    return Components(
        llm=build_llm(config, http),
        stt=build_stt(config, http),
        tts=build_tts(config, http),
        notifier=build_notifier(config, http),
        search=build_search(config, http),
        names=names,
        search_max_results=int(section(config, "search").get("max_results", 5)),
    )
