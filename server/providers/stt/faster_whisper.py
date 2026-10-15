"""Local Whisper on the VPS's CPU via faster-whisper (pip install faster-whisper).
No cloud, no cost; needs ~1-2 GB RAM for "small.en" and is slower than the
cloud options on a small VPS."""

from __future__ import annotations

import asyncio
import io


class FasterWhisperSTT:
    def __init__(
        self,
        model: str = "small.en",
        device: str = "cpu",
        compute_type: str = "int8",
        language: str = "en",
        max_no_speech_prob: float = 0.8,
    ) -> None:
        from faster_whisper import WhisperModel

        self._model = WhisperModel(model, device=device, compute_type=compute_type)
        self._language = language
        self._max_no_speech_prob = max_no_speech_prob

    def _transcribe_sync(self, wav_bytes: bytes) -> str:
        import soundfile as sf

        samples, _ = sf.read(io.BytesIO(wav_bytes), dtype="float32")
        segments, _ = self._model.transcribe(samples, language=self._language, vad_filter=True)
        return "".join(
            s.text for s in segments if s.no_speech_prob <= self._max_no_speech_prob
        ).strip()

    async def transcribe(self, wav_bytes: bytes) -> str:
        return await asyncio.to_thread(self._transcribe_sync, wav_bytes)
