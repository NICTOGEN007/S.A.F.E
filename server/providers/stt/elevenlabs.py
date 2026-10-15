"""ElevenLabs Scribe — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key: require_env("ELEVENLABS_API_KEY", ...).
  2. POST multipart (file + model_id) to https://api.elevenlabs.io/v1/speech-to-text
     with header xi-api-key.
  3. Return the "text" field.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class ElevenLabsSTT(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def transcribe(self, wav_bytes: bytes) -> str:
        raise NotImplementedError
