"""Tavily (https://tavily.com): search built for AI assistants. Free tier of
1,000 searches a month; key in TAVILY_API_KEY."""

from __future__ import annotations

import httpx

from core.config import require_env
from server.providers.search.base import SearchResult, clean


class TavilySearch:
    def __init__(
        self,
        http: httpx.AsyncClient,
        api_key_env: str = "TAVILY_API_KEY",
        search_depth: str = "basic",  # "advanced" costs 2 credits per search
        topic: str = "general",  # or "news"
    ) -> None:
        self._http = http
        self._key = require_env(api_key_env, "Tavily API key")
        self._depth = search_depth
        self._topic = topic

    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        response = await self._http.post(
            "https://api.tavily.com/search",
            headers={"Authorization": f"Bearer {self._key}"},
            json={"query": query, "max_results": max_results, "search_depth": self._depth, "topic": self._topic},
        )
        response.raise_for_status()
        return [
            SearchResult(clean(r.get("title")), r.get("url", ""), clean(r.get("content")))
            for r in response.json().get("results", [])[:max_results]
        ]
