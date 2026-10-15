"""SearXNG (https://docs.searxng.org): a free metasearch engine you host
yourself, e.g. on the VPS with Docker. Enable the JSON format in its
settings.yml (search: formats: [html, json])."""

from __future__ import annotations

import httpx

from server.providers.search.base import SearchResult, clean


class SearxngSearch:
    def __init__(self, http: httpx.AsyncClient, base_url: str = "http://127.0.0.1:8888", language: str = "en") -> None:
        self._http = http
        self._url = base_url.rstrip("/") + "/search"
        self._language = language

    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        response = await self._http.get(
            self._url, params={"q": query, "format": "json", "language": self._language}
        )
        response.raise_for_status()
        return [
            SearchResult(clean(r.get("title")), r.get("url", ""), clean(r.get("content")))
            for r in response.json().get("results", [])[:max_results]
        ]
