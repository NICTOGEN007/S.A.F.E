"""Google's free web speech API via the SpeechRecognition package — the same
backend as ``transcribe_continuously`` in plugins/sst.py. No key needed, but
it is unofficial and rate-limited: fine for personal use, not guaranteed."""

from __future__ import annotations

import asyncio
import io


class GoogleWebSTT:
    def __init__(self, language: str = "en-US") -> None:
        import speech_recognition  # imported here so a missing package fails at startup

        self._sr = speech_recognition
        self._language = language

    def _transcribe_sync(self, wav_bytes: bytes) -> str:
        sr = self._sr
        recognizer = sr.Recognizer()
        with sr.AudioFile(io.BytesIO(wav_bytes)) as source:
            audio = recognizer.record(source)
        try:
            return recognizer.recognize_google(audio, language=self._language).strip()
        except sr.UnknownValueError:
            return ""

    async def transcribe(self, wav_bytes: bytes) -> str:
        return await asyncio.to_thread(self._transcribe_sync, wav_bytes)
