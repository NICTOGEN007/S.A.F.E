"""Try one part of the assistant on its own, without starting the server.

Server parts (they run on this machine, using secure.config and .env):

    python -m tools.debug llm "what's the capital of Australia?"   # the AI model
    python -m tools.debug llm                      # chat, keeping the conversation
    python -m tools.debug tts "Hello there"        # text-to-speech: save and play it
    python -m tools.debug stt question.wav         # speech-to-text on a WAV file
    python -m tools.debug stt                      # speech-to-text: talk into the mic
    python -m tools.debug stt --say "turn it up"   # text-to-speech -> speech-to-text round trip
    python -m tools.debug search "weather in London"
    python -m tools.debug notify "test message"

Client parts (the Pi, or this machine when it plays the Pi's role):

    python -m tools.debug mic                      # record one command, play it back
    python -m tools.debug speaker                  # play the cues and a test sentence
    python -m tools.debug wake                     # print each time the wake word is heard

Options for every command:

    --provider NAME    use another provider just this once, e.g. --provider groq
    --set KEY=VALUE    change one of its options, e.g. --set model=llama3.1:8b
    -v                 show detailed logs (requests, retries, tool calls)

Audio is saved in data/debug/ so you can listen to exactly what was produced
or recorded. To test the whole chain through the server, use tools.text_client.
"""

from __future__ import annotations

import argparse
import asyncio
import dataclasses
import json
import logging
import os
import sys
import tempfile
import time
import traceback
import wave
from pathlib import Path
from typing import Any

import httpx

from core.config import load_config, provider_choice, section
from core.registry import ConfigError

try:
    import tomllib
except ModuleNotFoundError:  # Python < 3.11
    import tomli as tomllib  # type: ignore[no-redef]

OUT_DIR = Path("data/debug")

# Which config section each command tests, and its default provider.
PARTS = {
    "llm": ("llm", "ollama"),
    "tts": ("tts", "piper"),
    "stt": ("stt", "deepgram"),
    "search": ("search", "none"),
    "notify": ("notify", "console"),
    "mic": ("client.recorder", "silero_vad"),
    "speaker": ("client.player", "sounddevice"),
    "wake": ("client.wake_word", "custom_cnn"),
}


class Clock:
    def __init__(self) -> None:
        self.started = time.monotonic()

    def __call__(self) -> float:
        return time.monotonic() - self.started

    def stamp(self) -> str:
        return f"[{self():5.2f}s]"


def parse_value(text: str) -> Any:
    """--set values are read as TOML (numbers, true/false, "strings"); anything
    that isn't valid TOML is taken as plain text."""
    try:
        return tomllib.loads(f"v = {text}")["v"]
    except tomllib.TOMLDecodeError:
        return text


def apply_overrides(config: dict, dotted: str, default: str, provider: str | None, sets: list[str]) -> str:
    """Change the provider and options for this run only (the file isn't touched)."""
    table = config
    for key in dotted.split("."):
        table = table.setdefault(key, {})
    if provider:
        table["provider"] = provider
    name = str(table.get("provider", default))
    if sets:
        options = table.setdefault("options" if ":" in name and name not in table else name, {})
        for item in sets:
            key, sep, value = item.partition("=")
            if not sep or not key.strip():
                raise ConfigError(f"--set needs KEY=VALUE, got {item!r}")
            options[key.strip()] = parse_value(value.strip())
    return name


def describe(config: dict, dotted: str, default: str) -> str:
    name, options = provider_choice(config, dotted, default)
    shown = {k: v for k, v in options.items() if "key" not in k.lower() and "token" not in k.lower()}
    return f"{name} {json.dumps(shown)}" if shown else name


def wav_info(wav: bytes) -> str:
    import io

    try:
        with wave.open(io.BytesIO(wav)) as w:
            seconds = w.getnframes() / w.getframerate()
            return f"{seconds:.1f}s, {w.getframerate()} Hz, {w.getnchannels()} channel(s), {8 * w.getsampwidth()}-bit"
    except (wave.Error, EOFError) as exc:
        return f"{len(wav)} bytes, but not a readable WAV ({exc})"


def save(name: str, data: bytes) -> Path:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    path = OUT_DIR / name
    path.write_bytes(data)
    return path


def play(config: dict, wav: bytes) -> None:
    """Play through the client's speaker provider, if this machine has one."""
    from pi_client.providers import PLAYER

    try:
        name, options = provider_choice(config, "client.player", "sounddevice")
        PLAYER.create(name, options).play_wav(wav)
    except Exception as exc:  # no sound card, sounddevice not installed...
        print(f"  (couldn't play it here: {exc}; open the saved file instead)")


def server_settings(config: dict):
    from server.settings import ServerSettings

    # The device token isn't used when trying a part on its own.
    os.environ[section(config, "server").get("token_env", "ASSISTANT_TOKEN")] = "debug-" + "x" * 32
    return ServerSettings.from_config(config)


# ---------------------------------------------------------------- AI model


class TracedLLM:
    """Wraps the AI provider to show what goes in and out: tool calls, timing,
    tokens. Keeps the provider's ability (or not) to stream."""

    def __init__(self, inner, clock: Clock, show_prompt: bool) -> None:
        self.inner = inner
        self.clock = clock
        self.show_prompt = show_prompt
        self.replies: list = []
        self.error: Exception | None = None
        self.first_text: float | None = None
        self.mid_line = False
        if "on_text" not in __import__("inspect").signature(inner.generate).parameters:
            self.generate = self._generate_whole

    def newline(self) -> None:
        if self.mid_line:
            print()
            self.mid_line = False

    async def generate(self, system, messages, tools=(), run_tool=None, on_text=None):
        return await self._run(system, messages, tools, run_tool, on_text)

    async def _generate_whole(self, system, messages, tools=(), run_tool=None):
        return await self._run(system, messages, tools, run_tool, None)

    async def _run(self, system, messages, tools, run_tool, on_text):
        if self.show_prompt:
            print("----- system prompt -----")
            print(system)
            print("----- messages -----")
            for m in messages:
                print(f"{m['role']}: {m['content']}")
            print(f"----- tools: {', '.join(t.name for t in tools) or 'none'} -----")

        async def traced_tool(name, args):
            self.newline()
            print(f"  {self.clock.stamp()} tool call  {name} {json.dumps(args, ensure_ascii=False)}")
            result = await run_tool(name, args)
            text = result.text if len(result.text) <= 300 else result.text[:300] + "..."
            print(f"  {self.clock.stamp()} tool {'ERROR' if result.is_error else 'result'} {text}")
            return result

        async def traced_text(piece: str):
            if self.first_text is None:
                self.first_text = self.clock()
            if not self.mid_line:
                print(f"  {self.clock.stamp()} assistant: ", end="")
                self.mid_line = True
            print(piece, end="", flush=True)
            await on_text(piece)

        kwargs = {"tools": tools, "run_tool": traced_tool if run_tool else None}
        if on_text is not None:
            kwargs["on_text"] = traced_text
        try:
            result = await self.inner.generate(system, messages, **kwargs)
        except Exception as exc:
            self.newline()
            self.error = exc
            raise
        self.newline()
        self.replies.append(result)
        return result


async def cmd_llm(args, config: dict, http: httpx.AsyncClient) -> bool:
    from server.agent import ERROR_REPLY, FALLBACK_REPLY, Agent
    from server.app import build_agent
    from server.components import Components, build_llm, build_search
    from server.settings import build_budget, build_memory

    settings = server_settings(config)
    clock = Clock()
    traced = TracedLLM(build_llm(config, http), clock, args.show_prompt)
    if args.no_tools:
        agent = Agent(traced, settings)
        setup = "no tools, no memory"
    else:
        if not args.real_memory:  # deleted when this command ends
            scratch = tempfile.TemporaryDirectory(prefix="secure-debug-")
            settings = dataclasses.replace(settings, memory_dir=scratch.name)
        names = {"search": provider_choice(config, "search", "none")[0]}
        components = Components(llm=traced, stt=None, tts=None, notifier=None,  # type: ignore[arg-type]
                                search=build_search(config, http), names=names,
                                search_max_results=int(section(config, "search").get("max_results", 5)))
        budget = build_budget(settings)
        agent = build_agent(components, settings, build_memory(settings), budget)
        memory = settings.memory_dir if args.real_memory else "a scratch copy (nothing is saved; --real-memory to use yours)"
        setup = f"memory: {memory}; search: {names['search']}"
    print(f"AI model: {describe(config, 'llm', 'ollama')}")
    print(f"  {setup}")

    async def ask(text: str) -> bool:
        clock.started = time.monotonic()
        traced.replies.clear()
        traced.first_text = None
        traced.error = None

        async def ignore(_piece: str) -> None:
            pass

        answer = await agent.reply(text, on_text=ignore)
        if traced.first_text is None:  # the provider didn't stream
            print(f"  {clock.stamp()} assistant: {answer}")
        usage = [u for r in traced.replies for u in r.usage]
        tokens = f"{sum(u.input_tokens for u in usage)} in / {sum(u.output_tokens for u in usage)} out tokens"
        cost = ""
        if settings.prices and usage:
            costs = [settings.prices.llm_cost(u) for u in usage]
            if None not in costs:
                cost = f", about ${sum(costs):.4f}"
        first = f"first words after {traced.first_text:.2f}s, " if traced.first_text is not None else ""
        print(f"  ({first}{clock():.2f}s in total; {len(usage)} request(s), {tokens}{cost})")
        if traced.error is not None:
            print(f"  error: {type(traced.error).__name__}: {traced.error}")
            if isinstance(traced.error, httpx.ConnectError):
                print("  Can't reach the AI model. For Ollama: is it running? (systemctl status ollama)")
            if not args.verbose:
                print("  Run again with -v for the full error.")
            return False
        if answer.endswith((ERROR_REPLY, FALLBACK_REPLY)):
            print("  The AI model gave no usable answer or declined. Run again with -v to see more.")
            return False
        return True

    if args.text:
        return await ask(" ".join(args.text))
    print("Type a message (Ctrl+D to quit). The conversation is kept between messages.")
    ok = True
    while True:
        try:
            line = await asyncio.to_thread(input, "you> ")
        except EOFError:
            print()
            return ok
        if line.strip():
            ok = await ask(line.strip()) and ok


# ---------------------------------------------------------------- text-to-speech


async def cmd_tts(args, config: dict, http: httpx.AsyncClient) -> bool:
    from server.components import build_tts

    print(f"Text-to-speech: {describe(config, 'tts', 'piper')}")
    clock = Clock()
    tts = build_tts(config, http)
    print(f"  loaded in {clock():.2f}s")
    texts = [" ".join(args.text)] if args.text else None
    if texts is None:
        print("Type a sentence to hear it (Ctrl+D to quit).")
    n = 0
    while True:
        if texts is not None:
            if n == len(texts):
                return True
            text = texts[n]
        else:
            try:
                text = (await asyncio.to_thread(input, "say> ")).strip()
            except EOFError:
                print()
                return True
            if not text:
                continue
        n += 1
        clock = Clock()
        audio = await tts.synthesize(text)
        took = clock()
        if not audio:
            print(f"  No audio ({took:.2f}s): this provider leaves speaking to the Pi's offline voice.")
            continue
        path = save(f"tts-{n}.wav" if texts is None else "tts.wav", audio)
        print(f"  made {wav_info(audio)} of speech in {took:.2f}s -> {path}")
        if not args.no_play:
            await asyncio.to_thread(play, config, audio)


# ---------------------------------------------------------------- speech-to-text


def read_pcm(wav: bytes) -> tuple[bytes, int]:
    import io

    with wave.open(io.BytesIO(wav)) as w:
        if w.getnchannels() != 1 or w.getsampwidth() != 2:
            raise ConfigError("--stream needs a mono 16-bit WAV (the Pi records 16 kHz mono 16-bit)")
        return w.readframes(w.getnframes()), w.getframerate()


async def stream_file(stt, wav: bytes) -> str:
    """Feed a WAV file to transcribe_stream at real-time speed, like the Pi does."""
    pcm, rate = read_pcm(wav)
    step = rate // 10 * 2  # 100 ms

    async def chunks():
        for i in range(0, len(pcm), step):
            yield pcm[i:i + step]
            await asyncio.sleep(0.1)

    return await stt.transcribe_stream(chunks(), rate)


async def record_from_mic(config: dict, stt, live: bool) -> tuple[bytes | None, str | None, float]:
    """Record one command with the client's recorder. With ``live``, the audio
    goes to transcribe_stream while you talk. Returns (wav, live text, seconds
    from the end of speech to the transcript)."""
    import inspect

    from pi_client.providers import RECORDER

    name, options = provider_choice(config, "client.recorder", "silero_vad")
    recorder = RECORDER.create(name, options)
    print(f"Recorder: {name}. Say something now...")
    if not live:
        wav = await asyncio.to_thread(recorder.record)
        return wav, None, 0.0
    if "on_audio" not in inspect.signature(recorder.record).parameters:
        raise ConfigError(f"the {name} recorder can't stream; use silero_vad, or leave out --stream")

    loop = asyncio.get_running_loop()
    queue: asyncio.Queue[bytes | None] = asyncio.Queue()

    def on_audio(pcm: bytes) -> None:
        loop.call_soon_threadsafe(queue.put_nowait, pcm)

    async def chunks():
        while (chunk := await queue.get()) is not None:
            yield chunk

    speech_ended = 0.0

    async def record():
        nonlocal speech_ended
        try:
            return await asyncio.to_thread(recorder.record, on_audio)
        finally:
            speech_ended = time.monotonic()
            queue.put_nowait(None)

    recording = asyncio.create_task(record())
    text = await stt.transcribe_stream(chunks(), getattr(recorder, "sample_rate", 16000))
    wav = await recording
    return wav, text, time.monotonic() - speech_ended


async def cmd_stt(args, config: dict, http: httpx.AsyncClient) -> bool:
    from server.components import build_stt, build_tts

    print(f"Speech-to-text: {describe(config, 'stt', 'deepgram')}")
    stt = build_stt(config, http)
    can_stream = hasattr(stt, "transcribe_stream")
    if args.stream and not can_stream:
        print("  This provider has no live mode (transcribe_stream), so the server sends it the whole recording.")
        return False

    if args.say:
        print(f"Text-to-speech ({describe(config, 'tts', 'piper')}) says: {args.say!r}")
        wav = await build_tts(config, http).synthesize(args.say)
        if not wav:
            print("  This text-to-speech provider returns no audio; record yourself instead.")
            return False
        print(f"  saved -> {save('stt-input.wav', wav)}")
    elif args.wav:
        wav = Path(args.wav).read_bytes()
    else:
        wav, text, after = await record_from_mic(config, stt, args.stream)
        if not wav:
            print("  Nothing was heard (check the mic with: python -m tools.debug mic).")
            return False
        print(f"  recorded {wav_info(wav)} -> {save('stt-input.wav', wav)}")
        if args.stream:
            print(f"  heard (live): {text!r}, ready {after:.2f}s after you stopped talking")
            return bool(text)

    print(f"  audio: {wav_info(wav)}")
    if "16000 Hz, 1 channel(s), 16-bit" not in wav_info(wav):
        print("  note: the Pi sends 16 kHz mono; other formats may work less well with some providers")
    clock = Clock()
    if args.stream:
        text = await stream_file(stt, wav)
        print(f"  heard (live, fed at real-time speed): {text!r} in {clock():.2f}s")
    else:
        text = await stt.transcribe(wav)
        print(f"  heard: {text!r} in {clock():.2f}s")
    if not text:
        print("  Empty transcript: nothing intelligible, or the provider couldn't read the audio (try -v).")
    return bool(text)


# ---------------------------------------------------------------- search, notify


async def cmd_search(args, config: dict, http: httpx.AsyncClient) -> bool:
    from server.components import BUILTIN_SEARCH, NO_SEARCH, build_search

    name = provider_choice(config, "search", NO_SEARCH)[0]
    if name == NO_SEARCH:
        print('Web search is off ([search] provider = "none").')
        return False
    if name == BUILTIN_SEARCH:
        print("Built-in search runs inside the AI model. Try it with:")
        print('  python -m tools.debug llm "search the web: what is in the news today?"')
        return False
    print(f"Web search: {describe(config, 'search', NO_SEARCH)}")
    query = " ".join(args.text) or "weather in London"
    clock = Clock()
    results = await build_search(config, http).search(query, args.max_results)
    print(f"  {len(results)} result(s) for {query!r} in {clock():.2f}s")
    for i, r in enumerate(results, 1):
        print(f"  {i}. {r.title}\n     {r.url}\n     {r.snippet[:200]}")
    return bool(results)


async def cmd_notify(args, config: dict, http: httpx.AsyncClient) -> bool:
    from server.components import build_notifier

    print(f"Notifications: {describe(config, 'notify', 'console')}")
    logging.getLogger("server.providers.notify").setLevel(logging.INFO)  # console prints to the log
    await build_notifier(config, http).send(" ".join(args.text) or "S.E.C.U.R.E debug: notifications work.")
    print("  sent")
    return True


# ---------------------------------------------------------------- client parts


async def cmd_mic(args, config: dict, http: httpx.AsyncClient) -> bool:
    wav, _, _ = await record_from_mic(config, None, live=False)
    if not wav:
        print("  Nothing was heard. Check the input device and [client.recorder] options (e.g. device, vad_threshold).")
        return False
    print(f"  recorded {wav_info(wav)} -> {save('mic.wav', wav)}")
    if not args.no_play:
        print("  playing it back...")
        await asyncio.to_thread(play, config, wav)
    return True


async def cmd_speaker(args, config: dict, http: httpx.AsyncClient) -> bool:
    from pi_client.providers import PLAYER
    from pi_client.providers.player.base import CUES

    name, options = provider_choice(config, "client.player", "sounddevice")
    print(f"Speaker: {describe(config, 'client.player', 'sounddevice')}")
    player = PLAYER.create(name, options)
    for cue in CUES:
        print(f"  cue: {cue}")
        await asyncio.to_thread(player.play_cue, cue)
        await asyncio.sleep(0.5)
    if args.wav:
        print(f"  playing {args.wav}")
        await asyncio.to_thread(player.play_wav, Path(args.wav).read_bytes())
    return True


async def cmd_wake(args, config: dict, http: httpx.AsyncClient) -> bool:
    from pi_client.providers import WAKE_WORD

    name, options = provider_choice(config, "client.wake_word", "custom_cnn")
    print(f"Wake word: {describe(config, 'client.wake_word', 'custom_cnn')}")
    detector = WAKE_WORD.create(name, options)
    clock = Clock()
    count = 0

    def heard() -> None:
        nonlocal count
        count += 1
        print(f"  {clock.stamp()} wake word heard ({count})", flush=True)

    detector.start(heard)
    print("Listening. Say the wake word a few times; Ctrl+C to stop.")
    try:
        while True:
            await asyncio.sleep(1)
    finally:
        detector.stop()


COMMANDS = {
    "llm": cmd_llm, "tts": cmd_tts, "stt": cmd_stt, "search": cmd_search, "notify": cmd_notify,
    "mic": cmd_mic, "speaker": cmd_speaker, "wake": cmd_wake,
}


def build_parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--provider", help="use this provider instead of the one in secure.config")
    common.add_argument("--set", action="append", default=[], metavar="KEY=VALUE",
                        help="change one of the provider's options (repeatable)")
    common.add_argument("-v", "--verbose", action="store_true", help="show detailed logs")

    parser = argparse.ArgumentParser(prog="python -m tools.debug", description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True, metavar="COMMAND")

    p = sub.add_parser("llm", parents=[common], help="ask the AI model (no server needed)")
    p.add_argument("text", nargs="*", help="the message (omit to chat)")
    p.add_argument("--real-memory", action="store_true", help="use your real memory files (it will save to them)")
    p.add_argument("--no-tools", action="store_true", help="plain chat: no memory, search or other tools")
    p.add_argument("--show-prompt", action="store_true", help="print the system prompt and messages sent")

    p = sub.add_parser("tts", parents=[common], help="turn text into speech, save and play it")
    p.add_argument("text", nargs="*", help="what to say (omit to type several)")
    p.add_argument("--no-play", action="store_true", help="only save the WAV")

    p = sub.add_parser("stt", parents=[common], help="transcribe a WAV file or the mic")
    p.add_argument("wav", nargs="?", help="a WAV file (omit to record from the mic)")
    p.add_argument("--say", metavar="TEXT", help="make the audio with text-to-speech first")
    p.add_argument("--stream", action="store_true", help="use the live mode the server uses for streamed audio")

    p = sub.add_parser("search", parents=[common], help="run a web search")
    p.add_argument("text", nargs="*", help="the query")
    p.add_argument("--max-results", type=int, default=5)

    p = sub.add_parser("notify", parents=[common], help="send a test notification")
    p.add_argument("text", nargs="*", help="the message")

    p = sub.add_parser("mic", parents=[common], help="record one command and play it back")
    p.add_argument("--no-play", action="store_true", help="only save the WAV")

    p = sub.add_parser("speaker", parents=[common], help="play the cues (and optionally a WAV)")
    p.add_argument("wav", nargs="?", help="a WAV file to play too")

    sub.add_parser("wake", parents=[common], help="print each time the wake word is heard")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    logging.basicConfig(level=logging.DEBUG if args.verbose else logging.WARNING,
                        format="  %(levelname)s %(name)s: %(message)s")
    for noisy in ("httpcore", "websockets", "asyncio", "urllib3"):
        logging.getLogger(noisy).setLevel(logging.INFO)
    if not args.verbose:
        # Failures are summarized by each command; -v shows the full tracebacks.
        logging.getLogger("server.agent").setLevel(logging.CRITICAL)

    async def run() -> bool:
        config = load_config()
        dotted, default = PARTS[args.command]
        apply_overrides(config, dotted, default, args.provider, args.set)
        async with httpx.AsyncClient(timeout=httpx.Timeout(60.0, connect=5.0)) as http:
            return await COMMANDS[args.command](args, config, http)

    try:
        return 0 if asyncio.run(run()) else 1
    except KeyboardInterrupt:
        print()
        return 130
    except ConfigError as exc:
        print(f"Config problem: {exc}")
        return 1
    except ModuleNotFoundError as exc:
        reqs = "pi_client" if args.command in ("mic", "speaker", "wake") else "server"
        print(f"Missing package: {exc.name}. Install it with: uv pip install --python venv/bin/python -r {reqs}/requirements.txt")
        return 1
    except Exception as exc:
        if args.verbose:
            traceback.print_exc()
        else:
            print(f"Failed: {type(exc).__name__}: {exc}")
            print("Run again with -v for the full error and logs.")
        return 1


if __name__ == "__main__":
    sys.exit(main())
