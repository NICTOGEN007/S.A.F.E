"""Builds the providers chosen in secure.config."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

import httpx

from core.config import provider_choice
from server.providers import LLM, NOTIFY, STT, TTS
from server.providers.llm.base import LLMProvider
from server.providers.notify.base import Notifier
from server.providers.stt.base import STTProvider
from server.providers.tts.base import TTSProvider


@dataclass
class Components:
    llm: LLMProvider
    stt: STTProvider
    tts: TTSProvider
    notifier: Notifier


def build_llm(config: dict[str, Any], http: httpx.AsyncClient) -> LLMProvider:
    name, options = provider_choice(config, "llm", "claude")
    return LLM.create(name, options, http=http)


def build_stt(config: dict[str, Any], http: httpx.AsyncClient) -> STTProvider:
    name, options = provider_choice(config, "stt", "deepgram")
    return STT.create(name, options, http=http)


def build_tts(config: dict[str, Any], http: httpx.AsyncClient) -> TTSProvider:
    name, options = provider_choice(config, "tts", "openai")
    return TTS.create(name, options, http=http)


def build_notifier(config: dict[str, Any], http: httpx.AsyncClient) -> Notifier:
    name, options = provider_choice(config, "notify", "console")
    return NOTIFY.create(name, options, http=http)


def build_components(config: dict[str, Any], http: httpx.AsyncClient) -> Components:
    return Components(
        llm=build_llm(config, http),
        stt=build_stt(config, http),
        tts=build_tts(config, http),
        notifier=build_notifier(config, http),
    )
