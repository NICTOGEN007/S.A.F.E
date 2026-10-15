"""Brave Search API (https://brave.com/search/api/); key in BRAVE_API_KEY."""

from __future__ import annotations

import httpx

from core.config import require_env
from server.providers.search.base import SearchResult, clean


class BraveSearch:
    def __init__(
        self,
        http: httpx.AsyncClient,
        api_key_env: str = "BRAVE_API_KEY",
        country: str | None = None,  # e.g. "IN", "GB"
    ) -> None:
        self._http = http
        self._key = require_env(api_key_env, "Brave Search API key")
        self._country = country

    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        params = {"q": query, "count": max_results}
        if self._country:
            params["country"] = self._country
        response = await self._http.get(
            "https://api.search.brave.com/res/v1/web/search",
            params=params,
            headers={"Accept": "application/json", "X-Subscription-Token": self._key},
        )
        response.raise_for_status()
        results = (response.json().get("web") or {}).get("results", [])
        return [
            SearchResult(clean(r.get("title")), r.get("url", ""), clean(r.get("description")))
            for r in results[:max_results]
        ]
