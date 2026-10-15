"""Check that the providers chosen in secure.config work, before running the server.

    python -m tools.check_setup              # check everything
    python -m tools.check_setup --notify     # also send a test notification
    python -m tools.check_setup --search     # also ask the AI a question that needs a web search

Checks, in order: settings and prices, the AI model, web search, text-to-speech,
speech-to-text (by transcribing the speech it just synthesized), and optionally
notifications.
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
from server.assistant_tools import SEARCH_INSTRUCTIONS
from server.components import BUILTIN_SEARCH, NO_SEARCH, build_llm, build_notifier, build_search, build_stt, build_tts
from server.settings import ServerSettings

TEST_PHRASE = "Hello, this is a setup test."


def report(name: str, ok: bool, detail: str = "") -> bool:
    print(f"  [{'OK' if ok else 'FAIL'}] {name}{': ' + detail if detail else ''}")
    return ok


def missing_prices(config: dict, settings: ServerSettings, names: dict[str, str]) -> list[str]:
    prices = settings.prices
    model = provider_choice(config, "llm", "claude")[1].get("model", "")
    missing = [] if not model or prices.model_rates(model) else [f"model {model}"]
    for part, table in (("stt", prices.stt), ("tts", prices.tts), ("search", prices.search)):
        if names[part] != NO_SEARCH and names[part] not in table:
            missing.append(f"{part} {names[part]}")
    return missing


async def check(send_notification: bool, ask_search: bool) -> bool:
    try:
        config = load_config()
        settings = ServerSettings.from_config(config)
    except ConfigError as exc:
        return report("settings", False, str(exc))
    names = {part: provider_choice(config, part, NO_SEARCH if part == "search" else "?")[0]
             for part in ("llm", "stt", "tts", "notify", "search")}
    report("settings", True, ", ".join(f"{k}={v}" for k, v in names.items()) + f", tz={settings.timezone}")
    if settings.budget_enabled:
        missing = missing_prices(config, settings, names)
        limits = f"{settings.daily_usd:.2f} USD/day, {settings.monthly_usd:.2f} USD/month (0 = no limit)"
        if missing:
            print(f"  [WARN] budget: {limits}; no price set for {', '.join(missing)}, so it won't be counted")
        else:
            report("budget", True, limits)
    else:
        print("  [INFO] budget: spending caps are off")

    all_ok = True
    async with httpx.AsyncClient(timeout=60) as http:
        try:
            agent = Agent(build_llm(config, http), settings)  # no memory: nothing is saved
            reply = await agent.reply("Say 'setup works' and nothing else.")
            all_ok &= report(f"AI model ({names['llm']})", reply != ERROR_REPLY, reply)
        except ConfigError as exc:
            all_ok &= report(f"AI model ({names['llm']})", False, str(exc))

        search_name = names["search"]
        if search_name == BUILTIN_SEARCH:
            if ask_search:
                try:
                    agent = Agent(build_llm(config, http), settings, instructions=SEARCH_INSTRUCTIONS)
                    reply = await agent.reply("Search the web: what is one top news headline today?")
                    all_ok &= report("web search (builtin)", reply != ERROR_REPLY, reply)
                except ConfigError as exc:
                    all_ok &= report("web search (builtin)", False, str(exc))
            else:
                print("  [SKIP] web search (builtin): add --search to test it (costs about 3 cents)")
        elif search_name != NO_SEARCH:
            try:
                results = await build_search(config, http).search("weather in London", 3)
                detail = f"{len(results)} results, first: {results[0].title!r}" if results else "no results"
                all_ok &= report(f"web search ({search_name})", bool(results), detail)
            except Exception as exc:
                all_ok &= report(f"web search ({search_name})", False, str(exc))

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
    parser.add_argument("--search", action="store_true", help="also test the AI's built-in web search")
    args = parser.parse_args()
    logging.basicConfig(level=logging.WARNING)
    print("Checking setup...")
    ok = asyncio.run(check(args.notify, args.search))
    print("All checks passed." if ok else "Some checks failed.")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
