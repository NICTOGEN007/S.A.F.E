"""Fake providers for tests. Also importable as custom "module:Class"
providers, which exercises the plug-in-your-own-code path."""

from __future__ import annotations

from server.providers.llm.base import LLMReply


class FakeSTT:
    def __init__(self, text: str = "what time is it") -> None:
        self.text = text
        self.calls: list[bytes] = []

    async def transcribe(self, wav_bytes: bytes) -> str:
        self.calls.append(wav_bytes)
        return self.text


class FakeTTS:
    async def synthesize(self, text: str) -> bytes | None:
        return b"RIFF" + text.encode()


class FakeLLM:
    def __init__(self, text: str = "It is noon.", refused: bool = False, fail: bool = False) -> None:
        self.text, self.refused, self.fail = text, refused, fail
        self.calls: list[tuple[str, list[dict]]] = []

    async def generate(self, system: str, messages: list[dict]) -> LLMReply:
        self.calls.append((system, [dict(m) for m in messages]))
        if self.fail:
            raise RuntimeError("model down")
        return LLMReply(self.text, refused=self.refused)


class FakeNotifier:
    async def send(self, text: str) -> None:
        pass
