"""No server-side speech: send text only and let the Pi speak it offline."""

from __future__ import annotations


class NoTTS:
    async def synthesize(self, text: str) -> bytes | None:
        return None
