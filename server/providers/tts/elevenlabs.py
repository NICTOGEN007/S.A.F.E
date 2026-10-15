"""ElevenLabs text-to-speech — PLACEHOLDER, not implemented yet.

TODO:
  1. Read the key: require_env("ELEVENLABS_API_KEY", ...); take voice_id from options.
  2. POST {"text": ..., "model_id": ...} to
     https://api.elevenlabs.io/v1/text-to-speech/{voice_id}?output_format=pcm_16000
     with header xi-api-key.
  3. The response is raw PCM: wrap it in a WAV header (soundfile or the wave module).
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class ElevenLabsTTS(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def synthesize(self, text: str) -> bytes | None:
        raise NotImplementedError
