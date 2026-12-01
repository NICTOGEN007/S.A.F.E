# S.E.C.U.R.E

**New here? Read [docs/GUIDE.md](docs/GUIDE.md)**: every command, how the code
works, every file, and what to do when something's wrong.

## Remote mode (Raspberry Pi + VPS)

The assistant can also run split across two machines. A Raspberry Pi waits for
you to press Enter and records your command. A VPS transcribes it, asks
Claude, and sends back a spoken reply. Setup, deployment and the protocol are in
[docs/remote-assistant.md](docs/remote-assistant.md).

## Phone app (Android)

The Android app in [`android/`](android) talks to this same server from your
phone: speak or type, answers come back spoken or as text. The server runs on
your own PC with a GPU, and the phone reaches it over HTTPS through a DuckDNS
name. Setup, pairing and the security notes are in [docs/mobile.md](docs/mobile.md).

Every component (AI model, speech-to-text, text-to-speech, trigger, speaker)
is swappable from [`secure.config`](secure.config). The AI model runs locally
through Ollama by default ([docs/local-llm.md](docs/local-llm.md)), and Claude
is one setting away. Speech-to-text can be Deepgram, Groq, OpenAI or Google.
See [docs/providers.md](docs/providers.md).

It remembers facts about you, notes and reminders in plain JSON files you can
read and edit, and speaks reminders when they're due. See
[docs/memory.md](docs/memory.md).

It searches the web for news, weather and anything recent, and has daily and
monthly spending caps. See [docs/search-and-budget.md](docs/search-and-budget.md).

Replies are spoken sentence by sentence as they're written, and pressing Enter
while it talks interrupts it.

```bash
./start.sh                           # one machine: server + voice client together (--help for options)
./start.sh --timing                  # same, printing how long each step takes
python -m tools.check_setup          # VPS: verify API keys
python -m tools.text_client "hello"  # VPS: talk to the server without a Pi
python -m tools.usage                # VPS: what it has cost so far
python -m pi_client.main             # Pi: run the voice client
python -m tools.debug llm "hi"       # try one part alone: llm, stt, tts, search, mic, speaker, trigger
```

Something not working? [docs/debugging.md](docs/debugging.md) shows how to test
each part on its own.

The fully offline mode below still works on its own with `python main.py`.

---

# Offline mode (`python main.py`)

A lightweight voice assistant that runs entirely on this computer: press
Enter, say a command, and your code gets the text. It sends no audio to the
cloud.

* **Press Enter to talk:** no wake word, nothing listens until you ask.
* **Local speech-to-text:** `sttd` (Whisper on the GPU) or the original
  `faster-whisper` on the CPU, chosen by `[standalone] stt` in
  [`secure.config`](secure.config).
* **Voice activity detection:** `silero-vad` ignores background noise, clicks
  and static, so it only transcribes when a person is speaking.
* **Pre-loaded models:** loaded into memory at startup so the first command
  isn't slow.

## Setup

```bash
pip install torch soundfile sounddevice numpy faster-whisper silero-vad speechrecognition
# GPU (for stt = "sttd"):
pip install nvidia-cublas-cu12 nvidia-cudnn-cu12
```

```text
main.py                  your app logic goes here
plugins/voiceassistant.py  waits for Enter, then listens and transcribes
plugins/sst.py             Silero VAD + the speech-to-text engine
```

## Use

```python
from plugins.voiceassistant import run

def handle_command(text: str) -> None:
    print(f"I heard: {text}")

if __name__ == "__main__":
    run(on_command=handle_command)
```

Run `python main.py` from this folder, press Enter, and speak.

## Tuning

In `plugins/sst.py`: `PAUSE_THRESHOLD` (seconds of silence that end your
command, default 0.5), `VAD_THRESHOLD` (how sensitive it is to quiet voices;
lower is more sensitive, default 0.2), `MIN_SPEECH_DURATION_S` (the shortest
sound it accepts). In `plugins/voiceassistant.py`: `COMMAND_TIMEOUT_SECONDS`
(how long it waits for you to start speaking after you press Enter).

## How it works

`voiceassistant.py` waits for Enter, then calls `transcribe_continuously_offline`
in `sst.py`. That opens the microphone and feeds 32 ms pieces of audio to
Silero VAD. When the VAD hears you start, it collects the audio; after
`PAUSE_THRESHOLD` of silence it hands the collected audio to the speech-to-text
engine and passes the text to your `on_command`. `preload_sst_models()` loads
the models once at startup.

## License

Released under the [MIT License](LICENSE).
