from __future__ import annotations

import threading
from typing import Callable

from plugins.sst import transcribe_continuously_offline, preload_sst_models


# How long to keep the microphone open waiting for you to start speaking after you press Enter
COMMAND_TIMEOUT_SECONDS = 30.0

def run(on_command: Callable[[str], None] | None = None) -> None:
    on_command = on_command or (lambda text: print(f"Command: {text}"))
    preload_sst_models()

    print("\n>>> Press Enter to talk, Ctrl+C to stop. <<<\n")

    try:
        while True:
            input()

            command_captured = threading.Event()

            def _on_transcript(text: str) -> None:
                on_command(text)
                command_captured.set()

            print("[Main] Booting up speech-to-text engine...")
            stop_transcribing = transcribe_continuously_offline(_on_transcript)

            print(f"[Main] Listening for command (timing out in {COMMAND_TIMEOUT_SECONDS}s)...")
            command_captured.wait(timeout=COMMAND_TIMEOUT_SECONDS)

            if not command_captured.is_set():
                print("[Main] Timed out: No speech detected.")
            else:
                print("[Main] Command successfully processed.")

            print("[Main] Stopping speech-to-text microphone stream...")
            stop_transcribing()

            print(">>> Press Enter to talk <<<\n")

    except (KeyboardInterrupt, EOFError):
        print("\n[Main] Stopped.")

if __name__ == "__main__":
    run()
