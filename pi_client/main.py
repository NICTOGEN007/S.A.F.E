"""Raspberry Pi voice client.

Wake word -> record one command -> send to the VPS -> play the spoken reply
-> back to listening. Every step is a provider chosen in secure.config.

Run from the repo root:  python -m pi_client.main
"""

from __future__ import annotations

import queue
import threading
import time

from core.config import load_config
from pi_client.connection import ServerConnection
from pi_client.settings import ClientComponents, ClientSettings, build_client_components

FINAL_EVENTS = {"reply", "empty", "error", "disconnected"}


class VoiceClient:
    def __init__(self, settings: ClientSettings, parts: ClientComponents, conn: ServerConnection) -> None:
        self.settings = settings
        self.parts = parts
        self.conn = conn

    def play_event(self, event: dict) -> None:
        kind = event.get("type")
        if kind == "reply":
            print(f"[Assistant] {event.get('text', '')}")
            if event.get("audio"):
                self.parts.player.play_wav(event["audio"])
            else:
                self.parts.fallback_voice.speak(event.get("text", ""))
        elif kind == "error":
            print(f"[Client] Server error: {event.get('message')}")
            self.parts.player.play_cue("error")
        elif kind == "empty":
            print("[Client] Didn't catch that.")
            self.parts.player.play_cue("error")

    def _drain_inbox(self) -> None:
        while True:
            try:
                self.conn.inbox.get_nowait()
            except queue.Empty:
                return

    def handle_turn(self) -> None:
        player = self.parts.player
        player.play_cue("listening")
        print("[Client] Listening for your command...")
        wav = self.parts.recorder.record()
        if wav is None:
            print("[Client] No speech heard.")
            return
        player.play_cue("done")

        self._drain_inbox()  # discard anything left over from an earlier, timed-out turn
        if not self.conn.send_audio(wav):
            print("[Client] Not connected to the server.")
            self.parts.fallback_voice.speak("I can't reach the server right now.")
            return

        deadline = time.monotonic() + self.settings.reply_timeout_s
        while (remaining := deadline - time.monotonic()) > 0:
            try:
                event = self.conn.inbox.get(timeout=remaining)
            except queue.Empty:
                break
            if event.get("type") == "transcript":
                print(f"[You] {event.get('text', '')}")
            if event.get("type") == "disconnected":
                self.parts.fallback_voice.speak("I lost the connection to the server.")
                return
            if event.get("type") in FINAL_EVENTS:
                self.play_event(event)
                return
        print("[Client] Timed out waiting for the server.")
        player.play_cue("error")

    def run(self) -> None:
        wake_word = self.parts.wake_word
        triggered = threading.Event()
        wake_word.start(triggered.set)
        print("\n>>> Ready. (Ctrl+C to stop) <<<\n")
        try:
            while True:
                if triggered.wait(timeout=0.2):
                    triggered.clear()
                    print("[Client] Wake word detected!")
                    # Release the mic before recording; the short pause lets the
                    # audio driver settle (see plugins/voiceassistant.py).
                    wake_word.stop()
                    time.sleep(0.1)
                    try:
                        self.handle_turn()
                    except Exception as exc:
                        print(f"[Client] Turn failed: {exc}")
                    wake_word.start(triggered.set)
                    continue

                # Anything the server sends between turns (e.g. a late reply, or
                # reminders in Phase 2) is played with the wake word paused so the
                # speaker can't trigger it.
                try:
                    event = self.conn.inbox.get_nowait()
                except queue.Empty:
                    continue
                if event.get("type") in ("reply", "error"):
                    wake_word.stop()
                    self.play_event(event)
                    wake_word.start(triggered.set)
        except KeyboardInterrupt:
            print("\n[Client] Shutting down...")
        finally:
            wake_word.stop()
            self.conn.close()


def main() -> None:
    config = load_config()
    settings = ClientSettings.from_config(config)
    print("[Client] Loading components...")
    parts = build_client_components(config)
    conn = ServerConnection(settings.server_url, settings.token)
    conn.start()
    VoiceClient(settings, parts, conn).run()


if __name__ == "__main__":
    main()
