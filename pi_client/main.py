"""Raspberry Pi voice client.

Wake word -> record one command -> send to the VPS -> play the reply sentence
by sentence as it arrives -> back to listening. Saying the wake word while it
talks cuts it off and starts a new command. Every step is a provider chosen
in secure.config.

Run from the repo root:  python -m pi_client.main
"""

from __future__ import annotations

import inspect
import queue
import sys
import threading
import time

from core import timing
from core.config import load_config
from core.registry import ConfigError
from pi_client.connection import ServerConnection
from pi_client.reply_player import ReplyPlayer
from pi_client.settings import ClientComponents, ClientSettings, build_client_components

# Events that end a turn that wasn't streamed.
FINAL_EVENTS = {"reply", "empty", "error"}
# Parts of a streamed reply, ignored if they arrive after an interruption.
REPLY_EVENTS = {"reply_chunk", "reply_end", "reply", "empty", "error", "transcript"}
# Played between turns, when nothing else is using the speaker.
UNPROMPTED_EVENTS = {"announcement", "reply", "error"}
POLL_S = 0.05


class VoiceClient:
    def __init__(self, settings: ClientSettings, parts: ClientComponents, conn: ServerConnection) -> None:
        self.settings = settings
        self.parts = parts
        self.conn = conn
        # Announcements (reminders) that arrived mid-turn; played after it.
        self.pending: list[dict] = []
        # Set by the wake word detector.
        self.triggered = threading.Event()
        # After an interruption, the rest of that reply is ignored until the
        # server confirms with "cancelled".
        self.awaiting_cancel = False

    def play_event(self, event: dict) -> None:
        kind = event.get("type")
        if kind in ("reply", "announcement", "reply_chunk"):
            label = "Announcement" if kind == "announcement" else "Assistant"
            print(f"[{label}] {event.get('text', '')}")
            timing.mark("client", "playing a sentence", "first_play")
            if event.get("audio"):
                self.parts.player.play_wav(event["audio"])
            else:
                self.parts.fallback_voice.speak(event.get("text", ""))
            timing.mark("client", "finished playing it")
        elif kind == "error":
            print(f"[Client] Server error: {event.get('message')}")
            self.parts.player.play_cue("error")
        elif kind == "empty":
            print("[Client] Didn't catch that.")
            self.parts.player.play_cue("error")

    def listen(self) -> None:
        """(Re)start the wake word detector."""
        self.parts.wake_word.stop()
        self.triggered.clear()
        self.parts.wake_word.start(self.triggered.set)

    def release_mic(self) -> None:
        self.parts.wake_word.stop()
        # The short pause lets the audio driver settle (see plugins/voiceassistant.py).
        time.sleep(0.1)

    def _stale(self, event: dict) -> bool:
        """True for leftovers of an interrupted reply."""
        if event.get("type") == "cancelled":
            self.awaiting_cancel = False
            return True
        return self.awaiting_cancel and event.get("type") in REPLY_EVENTS

    def _drain_inbox(self) -> None:
        """Discard leftovers from an earlier turn, but keep announcements to
        play later."""
        while True:
            try:
                event = self.conn.inbox.get_nowait()
            except queue.Empty:
                return
            if self._stale(event):
                continue
            if event.get("type") == "announcement":
                self.pending.append(event)

    def play_pending(self) -> None:
        while self.pending:
            self.play_event(self.pending.pop(0))

    def handle_turn(self) -> bool:
        """Record one command and play the answer. Returns True if the user
        interrupted the answer with the wake word (start a new turn now)."""
        player = self.parts.player
        recorder = self.parts.recorder
        player.play_cue("listening")
        timing.mark("client", "'listening' cue played; recording starts")
        print("[Client] Listening for your command...")

        # Stream audio to the server while recording, if the recorder can.
        stream = self.settings.stream_audio and "on_audio" in inspect.signature(recorder.record).parameters
        streamed = {"started": False, "ok": True}

        def on_audio(pcm: bytes) -> None:
            if not streamed["started"]:
                timing.mark("client", "you started talking (speech detected); streaming it to the server",
                            "speech_start")
                self._drain_inbox()
                rate = getattr(recorder, "sample_rate", 16000)
                streamed["started"] = True
                streamed["ok"] = self.conn.send_event({"type": "audio_start", "sample_rate": rate})
            if streamed["ok"]:
                streamed["ok"] = self.conn.send_audio(pcm)

        wav = recorder.record(on_audio=on_audio) if stream else recorder.record()
        pause = getattr(recorder, "_pause_s", None)
        waited = f" (the recorder waited {pause}s of silence to be sure you'd finished)" if pause else ""
        timing.mark("client", f"recording ended{waited}", "speech_end")
        if wav is None:
            if streamed["started"]:
                self.conn.send_event({"type": "audio_abort"})
            print("[Client] No speech heard.")
            return False

        # Tell the server first, so it doesn't wait for the cue to finish.
        if streamed["started"]:
            sent = streamed["ok"] and self.conn.send_event({"type": "audio_end"})
        else:
            self._drain_inbox()
            sent = self.conn.send_audio(wav)
        timing.mark("client", "end of speech sent to the server" if streamed["started"] else "recording sent to the server")
        player.play_cue("done")
        if not sent:
            print("[Client] Not connected to the server.")
            self.parts.fallback_voice.speak("I can't reach the server right now.")
            return False

        speech = ReplyPlayer(self.play_event, player)
        try:
            return self._receive_reply(speech)
        finally:
            speech.close()
            watch = timing.current("client")
            if watch is not None:
                watch.summary([
                    ("you stopped talking -> server heard you", "speech_end", "heard"),
                    ("-> first sentence arrived", "speech_end", "first_chunk"),
                    ("-> you hear the reply", "speech_end", "first_play"),
                    ("whole reply received", "speech_end", "reply_end"),
                ])

    def _receive_reply(self, speech: ReplyPlayer) -> bool:
        interruptible = self.settings.interrupt_with_wake_word
        listening = False
        finished = False
        deadline = time.monotonic() + self.settings.reply_timeout_s
        while True:
            if listening and self.triggered.is_set():
                print("[Client] Interrupted.")
                speech.interrupt()
                self.conn.send_cancel()
                self.awaiting_cancel = True
                self.release_mic()
                return True
            if finished and speech.idle:
                return False
            if not finished and time.monotonic() > deadline:
                print("[Client] Timed out waiting for the server.")
                self.parts.player.play_cue("error")
                return False
            try:
                event = self.conn.inbox.get(timeout=POLL_S)
            except queue.Empty:
                continue
            if self._stale(event):
                continue
            kind = event.get("type")
            deadline = time.monotonic() + self.settings.reply_timeout_s
            if kind == "transcript":
                timing.mark("client", "the server has transcribed you", "heard")
                print(f"[You] {event.get('text', '')}")
            elif kind == "announcement":
                self.pending.append(event)
            elif kind == "disconnected":
                speech.interrupt()
                self.parts.fallback_voice.speak("I lost the connection to the server.")
                return False
            elif kind == "reply_chunk":
                timing.mark("client", f"sentence arrived from the server ({len(event.get('audio') or b'')} bytes of audio)",
                            "first_chunk")
                speech.put(event)
                if interruptible and not listening:
                    # The mic is free while the reply plays: listen for the wake word.
                    self.listen()
                    listening = True
            elif kind == "reply_end":
                timing.mark("client", "the server says the reply is complete", "reply_end")
                finished = True
            elif kind in FINAL_EVENTS:
                timing.mark("client", f"{kind} arrived", "first_chunk")
                speech.put(event)
                finished = True

    def run(self) -> None:
        self.listen()
        print("\n>>> Ready. (Ctrl+C to stop) <<<\n")
        try:
            while True:
                if self.triggered.wait(timeout=0.2):
                    print("[Client] Wake word detected!")
                    timing.begin("client", "turn")
                    timing.mark("client", "wake word heard")
                    # Release the mic before recording.
                    self.release_mic()
                    timing.mark("client", "mic released by the wake word detector")
                    try:
                        while self.handle_turn():  # an interruption starts a new turn
                            print("[Client] Go ahead...")
                            timing.begin("client", "turn (after interrupting)")
                        self.play_pending()
                    except Exception as exc:
                        print(f"[Client] Turn failed: {exc}")
                    self.listen()
                    continue

                # Anything the server sends between turns (a reminder, or a late
                # reply) is played with the wake word paused so the speaker
                # can't trigger it.
                try:
                    event = self.conn.inbox.get_nowait()
                except queue.Empty:
                    continue
                if self._stale(event):
                    continue
                if event.get("type") in UNPROMPTED_EVENTS:
                    self.parts.wake_word.stop()
                    self.play_event(event)
                    self.listen()
        except KeyboardInterrupt:
            print("\n[Client] Shutting down...")
        finally:
            self.parts.wake_word.stop()
            self.conn.close()


def main() -> None:
    try:
        config = load_config()
        settings = ClientSettings.from_config(config)
        print("[Client] Loading components...")
        parts = build_client_components(config)
    except ConfigError as exc:
        sys.exit(f"[Client] {exc}")
    conn = ServerConnection(settings.server_url, settings.token)
    conn.start()
    VoiceClient(settings, parts, conn).run()


if __name__ == "__main__":
    main()
