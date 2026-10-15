"""Google Gemini — PLACEHOLDER, not implemented yet.

TODO:
  1. pip install google-genai   (or call the REST API with ``http``)
  2. In __init__, read the key: require_env(api_key_env, "Gemini API key")
  3. In generate(), map messages: role "assistant" -> "model"; pass ``system``
     as the system instruction; return LLMReply(text), or
     LLMReply("", refused=True) when the response is blocked for safety.
  3b. For memory: pass ``tools`` as function declarations; when the model
     returns function calls, await run_tool(name, args) for each, send the
     results back, and repeat until it answers in text (see claude.py).
  4. Remove ``Placeholder`` from the class bases below.

Tip: Gemini also offers an OpenAI-compatible endpoint, so you can use it today
with provider = "openai_compatible" and
base_url = "https://generativelanguage.googleapis.com/v1beta/openai".
"""

from __future__ import annotations

from core.placeholder import Placeholder
from server.providers.llm.base import LLMReply


class GeminiLLM(Placeholder):
    def __init__(self, http=None, model: str = "gemini-2.5-flash", api_key_env: str = "GEMINI_API_KEY", **options) -> None:
        super().__init__()

    async def generate(self, system: str, messages: list[dict], tools=(), run_tool=None) -> LLMReply:
        raise NotImplementedError
