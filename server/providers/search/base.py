"""Interface every web search provider implements."""

from __future__ import annotations

import html
import re
from dataclasses import dataclass
from typing import Protocol


@dataclass
class SearchResult:
    title: str
    url: str
    snippet: str


class SearchProvider(Protocol):
    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        """Up to ``max_results`` results, best first. Raise on failure."""
        ...


_TAGS = re.compile(r"<[^>]+>")


def clean(text: str | None) -> str:
    """Strip HTML tags and entities that some APIs put in snippets."""
    return " ".join(html.unescape(_TAGS.sub("", text or "")).split())
