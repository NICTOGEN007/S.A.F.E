"""Check that the providers chosen in secure.config work, before running the server.

    python -m tools.check_setup              # check everything
    python -m tools.check_setup --notify     # also send a test notification

Checks, in order: settings, the AI model, text-to-speech, speech-to-text (by
transcribing the speech it just synthesized), and optionally notifications.
"""

from __future__ import annotations

import argparse
import asyncio
import logging
import sys

import httpx

from core.config import load_config, provider_choice
from core.registry import ConfigError
from server.agent import ERROR_REPLY, Agent
from server.components import build_llm, build_notifier, build_stt, build_tts
from server.settings import ServerSettings

TEST_PHRASE = "Hello, this is a setup test."


def report(name: str, ok: bool, detail: str = "") -> bool:
    print(f"  [{'OK' if ok else 'FAIL'}] {name}{': ' + detail if detail else ''}")
    return ok


async def check(send_notification: bool) -> bool:
    try:
        config = load_config()
        settings = ServerSettings.from_config(config)
    except ConfigError as exc:
        return report("settings", False, str(exc))
    names = {part: provider_choice(config, part, "?")[0] for part in ("llm", "stt", "tts", "notify")}
    report("settings", True, ", ".join(f"{k}={v}" for k, v in names.items()) + f", tz={settings.timezone}")

    all_ok = True
    async with httpx.AsyncClient(timeout=60) as http:
        try:
            agent = Agent(build_llm(config, http), settings)  # no memory: nothing is saved
            reply = await agent.reply("Say 'setup works' and nothing else.")
            all_ok &= report(f"AI model ({names['llm']})", reply != ERROR_REPLY, reply)
        except ConfigError as exc:
            all_ok &= report(f"AI model ({names['llm']})", False, str(exc))

        audio = None
        try:
            audio = await build_tts(config, http).synthesize(TEST_PHRASE)
            detail = f"{len(audio)} bytes of WAV" if audio else "text only (Pi speaks it offline)"
            all_ok &= report(f"text-to-speech ({names['tts']})", True, detail)
        except (ConfigError, httpx.HTTPError) as exc:
            all_ok &= report(f"text-to-speech ({names['tts']})", False, str(exc))

        if audio:
            try:
                heard = await build_stt(config, http).transcribe(audio)
                all_ok &= report(f"speech-to-text ({names['stt']})", bool(heard), repr(heard))
            except (ConfigError, httpx.HTTPError) as exc:
                all_ok &= report(f"speech-to-text ({names['stt']})", False, str(exc))
        else:
            print(f"  [SKIP] speech-to-text ({names['stt']}): needs audio from text-to-speech to test")

        if send_notification:
            try:
                await build_notifier(config, http).send("S.E.C.U.R.E setup check: notifications work.")
                all_ok &= report(f"notify ({names['notify']})", True, "test message sent")
            except Exception as exc:
                all_ok &= report(f"notify ({names['notify']})", False, str(exc))
    return all_ok


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--notify", action="store_true", help="also send a test notification")
    args = parser.parse_args()
    logging.basicConfig(level=logging.WARNING)
    print("Checking setup...")
    ok = asyncio.run(check(args.notify))
    print("All checks passed." if ok else "Some checks failed.")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
