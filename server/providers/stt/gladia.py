"""Gladia (https://www.gladia.io) — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key: require_env("GLADIA_API_KEY", ...).
  2. Upload the WAV to https://api.gladia.io/v2/upload, start a job with
     POST /v2/pre-recorded {"audio_url": ...}.
  3. Poll the job's result_url; return the full transcript text.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class GladiaSTT(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def transcribe(self, wav_bytes: bytes) -> str:
        raise NotImplementedError
