"""WebSocket server the Raspberry Pi connects to.

Protocol (one WebSocket per device, ``Authorization: Bearer <ASSISTANT_TOKEN>``):

Client -> server
  binary frame                         a WAV recording of one utterance
  {"type": "text", "text": "..."}      a typed request (for testing without a mic)

Server -> client
  {"type": "transcript", "text": ...}  what the server heard (audio requests only)
  {"type": "empty"}                    nothing intelligible was heard
  {"type": "reply", "text": ..., "audio": true|false}
                                       the answer; if audio is true the next
                                       frame is a binary WAV of it spoken aloud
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
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI, WebSocket, WebSocketDisconnect, status

from core.config import load_config
from server.agent import Agent
from server.assistant_tools import SEARCH_INSTRUCTIONS, SPENDING_INSTRUCTIONS, build_search_tool, build_spending_tool
from server.budget import Budget
from server.components import BUILTIN_SEARCH, Components, build_components
from server.devices import Device, DeviceHub
from server.memory.store import MemoryStore
from server.reminders import ReminderScheduler
from server.settings import ServerSettings, build_budget, build_memory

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
) -> FastAPI:
    """Build the server from secure.config, or from the given pieces (tests)."""
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    http = httpx.AsyncClient(timeout=httpx.Timeout(30.0, connect=5.0))
    if settings is None or components is None:
        config = load_config()
        settings = settings or ServerSettings.from_config(config)
        components = components or build_components(config, http)
    memory = memory or build_memory(settings)
    budget = budget if budget is not None else build_budget(settings, components.notifier)
    stt, tts = components.stt, components.tts
    stt_name, tts_name = components.names.get("stt", "?"), components.names.get("tts", "?")
    agent = build_agent(components, settings, memory, budget)
    hub = DeviceHub()
    scheduler = ReminderScheduler(
        memory, hub, tts, components.notifier, check_interval_s=settings.reminder_check_interval_s,
        budget=budget, tts_name=tts_name,
    )

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        task = asyncio.create_task(scheduler.run()) if run_scheduler else None
        yield
        if task:
            task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await task
        await http.aclose()

    app = FastAPI(title="S.E.C.U.R.E assistant", lifespan=lifespan)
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

    async def send_reply(device: Device, text: str) -> None:
        try:
            audio = await tts.synthesize(text)
        except Exception:
            log.exception("Text-to-speech failed")
            audio = None
        if audio:
            await record("tts", tts_name, text)
        await device.send_spoken("reply", text, audio)

    async def refuse_if_over_budget(device: Device) -> bool:
        """At a spending limit, answer without calling any paid service: the
        Pi speaks the message with its offline voice."""
        message = budget.limit_message() if budget else None
        if message:
            await device.send_spoken("reply", message, None)
        return message is not None

    async def handle_audio(device: Device, wav: bytes) -> None:
        if len(wav) > settings.max_audio_bytes:
            await device.send_json({"type": "error", "message": "Recording is too long."})
            return
        if await refuse_if_over_budget(device):
            return
        try:
            text = await stt.transcribe(wav)
        except Exception:
            log.exception("Speech-to-text failed")
            await device.send_json({"type": "error", "message": "Speech-to-text failed."})
            return
        await record("stt", stt_name, wav)
        if not text:
            await device.send_json({"type": "empty"})
            return
        await device.send_json({"type": "transcript", "text": text})
        await send_reply(device, await agent.reply(text))

    async def handle_text(device: Device, raw: str) -> None:
        try:
            message = json.loads(raw)
        except json.JSONDecodeError:
            await device.send_json({"type": "error", "message": "Invalid JSON."})
            return
        if not isinstance(message, dict) or message.get("type") != "text":
            await device.send_json({"type": "error", "message": "Unknown message type."})
            return
        text = str(message.get("text", "")).strip()
        if not text:
            await device.send_json({"type": "empty"})
            return
        if await refuse_if_over_budget(device):
            return
        await send_reply(device, await agent.reply(text))

    @app.websocket("/ws")
    async def ws_endpoint(websocket: WebSocket) -> None:
        if not _authorized(websocket, settings.assistant_token):
            client = websocket.client.host if websocket.client else "unknown"
            log.warning("Rejected unauthorized connection from %s", client)
            await websocket.close(code=status.WS_1008_POLICY_VIOLATION)
            return

        await websocket.accept()
        device = Device(websocket)
        hub.add(device)
        log.info("Device connected")
        try:
            while True:
                frame = await websocket.receive()
                if frame["type"] == "websocket.disconnect":
                    break
                if frame.get("bytes") is not None:
                    await handle_audio(device, frame["bytes"])
                elif frame.get("text") is not None:
                    await handle_text(device, frame["text"])
        except WebSocketDisconnect:
            pass
        finally:
            hub.remove(device)
            log.info("Device disconnected")

    return app
