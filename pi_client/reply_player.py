"""Plays a reply's sentences in order on a background thread while more are
still arriving, and stops at once when the user interrupts."""

from __future__ import annotations

import queue
import threading
from typing import Callable

from pi_client.providers.player.base import Player


class ReplyPlayer:
    def __init__(self, play_event: Callable[[dict], None], player: Player) -> None:
        self._play_event = play_event
        self._player = player
        self._queue: "queue.Queue[dict | None]" = queue.Queue()
        self._lock = threading.Lock()
        self._unplayed = 0
        self._stopped = threading.Event()
        self.started = False  # True once the first sentence was queued
        self._thread = threading.Thread(target=self._run, name="reply-player", daemon=True)
        self._thread.start()

    def put(self, event: dict) -> None:
        with self._lock:
            self._unplayed += 1
        self.started = True
        self._queue.put(event)

    @property
    def idle(self) -> bool:
        """Nothing playing and nothing waiting to be played."""
        with self._lock:
            return self._unplayed == 0

    def interrupt(self) -> None:
        """Drop what's queued and cut off what's playing."""
        self._stopped.set()
        self._player.stop()
        self.close()

    def close(self) -> None:
        self._queue.put(None)
        self._thread.join(timeout=2)

    def _run(self) -> None:
        while (event := self._queue.get()) is not None:
            try:
                if not self._stopped.is_set():
                    self._play_event(event)
            except Exception as exc:
                print(f"[Client] Playback failed: {exc}")
            finally:
                with self._lock:
                    self._unplayed -= 1
