from __future__ import annotations

import threading
import time
from typing import Callable

from plugins.wake_word import listen_for_wake_word
from plugins.sst import transcribe_continuously_offline, preload_sst_models


# Reduced to 7 seconds so it resets faster if it doesn't hear you
COMMAND_TIMEOUT_SECONDS = 30.0

def run(
    wake_word_model_path: str = "wake_word_model.pt",
    on_command: Callable[[str], None] | None = None,
) -> None:
    on_command = on_command or (lambda text: print(f"Command: {text}"))
    preload_sst_models()
    def _handle_wake_word() -> None:
        triggered.set()

    triggered = threading.Event()
    
    print("[Main] Starting wake word listener...")
    stop_wake_word = listen_for_wake_word(_handle_wake_word, model_path=wake_word_model_path)
    print("\n>>> Listening for wake word... press Ctrl+C to stop. <<<\n")

    try:
        while True:
            if not triggered.wait(timeout=0.2):
                continue
            triggered.clear()

            print("\n========================================")
            print("[Main] WAKE WORD DETECTED!")
            print("[Main] Stopping wake word microphone stream...")
            stop_wake_word()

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
            


            print("[Main] Restarting wake word engine...")
            stop_wake_word = listen_for_wake_word(
                _handle_wake_word, model_path=wake_word_model_path
            )
            print(">>> Listening for wake word... <<<\n")
            
    except KeyboardInterrupt:
        print("\n[Main] Ctrl+C pressed. Shutting down...")
        stop_wake_word()
        print("[Main] Stopped.")

if __name__ == "__main__":
    run()