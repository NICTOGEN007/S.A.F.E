"""Offline speech via pyttsx3/espeak (plugins/tts.py)."""

from __future__ import annotations


class Pyttsx3Voice:
    def __init__(self, rate: int = 180, voice_id: str | None = None) -> None:
        self._rate = rate
        self._voice_id = voice_id

    def speak(self, text: str) -> None:
        try:
            from plugins.tts import text_to_speech

            text_to_speech(text, rate=self._rate, voice_id=self._voice_id)
        except Exception as exc:  # pyttsx3/espeak may not be installed
            print(f"[Voice] (offline voice unavailable: {exc}) {text}")
