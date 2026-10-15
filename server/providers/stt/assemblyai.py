"""AssemblyAI (https://www.assemblyai.com) — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key: require_env("ASSEMBLYAI_API_KEY", ...).
  2. POST the WAV to https://api.assemblyai.com/v2/upload, then create a
     transcript with POST /v2/transcript {"audio_url": ...}.
  3. Poll GET /v2/transcript/{id} until status is "completed"; return "text".
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class AssemblyAISTT(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def transcribe(self, wav_bytes: bytes) -> str:
        raise NotImplementedError
