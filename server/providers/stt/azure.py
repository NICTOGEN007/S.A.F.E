"""Azure AI Speech — PLACEHOLDER, not implemented yet.

TODO:
  1. Read AZURE_SPEECH_KEY and a region from options.
  2. POST the WAV to https://<region>.stt.speech.microsoft.com/speech/
     recognition/conversation/cognitiveservices/v1?language=en-US
     with header Ocp-Apim-Subscription-Key.
  3. Return "DisplayText" when RecognitionStatus is "Success", else "".
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class AzureSTT(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def transcribe(self, wav_bytes: bytes) -> str:
        raise NotImplementedError
