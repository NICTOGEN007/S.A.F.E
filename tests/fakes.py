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
    """Replies with ``text``. ``tool_calls`` is a list of (name, args) the
    "model" calls first, through run_tool, before answering."""

    def __init__(self, text: str = "It is noon.", refused: bool = False, fail: bool = False,
                 tool_calls: list | None = None, usage: list | None = None) -> None:
        self.text, self.refused, self.fail = text, refused, fail
        self.usage = usage or []
        self.tool_calls = tool_calls or []
        self.calls: list[tuple[str, list[dict]]] = []
        self.tool_results: list = []
        self.tool_names: list[str] = []

    async def generate(self, system, messages, tools=(), run_tool=None) -> LLMReply:
        self.calls.append((system, [dict(m) for m in messages]))
        self.tool_names = [t.name for t in tools]
        if self.fail:
            raise RuntimeError("model down")
        for name, args in self.tool_calls:
            self.tool_results.append(await run_tool(name, args))
        return LLMReply(self.text, refused=self.refused, usage=list(self.usage))


class FakeNotifier:
    def __init__(self, fail: bool = False) -> None:
        self.sent: list[str] = []
        self.fail = fail

    async def send(self, text: str) -> None:
        if self.fail:
            raise RuntimeError("notifier down")
        self.sent.append(text)


class FakeSearch:
    def __init__(self, results=None, fail: bool = False) -> None:
        from server.providers.search.base import SearchResult

        self.results = results if results is not None else [
            SearchResult("Sunny in London", "https://weather.example/london", "21 degrees and sunny.")]
        self.fail = fail
        self.queries: list[str] = []

    async def search(self, query: str, max_results: int):
        self.queries.append(query)
        if self.fail:
            raise RuntimeError("search down")
        return self.results[:max_results]
