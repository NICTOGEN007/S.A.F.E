"""Piper — fast local neural TTS on the VPS (https://github.com/rhasspy/piper) — PLACEHOLDER, not implemented yet.

TODO:
  1. pip install piper-tts and download a voice (.onnx + .json); take its path from options.
  2. Load PiperVoice once in __init__.
  3. In synthesize(), write to a wave.Wave_write over io.BytesIO (run it in
     asyncio.to_thread) and return the bytes.
  Last step: remove ``Placeholder`` from the class bases below.
"""

from __future__ import annotations

from core.placeholder import Placeholder


class PiperTTS(Placeholder):
    def __init__(self, http=None, **options) -> None:
        super().__init__()

    async def synthesize(self, text: str) -> bytes | None:
        raise NotImplementedError
