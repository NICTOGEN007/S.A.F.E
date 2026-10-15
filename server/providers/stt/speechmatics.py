"""Speechmatics (https://www.speechmatics.com) — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key: require_env("SPEECHMATICS_API_KEY", ...).
  2. POST a batch job (multipart: data_file + config JSON) to
     https://asr.api.speechmatics.com/v2/jobs.
  3. Poll the job, then GET /v2/jobs/{id}/transcript?format=txt.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class SpeechmaticsSTT(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def transcribe(self, wav_bytes: bytes) -> str:
        raise NotImplementedError
