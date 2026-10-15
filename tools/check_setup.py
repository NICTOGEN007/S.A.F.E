"""Phase 0 check: verify every API key works before running the server.

    python -m tools.check_setup

Checks, in order: settings, Claude, text-to-speech, speech-to-text (by
transcribing the speech it just synthesized), and Telegram (sends a test
message if TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID are set).
"""

from __future__ import annotations

import asyncio
import logging
import sys

import httpx

from server.agent import ERROR_REPLY, Agent
from server.config import ConfigError, load_settings
from server.stt import build_stt
from server.tts import build_tts

TEST_PHRASE = "Hello, this is a setup test."


def report(name: str, ok: bool, detail: str = "") -> bool:
    print(f"  [{'OK' if ok else 'FAIL'}] {name}{': ' + detail if detail else ''}")
    return ok


async def main() -> int:
    logging.basicConfig(level=logging.WARNING)
    print("Checking setup...")
    try:
        settings = load_settings()
    except ConfigError as exc:
        report("settings", False, str(exc))
        return 1
    report("settings", True, f"model={settings.claude_model}, stt={settings.stt_provider}, tz={settings.timezone}")

    all_ok = True
    async with httpx.AsyncClient(timeout=30) as http:
        agent = Agent(settings)
        reply = await agent.reply(agent.new_conversation(), "Say 'setup works' and nothing else.")
        all_ok &= report("Claude", reply != ERROR_REPLY, reply)

        audio = None
        try:
            audio = await build_tts(settings, http).synthesize(TEST_PHRASE)
            all_ok &= report("text-to-speech", True, f"{len(audio)} bytes of WAV")
        except httpx.HTTPError as exc:
            all_ok &= report("text-to-speech", False, str(exc))

        if audio:
            try:
                heard = await build_stt(settings, http).transcribe(audio)
                all_ok &= report("speech-to-text", bool(heard), repr(heard))
            except httpx.HTTPError as exc:
                all_ok &= report("speech-to-text", False, str(exc))

        if settings.telegram_bot_token and settings.telegram_chat_id:
            try:
                response = await http.post(
                    f"https://api.telegram.org/bot{settings.telegram_bot_token}/sendMessage",
                    json={"chat_id": settings.telegram_chat_id, "text": "S.E.C.U.R.E setup check: Telegram works."},
                )
                all_ok &= report("Telegram", response.is_success, f"HTTP {response.status_code}")
            except httpx.HTTPError as exc:
                all_ok &= report("Telegram", False, type(exc).__name__)
        else:
            print("  [SKIP] Telegram: set TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID (needed in Phase 2)")

    print("All checks passed." if all_ok else "Some checks failed.")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
