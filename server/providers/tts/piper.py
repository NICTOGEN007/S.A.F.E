"""Piper: free neural text-to-speech that runs on the VPS's CPU
(https://github.com/OHF-Voice/piper1-gpl). No API key, no per-use cost.

Needs ``pip install piper-tts`` (in server/requirements.txt). The voice is
downloaded on first start into ``voices_dir`` (about 60 MB for a "medium"
voice). Hear the voices at https://rhasspy.github.io/piper-samples/
"""

from __future__ import annotations

import asyncio
import io
import logging
import threading
import wave
from pathlib import Path

from core.registry import ConfigError

log = logging.getLogger(__name__)


class PiperTTS:
    def __init__(
        self,
        voice: str = "en_US-lessac-medium",
        voices_dir: str = "data/voices",
        auto_download: bool = True,
        speed: float = 1.0,
        volume: float = 1.0,
        speaker_id: int | None = None,
    ) -> None:
        """``voice`` is a voice name such as "en_GB-alan-medium", or a path to
        a .onnx file (its .onnx.json must sit next to it). ``speed`` above 1
        talks faster."""
        from piper import PiperVoice, SynthesisConfig  # only needed when selected

        if speed <= 0:
            raise ConfigError("[tts.piper] speed must be more than 0")
        model = Path(voice) if voice.endswith(".onnx") else Path(voices_dir) / f"{voice}.onnx"
        if not model.exists() or not model.with_name(model.name + ".json").exists():
            if voice.endswith(".onnx") or not auto_download:
                raise ConfigError(
                    f"Piper voice {model} (and its .onnx.json) not found. Download it with: "
                    f"python -m piper.download_voices {model.stem} --download-dir {model.parent}"
                )
            from piper.download_voices import download_voice

            log.info("Downloading Piper voice %s to %s (one time)...", voice, voices_dir)
            model.parent.mkdir(parents=True, exist_ok=True)
            try:
                download_voice(voice, model.parent)
            except Exception as exc:
                raise ConfigError(f"Could not download Piper voice {voice!r}: {exc}") from exc

        self._voice = PiperVoice.load(model)
        self._config = SynthesisConfig(speaker_id=speaker_id, length_scale=1.0 / speed, volume=volume)
        # One synthesis at a time: it already uses the CPU's cores.
        self._lock = threading.Lock()

    def _synthesize(self, text: str) -> bytes:
        buf = io.BytesIO()
        with self._lock, wave.open(buf, "wb") as wav:
            self._voice.synthesize_wav(text, wav, syn_config=self._config)
        return buf.getvalue()

    async def synthesize(self, text: str) -> bytes | None:
        if not text.strip():
            return None
        return await asyncio.to_thread(self._synthesize, text)
