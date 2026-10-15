"""SerpAPI (Google results) — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key from .env with require_env(api_key_env, "SerpAPI key").
  2. GET https://serpapi.com/search.json?engine=google&q=<query>&api_key=<key>&num=<max_results>
  3. Map "organic_results" items to SearchResult(title, link, snippet).
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder
from server.providers.search.base import SearchResult


class SerpApiSearch(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        raise NotImplementedError
