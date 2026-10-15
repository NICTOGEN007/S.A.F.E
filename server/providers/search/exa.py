"""Exa (https://exa.ai) — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key from .env with require_env(api_key_env, "Exa API key").
  2. POST https://api.exa.ai/search with header "x-api-key" and JSON
     {"query": ..., "numResults": max_results, "contents": {"text": {"maxCharacters": 500}}}
  3. Map "results" items to SearchResult(title, url, text).
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder
from server.providers.search.base import SearchResult


class ExaSearch(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def search(self, query: str, max_results: int) -> list[SearchResult]:
        raise NotImplementedError
