"""Raspberry Pi voice client.

Wake word (your trained model) -> record one command -> send to the VPS ->
play the spoken reply -> back to listening for the wake word.

Run from the repo root:  python -m pi_client.main
"""

from __future__ import annotations

import queue
import threading
import time

from pi_client.audio_out import (
    DONE_CHIME,
    ERROR_CHIME,
    LISTENING_CHIME,
    play_chime,
    play_wav_bytes,
    speak_locally,
)
from pi_client.capture import preload_vad, record_utterance, to_wav_bytes
from pi_client.config import ClientSettings, load_client_settings
from pi_client.connection import ServerConnection
from plugins.wake_word import listen_for_wake_word

FINAL_EVENTS = {"reply", "empty", "error", "disconnected"}


def _drain(inbox: "queue.Queue[dict]") -> None:
    while True:
        try:
            inbox.get_nowait()
        except queue.Empty:
            return


def _play_event(event: dict, settings: ClientSettings) -> None:
    kind = event.get("type")
    if kind == "reply":
        print(f"[Assistant] {event.get('text', '')}")
        if event.get("audio"):
            play_wav_bytes(event["audio"], settings.output_device)
        else:
            speak_locally(event.get("text", ""))
    elif kind == "error":
        print(f"[Client] Server error: {event.get('message')}")
        play_chime(ERROR_CHIME, settings.output_device)
    elif kind == "empty":
        print("[Client] Didn't catch that.")
        play_chime(ERROR_CHIME, settings.output_device)


def handle_turn(conn: ServerConnection, settings: ClientSettings) -> None:
    play_chime(LISTENING_CHIME, settings.output_device)
    print("[Client] Listening for your command...")
    samples = record_utterance(
        settings.listen_timeout_s, settings.max_utterance_s, settings.input_device
    )
    if samples is None:
        print("[Client] No speech heard.")
        return
    play_chime(DONE_CHIME, settings.output_device)

    _drain(conn.inbox)  # discard anything left over from an earlier, timed-out turn
    if not conn.send_audio(to_wav_bytes(samples)):
        print("[Client] Not connected to the server.")
        speak_locally("I can't reach the server right now.")
        return

    deadline = time.monotonic() + settings.reply_timeout_s
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            event = conn.inbox.get(timeout=remaining)
        except queue.Empty:
            break
        if event.get("type") == "transcript":
            print(f"[You] {event.get('text', '')}")
        if event.get("type") == "disconnected":
            speak_locally("I lost the connection to the server.")
            return
        if event.get("type") in FINAL_EVENTS:
            _play_event(event, settings)
            return
    print("[Client] Timed out waiting for the server.")
    play_chime(ERROR_CHIME, settings.output_device)


def run(settings: ClientSettings) -> None:
    print("[Client] Loading models...")
    preload_vad()
    conn = ServerConnection(settings.server_url, settings.token)
    conn.start()

    triggered = threading.Event()
    stop_wake_word = listen_for_wake_word(triggered.set, model_path=settings.wake_word_model_path)
    print("\n>>> Say the wake word... (Ctrl+C to stop) <<<\n")

    try:
        while True:
            if triggered.wait(timeout=0.2):
                triggered.clear()
                print("[Client] Wake word detected!")
                # Release the mic before recording; the short pause lets the
                # audio driver settle (see plugins/voiceassistant.py).
                stop_wake_word()
                time.sleep(0.1)
                try:
                    handle_turn(conn, settings)
                except Exception as exc:
                    print(f"[Client] Turn failed: {exc}")
                stop_wake_word = listen_for_wake_word(
                    triggered.set, model_path=settings.wake_word_model_path
                )
                continue

            # Anything the server sends between turns (e.g. a late reply, or
            # reminders in Phase 2) is played with the wake word paused so the
            # speaker can't trigger it.
            try:
                event = conn.inbox.get_nowait()
            except queue.Empty:
                continue
            if event.get("type") in ("reply", "error"):
                stop_wake_word()
                _play_event(event, settings)
                stop_wake_word = listen_for_wake_word(
                    triggered.set, model_path=settings.wake_word_model_path
                )
    except KeyboardInterrupt:
        print("\n[Client] Shutting down...")
    finally:
        stop_wake_word()
        conn.close()


if __name__ == "__main__":
    run(load_client_settings())
