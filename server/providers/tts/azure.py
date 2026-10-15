"""Azure AI Speech text-to-speech — PLACEHOLDER, not implemented yet.

TODO:
  1. Read AZURE_SPEECH_KEY and a region from options.
  2. POST SSML to https://<region>.tts.speech.microsoft.com/cognitiveservices/v1
     with X-Microsoft-OutputFormat: riff-16khz-16bit-mono-pcm.
  3. Return the response bytes (already WAV).
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class AzureTTS(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def synthesize(self, text: str) -> bytes | None:
        raise NotImplementedError
