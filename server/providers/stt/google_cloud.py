"""Google Cloud Speech-to-Text — PLACEHOLDER, not implemented yet.

TODO:
  1. pip install google-cloud-speech; authenticate with a service account
     (GOOGLE_APPLICATION_CREDENTIALS).
  2. Call SpeechAsyncClient().recognize() with LINEAR16, 16000 Hz, en-US.
  3. Join results[*].alternatives[0].transcript.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class GoogleCloudSTT(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def transcribe(self, wav_bytes: bytes) -> str:
        raise NotImplementedError
