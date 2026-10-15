"""Speaks a reply sentence by sentence while the AI is still writing it.

Text from the AI model is cut into sentences; each one is turned into speech
and sent to the Pi as a ``reply_chunk`` as soon as it's ready, so the Pi
starts talking after the first sentence instead of after the whole answer.
"""

from __future__ import annotations

import asyncio
import contextlib
import io
import logging
import re
import time
import wave
from typing import Awaitable, Callable

from core import timing
from server.devices import Device
from server.providers.tts.base import TTSProvider

log = logging.getLogger(__name__)

# End of a sentence: . ! ? (or …), optionally followed by closing quotes or
# brackets, then whitespace. "3.5" and "e.g.x" don't match.
_SENTENCE_END = re.compile(r"[.!?…]+[\"'”’)\]]*\s+|\n+")


def pcm_to_wav(pcm: bytes, sample_rate: int) -> bytes:
    """Wrap raw 16-bit mono PCM in a WAV header."""
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sample_rate)
        w.writeframes(pcm)
    return buf.getvalue()



def _short(text: str, limit: int = 40) -> str:
    return repr(text if len(text) <= limit else text[:limit] + "...")


def _seconds(wav: bytes | None) -> str:
    if not wav:
        return "no"
    try:
        with wave.open(io.BytesIO(wav)) as w:
            return f"{w.getnframes() / w.getframerate():.1f}s"
    except (wave.Error, EOFError):
        return f"{len(wav)} bytes"

class SentenceSplitter:
    def __init__(self, min_chars: int = 12, max_chars: int = 250) -> None:
        """``min_chars`` stops splits after short abbreviations like "Dr.";
        ``max_chars`` cuts a long sentence at a comma or space so speech
        isn't held back by run-on text."""
        self._buf = ""
        self._min = min_chars
        self._max = max_chars

    def feed(self, text: str) -> list[str]:
        """Add text; return the sentences now complete."""
        self._buf += text
        out = []
        while True:
            cut = None
            for match in _SENTENCE_END.finditer(self._buf):
                if len(self._buf[:match.start()].strip()) >= self._min:
                    cut = match.end()
                    break
            if cut is None and len(self._buf) > self._max:
                window = self._buf[:self._max]
                space = max(window.rfind(", "), window.rfind("; "))
                cut = space + 2 if space > self._min else (window.rfind(" ") + 1 or self._max)
            if cut is None:
                return out
            sentence, self._buf = self._buf[:cut].strip(), self._buf[cut:]
            if sentence:
                out.append(sentence)

    def flush(self) -> str | None:
        rest, self._buf = self._buf.strip(), ""
        return rest or None


class ReplySpeaker:
    """Collects a streamed reply and sends it to one device as spoken chunks.

    Protocol: zero or more ``{"type": "reply_chunk", "text", "audio"}`` (each
    followed by its WAV when audio is true), then ``{"type": "reply_end",
    "text": <the whole reply>}``."""

    def __init__(
        self,
        device: Device,
        tts: TTSProvider,
        on_synthesized: Callable[[str], Awaitable[None]] | None = None,
        splitter: SentenceSplitter | None = None,
    ) -> None:
        self._device = device
        self._tts = tts
        self._on_synthesized = on_synthesized
        self._splitter = splitter or SentenceSplitter()
        self._queue: asyncio.Queue[str | None] = asyncio.Queue()
        self._worker = asyncio.create_task(self._speak_queue())
        self._text: list[str] = []

    async def feed(self, text: str) -> None:
        self._text.append(text)
        for sentence in self._splitter.feed(text):
            timing.mark("server", f"sentence ready for speech: {sentence!r}", "first_sentence")
            self._queue.put_nowait(sentence)

    async def finish(self) -> None:
        """Speak whatever is left, then tell the Pi the reply is complete."""
        rest = self._splitter.flush()
        if rest:
            timing.mark("server", f"last sentence ready for speech: {rest!r}", "first_sentence")
            self._queue.put_nowait(rest)
        self._queue.put_nowait(None)
        await self._worker
        await self._device.send_json({"type": "reply_end", "text": "".join(self._text).strip()})

    async def cancel(self) -> None:
        self._worker.cancel()
        with contextlib.suppress(asyncio.CancelledError):
            await self._worker

    async def _speak_queue(self) -> None:
        while (sentence := await self._queue.get()) is not None:
            try:
                started = time.monotonic()
                audio = await self._tts.synthesize(sentence)
                took = time.monotonic() - started
                log.debug("Synthesized in %.2fs: %r", took, sentence)
                timing.mark("server", f"text-to-speech took {took:.2f}s for {_seconds(audio)} of audio: "
                                      f"{_short(sentence)}", "first_tts_done")
            except Exception:
                log.exception("Text-to-speech failed")
                audio = None
            if audio and self._on_synthesized:
                await self._on_synthesized(sentence)
            await self._device.send_spoken("reply_chunk", sentence, audio)
            timing.mark("server", f"sent to the client: {_short(sentence)}", "first_audio_sent")
