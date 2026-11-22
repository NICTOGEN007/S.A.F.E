"""WebSocket server the Raspberry Pi connects to.

Protocol (one WebSocket per device, ``Authorization: Bearer <ASSISTANT_TOKEN>``):

Client -> server
  binary frame                         a WAV recording of one utterance (or,
                                       inside audio_start/audio_end, a chunk)
  {"type": "text", "text": "...", "speak": true}
                                       a typed request. "speak": false asks for
                                       the answer as text only, with no audio
                                       (the phone's chat does this; default true)
  {"type": "audio_start", "sample_rate": 16000}
                                       the user started talking: binary frames
                                       that follow are raw 16-bit mono PCM
                                       chunks, streamed while they talk...
  {"type": "audio_end"}                ...until this (they stopped), or
  {"type": "audio_abort"}              (it wasn't speech after all: drop it)
  {"type": "cancel"}                   stop the reply in progress (the user
                                       interrupted); answered with "cancelled"

Server -> client
  {"type": "transcript", "text": ...}  what the server heard (audio requests only)
  {"type": "empty"}                    nothing intelligible was heard
  {"type": "reply_chunk", "text": ..., "audio": true|false}
                                       one sentence of the answer, sent as soon
                                       as it's ready; if audio is true the next
                                       frame is a binary WAV of it spoken aloud
  {"type": "reply_end", "text": ...}   the answer is complete (full text)
  {"type": "reply", "text": ..., "audio": true|false}
                                       a whole answer in one piece (when
                                       [server] stream_replies = false, or a
                                       spending-limit notice); audio as above
  {"type": "cancelled"}                the interrupted reply has stopped; all
                                       of its chunks were sent before this
  {"type": "announcement", "text": ..., "audio": true|false}
                                       sent unprompted (e.g. a due reminder);
                                       audio follows the same way as a reply
  {"type": "error", "message": ...}    the request could not be handled

Run with:  uvicorn server.app:create_app --factory --host 127.0.0.1 --port 8765
"""

from __future__ import annotations

import asyncio
import contextlib
import hmac
import json
import logging
import os
import time
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI, WebSocket, WebSocketDisconnect, status

from core import timing
from core.config import load_config
from server.agent import Agent
from server.auth_guard import AuthGuard, client_address
from server.assistant_tools import SEARCH_INSTRUCTIONS, SPENDING_INSTRUCTIONS, build_search_tool, build_spending_tool
from server.budget import Budget
from server.components import BUILTIN_SEARCH, Components, build_components
from server.devices import Device, DeviceHub
from server.idle import IdleUnloader
from server.memory.store import MemoryStore
from server.providers.tts.none import NoTTS
from server.reminders import ReminderScheduler
from server.settings import ServerSettings, build_budget, build_memory
from server.speech_stream import ReplySpeaker, pcm_to_wav

log = logging.getLogger(__name__)


def _authorized(websocket: WebSocket, token: str) -> bool:
    header = websocket.headers.get("authorization", "")
    scheme, _, presented = header.partition(" ")
    if scheme.lower() != "bearer" or not presented:
        return False
    return hmac.compare_digest(presented.encode(), token.encode())


def build_agent(components: Components, settings: ServerSettings, memory: MemoryStore | None,
                budget: Budget | None) -> Agent:
    """The agent with the abilities the config enables: memory, web search, spending."""
    tools, instructions = [], ""
    if components.search is not None:
        tools.append(build_search_tool(components.search, components.names.get("search", "?"),
                                       components.search_max_results, budget))
        instructions += SEARCH_INSTRUCTIONS
    elif components.names.get("search") == BUILTIN_SEARCH:
        instructions += SEARCH_INSTRUCTIONS
    if budget is not None:
        tools.append(build_spending_tool(budget))
        instructions += SPENDING_INSTRUCTIONS
    return Agent(components.llm, settings, memory, budget=budget, tools=tools, instructions=instructions)


def create_app(
    settings: ServerSettings | None = None,
    components: Components | None = None,
    memory: MemoryStore | None = None,
    run_scheduler: bool = True,
    budget: Budget | None = None,
    auth_guard: AuthGuard | None = None,
) -> FastAPI:
    """Build the server from secure.config, or from the given pieces (tests)."""
    # SECURE_LOG_LEVEL=DEBUG (./start.sh --debug) shows each request and step.
    level = os.environ.get("SECURE_LOG_LEVEL", "INFO").upper()
    logging.basicConfig(level=getattr(logging, level, logging.INFO),
                        format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    for noisy in ("httpcore", "websockets", "asyncio", "multipart", "urllib3"):
        logging.getLogger(noisy).setLevel(max(logging.INFO, logging.getLogger(noisy).level))
    http = httpx.AsyncClient(timeout=httpx.Timeout(30.0, connect=5.0))
    if settings is None or components is None:
        config = load_config()
        settings = settings or ServerSettings.from_config(config)
        components = components or build_components(config, http)
    memory = memory or build_memory(settings)
    budget = budget if budget is not None else build_budget(settings, components.notifier)
    stt, tts = components.stt, components.tts
    silent = NoTTS()  # for typed requests that asked for no audio
    guard = auth_guard or AuthGuard()
    stt_name, tts_name = components.names.get("stt", "?"), components.names.get("tts", "?")
    agent = build_agent(components, settings, memory, budget)
    hub = DeviceHub()
    idle = IdleUnloader([stt, components.llm], settings.idle_unload_s)
    scheduler = ReminderScheduler(
        memory, hub, tts, components.notifier, check_interval_s=settings.reminder_check_interval_s,
        budget=budget, tts_name=tts_name,
    )

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        tasks = [asyncio.create_task(scheduler.run())] if run_scheduler else []
        if run_scheduler and idle.enabled:
            tasks.append(asyncio.create_task(idle.run()))
        yield
        for task in tasks:
            task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await task
        await http.aclose()

    # The server is reachable from the internet (Funnel), so it doesn't publish its API description.
    app = FastAPI(title="S.E.C.U.R.E assistant", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
    app.state.memory, app.state.hub, app.state.scheduler = memory, hub, scheduler
    app.state.budget, app.state.agent = budget, agent

    @app.get("/health")
    async def health() -> dict:
        return {"status": "ok"}

    async def record(what: str, provider: str, payload) -> None:
        if budget is None:
            return
        try:
            await (budget.record_stt if what == "stt" else budget.record_tts)(provider, payload)
        except Exception:
            log.exception("Could not record spending")

    async def send_reply(device: Device, text: str, voice=tts) -> None:
        started = time.monotonic()
        try:
            audio = await voice.synthesize(text)
        except Exception:
            log.exception("Text-to-speech failed")
            audio = None
        timing.mark("server", f"text-to-speech took {time.monotonic() - started:.2f}s for the whole answer",
                    "first_tts_done")
        if audio:
            await record("tts", tts_name, text)
        await device.send_spoken("reply", text, audio)

    async def answer(device: Device, text: str, speak: bool = True) -> None:
        """Run the agent and speak its answer: sentence by sentence as it's
        written when streaming is on, otherwise all at once. With speak=False
        the answer is sent as text only."""
        voice = tts if speak else silent
        log.debug("Asking the AI: %r", text)
        timing.mark("server", "asking the AI", "ask")
        if not settings.stream_replies:
            answer_text = await agent.reply(text)
            timing.mark("server", "AI finished writing", "ai_done")
            await send_reply(device, answer_text, voice)
            timing.mark("server", "reply sent", "end")
            timing_summary()
            return
        speaker = ReplySpeaker(device, voice, on_synthesized=lambda sentence: record("tts", tts_name, sentence))
        started = time.monotonic()
        try:
            answer_text = await agent.reply(text, on_text=speaker.feed)
            log.debug("AI answered in %.2fs: %r", time.monotonic() - started, answer_text)
            timing.mark("server", "AI finished writing", "ai_done")
            await speaker.finish()
            timing.mark("server", "reply_end sent: every sentence is with the client", "end")
            timing_summary()
        finally:
            await speaker.cancel()  # no-op once finished; stops speech if interrupted

    def timing_summary() -> None:
        watch = timing.current("server")
        if watch is not None:
            start = "speech_end" if "speech_end" in watch.at else "heard"
            watch.summary([
                ("speech-to-text", "speech_end", "heard"),
                ("AI first words", "ask", "first_words"),
                ("AI whole answer", "ask", "ai_done"),
                ("first sentence to speech", "first_sentence", "first_tts_done"),
                ("first audio sent", start, "first_audio_sent"),
                ("total", start, "end"),
            ])

    async def refuse_if_over_budget(device: Device) -> bool:
        """At a spending limit, answer without calling any paid service: the
        Pi speaks the message with its offline voice."""
        message = budget.limit_message() if budget else None
        if message:
            await device.send_spoken("reply", message, None)
        return message is not None

    async def respond(device: Device, text: str) -> None:
        if not text:
            await device.send_json({"type": "empty"})
            return
        await device.send_json({"type": "transcript", "text": text})
        await answer(device, text)

    async def handle_audio(device: Device, wav: bytes) -> None:
        timing.begin("server", "voice request (whole recording)")
        timing.mark("server", f"got the recording ({len(wav)} bytes)", "speech_end")
        if len(wav) > settings.max_audio_bytes:
            await device.send_json({"type": "error", "message": "Recording is too long."})
            return
        if await refuse_if_over_budget(device):
            return
        started = time.monotonic()
        try:
            text = await stt.transcribe(wav)
        except Exception:
            log.exception("Speech-to-text failed")
            await device.send_json({"type": "error", "message": "Speech-to-text failed."})
            return
        log.debug("Heard in %.2fs: %r", time.monotonic() - started, text)
        timing.mark("server", f"speech-to-text done: {text!r}", "heard")
        await record("stt", stt_name, wav)
        await respond(device, text)

    async def handle_stream(device: Device, audio: asyncio.Queue, sample_rate: int) -> None:
        """Audio streamed while the user talks (raw 16-bit PCM chunks, then
        None). A provider with transcribe_stream transcribes it live;
        otherwise the chunks are collected and transcribed at the end."""
        timing.begin("server", "voice request (streamed while you talk)")
        if await refuse_if_over_budget(device):
            return
        received: list[bytes] = []
        ended = False

        async def chunks():
            nonlocal ended
            while not ended:
                chunk = await audio.get()
                if chunk is None:
                    ended = True
                    seconds = sum(map(len, received)) / (2 * sample_rate)
                    timing.mark("server", f"end of your speech arrived ({seconds:.1f}s of audio)", "speech_end")
                    return
                if not received:
                    timing.mark("server", "first audio arrived: you started talking", "speech_start")
                received.append(chunk)
                yield chunk

        async def transcribe_rest() -> str:
            async for _ in chunks():  # the rest of the recording, if any
                pass
            timing.mark("server", "transcribing the whole recording now")
            return await stt.transcribe(pcm_to_wav(b"".join(received), sample_rate))

        try:
            if hasattr(stt, "transcribe_stream"):
                try:
                    text = await stt.transcribe_stream(chunks(), sample_rate)
                except Exception:
                    # e.g. the live connection failed: fall back to the whole recording.
                    log.warning("Live speech-to-text failed; transcribing the recording instead", exc_info=True)
                    text = await transcribe_rest()
            else:
                text = await transcribe_rest()
        except Exception:
            log.exception("Speech-to-text failed")
            await device.send_json({"type": "error", "message": "Speech-to-text failed."})
            return
        seconds = sum(map(len, received)) / (2 * sample_rate)
        log.debug("Heard (streamed, %.1fs of audio): %r", seconds, text)
        live = "live" if hasattr(stt, "transcribe_stream") else "after recording"
        timing.mark("server", f"speech-to-text done ({live}): {text!r}", "heard")
        if budget is not None:
            try:
                await budget.record_stt_seconds(stt_name, seconds)
            except Exception:
                log.exception("Could not record spending")
        await respond(device, text)

    async def handle_text(device: Device, text: str, speak: bool = True) -> None:
        timing.begin("server", "text request")
        timing.mark("server", f"question: {text!r}", "heard")
        if not text:
            await device.send_json({"type": "empty"})
            return
        if await refuse_if_over_budget(device):
            return
        await answer(device, text, speak)

    async def run_request(device: Device, request) -> None:
        try:
            with idle.using():
                await request
        except asyncio.CancelledError:
            log.info("Reply interrupted")
            raise
        except Exception:
            log.exception("Request failed")
            with contextlib.suppress(Exception):
                await device.send_json({"type": "error", "message": "Something went wrong."})

    @app.websocket("/ws")
    async def ws_endpoint(websocket: WebSocket) -> None:
        client = client_address(websocket)
        if guard.blocked(client):
            log.warning("Turned away %s: too many wrong tokens", client)
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return
        if not _authorized(websocket, settings.assistant_token):
            guard.record_failure(client)
            log.warning("Rejected unauthorized connection from %s", client)
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return
        guard.record_success(client)

        await websocket.accept()
        device = Device(websocket)
        # Audio being streamed while the user talks: chunks go to this queue.
        stream: asyncio.Queue | None = None
        stream_bytes = 0
        # After an over-long stream: ignore its remaining chunks.
        discarding = False
        hub.add(device)
        log.info("Device connected")
        # The request being answered. It runs as a task so this loop keeps
        # reading and can act on a "cancel" (the user spoke over the reply).
        current: asyncio.Task | None = None

        async def stop_current() -> None:
            nonlocal current
            if current and not current.done():
                current.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await current
            current = None

        async def start(request) -> None:
            nonlocal current
            await stop_current()  # one request at a time per device
            current = asyncio.create_task(run_request(device, request))

        try:
            while True:
                frame = await websocket.receive()
                if frame["type"] == "websocket.disconnect":
                    break
                if frame.get("bytes") is not None:
                    if stream is not None:
                        stream_bytes += len(frame["bytes"])
                        if stream_bytes > settings.max_audio_bytes:
                            stream, discarding = None, True
                            await stop_current()
                            await device.send_json({"type": "error", "message": "Recording is too long."})
                        else:
                            stream.put_nowait(frame["bytes"])
                    elif not discarding:
                        await start(handle_audio(device, frame["bytes"]))
                    continue
                if frame.get("text") is None:
                    continue
                try:
                    message = json.loads(frame["text"])
                except json.JSONDecodeError:
                    await device.send_json({"type": "error", "message": "Invalid JSON."})
                    continue
                kind = message.get("type") if isinstance(message, dict) else None
                if kind == "audio_start":
                    try:
                        sample_rate = int(message.get("sample_rate", 16000))
                    except (TypeError, ValueError):
                        sample_rate = 0
                    if not 8000 <= sample_rate <= 48000:
                        await device.send_json({"type": "error", "message": "Unsupported sample rate."})
                        continue
                    stream, stream_bytes, discarding = asyncio.Queue(), 0, False
                    await start(handle_stream(device, stream, sample_rate))
                elif kind == "audio_end":
                    if stream is not None:
                        stream.put_nowait(None)
                    stream, discarding = None, False
                elif kind == "audio_abort":  # the Pi heard no real speech after all
                    if stream is not None:
                        await stop_current()
                    stream, discarding = None, False
                elif kind == "text":
                    speak = message.get("speak", True) is not False
                    await start(handle_text(device, str(message.get("text", "")).strip(), speak))
                elif kind == "cancel":
                    stream = None
                    await stop_current()
                    # Everything from the cancelled reply was sent before this.
                    await device.send_json({"type": "cancelled"})
                else:
                    await device.send_json({"type": "error", "message": "Unknown message type."})
        except WebSocketDisconnect:
            pass
        finally:
            await stop_current()
            hub.remove(device)
            log.info("Device disconnected")

    return app
