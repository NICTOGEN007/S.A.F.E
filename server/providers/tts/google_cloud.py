"""Google Cloud Text-to-Speech — PLACEHOLDER, not implemented yet.

TODO:
  1. pip install google-cloud-texttospeech; authenticate with a service account.
  2. Call TextToSpeechAsyncClient().synthesize_speech() with audio_encoding=LINEAR16.
  3. LINEAR16 output already includes a WAV header: return audio_content.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class GoogleCloudTTS(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def synthesize(self, text: str) -> bytes | None:
        raise NotImplementedError
