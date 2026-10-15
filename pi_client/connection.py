"""Persistent, auto-reconnecting WebSocket connection to the VPS.

A background thread owns the connection: it reconnects with backoff when the
link drops, and turns server frames into events on ``inbox``. A ``reply``,
``announcement`` or ``reply_chunk`` whose audio follows in the next binary
frame is merged into one event: ``{"type": ..., "text": ..., "audio": bytes | None}``.
"""

from __future__ import annotations

import json
import queue
import threading
import time

from websockets.exceptions import ConnectionClosed, InvalidStatus
from websockets.sync.client import ClientConnection, connect

MAX_BACKOFF_S = 60.0
# Server messages that may be followed by a binary WAV frame.
SPOKEN_EVENTS = ("reply", "announcement", "reply_chunk")


class ServerConnection:
    def __init__(self, url: str, token: str) -> None:
        self._url = url
        self._token = token
        self._ws: ClientConnection | None = None
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self.inbox: "queue.Queue[dict]" = queue.Queue()
        self.connected = threading.Event()

    def start(self) -> None:
        threading.Thread(target=self._run, name="server-connection", daemon=True).start()

    def close(self) -> None:
        self._stop.set()
        with self._lock:
            if self._ws is not None:
                self._ws.close()

    def send_audio(self, wav: bytes) -> bool:
        return self._send(wav)

    def send_text(self, text: str) -> bool:
        return self._send(json.dumps({"type": "text", "text": text}))

    def send_event(self, event: dict) -> bool:
        return self._send(json.dumps(event))

    def send_cancel(self) -> bool:
        """Ask the server to stop the reply in progress."""
        return self._send(json.dumps({"type": "cancel"}))

    def _send(self, payload: str | bytes) -> bool:
        with self._lock:
            ws = self._ws
        if ws is None:
            return False
        try:
            ws.send(payload)
            return True
        except ConnectionClosed:
            return False

    def _run(self) -> None:
        backoff = 1.0
        while not self._stop.is_set():
            try:
                ws = connect(
                    self._url,
                    additional_headers={"Authorization": f"Bearer {self._token}"},
                    open_timeout=10,
                    max_size=16 * 1024 * 1024,
                )
            except InvalidStatus as exc:
                print(f"[Client] Server refused connection ({exc.response.status_code}). Check ASSISTANT_TOKEN.")
                self._stop.wait(backoff)
                backoff = min(backoff * 2, MAX_BACKOFF_S)
                continue
            except (OSError, TimeoutError) as exc:
                print(f"[Client] Cannot reach server: {exc}. Retrying in {backoff:.0f}s.")
                self._stop.wait(backoff)
                backoff = min(backoff * 2, MAX_BACKOFF_S)
                continue

            with self._lock:
                self._ws = ws
            self.connected.set()
            backoff = 1.0
            print("[Client] Connected to server.")
            try:
                self._receive_loop(ws)
            except ConnectionClosed:
                pass
            finally:
                self.connected.clear()
                with self._lock:
                    self._ws = None
                if not self._stop.is_set():
                    print("[Client] Connection lost; reconnecting...")
                    self.inbox.put({"type": "disconnected"})
                    time.sleep(1)

    def _receive_loop(self, ws: ClientConnection) -> None:
        for frame in ws:
            if isinstance(frame, bytes):
                continue  # audio arrives right after its reply; a stray one is ignored
            try:
                event = json.loads(frame)
            except json.JSONDecodeError:
                continue
            if event.get("type") in SPOKEN_EVENTS:
                audio = ws.recv() if event.get("audio") else None
                event["audio"] = audio if isinstance(audio, bytes) else None
            self.inbox.put(event)
