"""Text-to-speech helpers using pyttsx3 (offline)."""

import pyttsx3


def text_to_speech(text: str, rate: int = 180, voice_id: str | None = None) -> None:
    """Speak ``text`` aloud using the system's offline TTS engine."""
    engine = pyttsx3.init()
    engine.setProperty("rate", rate)

    if voice_id is not None:
        engine.setProperty("voice", voice_id)

    engine.say(text)
    engine.runAndWait()


def list_voices() -> list[dict]:
    """Return available voices with their ids and names."""
    engine = pyttsx3.init()
    return [
        {
            "id": voice.id,
            "name": voice.name,
            "languages": getattr(voice, "languages", []),
            "gender": getattr(voice, "gender", None),
        }
        for voice in engine.getProperty("voices")
    ]
