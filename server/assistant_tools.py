"""Web search and spending tools for the AI (memory tools are in server/memory/tools.py)."""

from __future__ import annotations

import logging

from server.budget import Budget
from server.providers.llm.base import ToolSpec
from server.providers.search.base import SearchProvider
from server.tooling import Tool, ToolError, obj, string

SEARCH_INSTRUCTIONS = """\

Web search:
- Use web_search for anything that may have changed since your training or that \
you aren't sure of: news, weather, sports results, prices, opening hours, recent \
events, or facts you would otherwise guess. Don't search for things you already \
know well or for the user's own memories.
- Answer from the results in one to three spoken sentences. Never read out URLs. \
Name a source only when it matters (e.g. "according to the BBC"). If the results \
don't answer the question, say so."""

SPENDING_INSTRUCTIONS = """\

Spending: if the user asks how much the assistant has cost or how much budget is \
left, use get_spending and say the amounts in dollars and cents."""

log = logging.getLogger(__name__)

MAX_QUERY_CHARS = 400


def build_search_tool(provider: SearchProvider, name: str, max_results: int = 5,
                      budget: Budget | None = None) -> Tool:
    """``name`` is the provider's config name, used to look up its price."""

    async def web_search(args):
        query = " ".join(str(args["query"]).split())[:MAX_QUERY_CHARS]
        if not query:
            raise ToolError("query is empty")
        results = await provider.search(query, max_results)
        if budget:
            try:
                await budget.record_search(name)
            except Exception:
                log.exception("Could not record spending")
        if not results:
            return "No results."
        return "\n\n".join(f"{i}. {r.title}\n{r.url}\n{r.snippet}" for i, r in enumerate(results, 1))

    spec = ToolSpec(
        "web_search",
        "Search the web for current information. Returns titles, links and snippets.",
        obj({"query": string("A short search query, like you'd type into a search engine")}, ["query"]),
    )
    return Tool(spec, web_search)


def build_spending_tool(budget: Budget) -> Tool:
    async def get_spending(args):
        return budget.summary()

    spec = ToolSpec("get_spending", "How much the assistant has spent today and this month, and the limits.", obj({}, []))
    return Tool(spec, get_spending)
