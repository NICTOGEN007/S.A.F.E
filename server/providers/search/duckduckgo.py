"""Free web search with no key via the unofficial ``ddgs`` package (it queries
DuckDuckGo and other engines). Rate-limited, and can break when those sites
change. Install with: pip install ddgs"""

from __future__ import annotations

import asyncio

from server.providers.search.base import SearchResult, clean


class DuckDuckGoSearch:
    def __init__(self, region: str = "us-en", safesearch: str = "moderate", backend: str = "auto") -> None:
        """``region`` like "us-en", "uk-en", "in-en"; ``backend`` "auto" or e.g. "duckduckgo,brave"."""
        from ddgs import DDGS  # imported here so the package is only needed when selected

        self._ddgs = DDGS
        self._region = region
        self._safesearch = safesearch
        self._backend = backend

    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        def run() -> list[dict]:
            return list(self._ddgs().text(
                query, region=self._region, safesearch=self._safesearch, max_results=max_results,
                backend=self._backend,
            ) or [])

        rows = await asyncio.to_thread(run)
        return [
            SearchResult(clean(r.get("title")), r.get("href", ""), clean(r.get("body")))
            for r in rows[:max_results]
        ]
