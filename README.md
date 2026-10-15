# S.E.C.U.R.E

**New here? Read [docs/GUIDE.md](docs/GUIDE.md)**: every command, how the code
works, every file, and what to do when something's wrong.

## Remote mode (Raspberry Pi + VPS)

The assistant can also run split across two machines. A Raspberry Pi listens for
your trained wake word and records your command. A VPS transcribes it, asks
Claude, and sends back a spoken reply. Setup, deployment and the protocol are in
[docs/remote-assistant.md](docs/remote-assistant.md).

Every component (AI model, speech-to-text, text-to-speech, wake word, speaker)
is swappable from [`secure.config`](secure.config). The AI model runs locally
through Ollama by default ([docs/local-llm.md](docs/local-llm.md)), and Claude
is one setting away. Speech-to-text can be Deepgram, Groq, OpenAI or Google.
See [docs/providers.md](docs/providers.md).

It remembers facts about you, notes and reminders in plain JSON files you can
read and edit, and speaks reminders when they're due. See
[docs/memory.md](docs/memory.md).

It searches the web for news, weather and anything recent, and has daily and
monthly spending caps. See [docs/search-and-budget.md](docs/search-and-budget.md).

Replies are spoken sentence by sentence as they're written, and saying the wake
word while it talks interrupts it.

```bash
./start.sh                           # one machine: server + voice client together (--help for options)
./start.sh --timing                  # same, printing how long each step takes
python -m tools.check_setup          # VPS: verify API keys
python -m tools.text_client "hello"  # VPS: talk to the server without a Pi
python -m tools.usage                # VPS: what it has cost so far
python -m pi_client.main             # Pi: run the voice client
python -m tools.debug llm "hi"       # try one part alone: llm, stt, tts, search, mic, speaker, wake
```

Something not working? [docs/debugging.md](docs/debugging.md) shows how to test
each part on its own.

The fully offline mode below still works on its own with `python main.py`.

---
Here is the complete, all-in-one Markdown documentation. It contains the project overview, installation steps, configuration guide, and the deep-dive technical explanations of every file.

You can copy this entire block and save it as your README.md.

Markdown
# 🎙️ Custom Offline Voice Assistant

A lightweight, fully offline voice assistant built in Python. It features a custom-trained wake word engine and highly accurate, privacy-focused speech-to-text (SST) transcription. 

Because it runs completely on your local hardware (using PyTorch, Faster-Whisper, and Silero VAD), it requires no internet connection and sends zero audio to the cloud.

---

## ✨ Features
* **Custom Wake Word:** Train the AI to respond to *your* specific voice and *your* chosen phrase using a custom Convolutional Neural Network (CNN).
* **Fully Offline Speech-to-Text:** Uses `faster-whisper` for incredibly accurate local transcription.
* **Smart Voice Activity Detection (VAD):** Uses `silero-vad` to filter out background noise, clicks, and static so it only listens when a human is actually speaking.
* **Microphone Handoff Architecture:** Safely passes the microphone hardware back and forth between the Wake Word and SST models to prevent OS audio driver crashes.
* **Pre-loaded Models:** Caches heavy AI models in RAM at startup for zero-latency responses.

---

## ⚙️ Installation & Setup

### 1. Install Dependencies
Ensure you have Python installed, then install the required AI and audio libraries:
```bash
pip install torch librosa soundfile sounddevice numpy faster-whisper silero-vad speechrecognition
2. Project Structure
Your project directory should look like this:

Plaintext
/
├── main.py                     # Your custom app logic goes here
├── wake_word_model.pt          # Generated after training your wake word
└── plugins/
    ├── voiceassistant.py       # The manager that links Wake Word and SST
    ├── sst.py                  # Handles Silero VAD and Faster-Whisper
    └── wake_word.py            # Handles recording, training, and detecting
3. Train Your Custom Wake Word
You need to teach the AI what your wake word sounds like, and what "silence/background noise" sounds like. Run these commands from your terminal:

Record ~25 samples of you saying your wake word:

Bash
python plugins/wake_word.py record positive 25
Record ~50 samples of silence, talking normally, or typing (negative data):

Bash
python plugins/wake_word.py record negative 50
Train the AI model (this will generate wake_word_model.pt):

Bash
python plugins/wake_word.py train
🚀 Usage
Create a main.py file in your root folder to receive the text commands:

Python
from plugins.voiceassistant import run

def handle_command(text: str) -> None:
    print(f"I heard: {text}")
    
    if "turn on the lights" in text.lower():
        print("Turning on the lights!")
        # Add your custom logic here

# Start the continuous assistant loop
if __name__ == "__main__":
    run(on_command=handle_command)
Run the program:

Bash
python main.py
🎛️ Configuration & Tuning
You can tweak how the assistant behaves by modifying the global variables at the top of the plugin files.

In plugins/sst.py:

PAUSE_THRESHOLD (Default: 0.5): How many seconds of silence before the assistant decides you are done speaking.

VAD_THRESHOLD (Default: 0.2): How sensitive the microphone is to picking up human voices. Lower = more sensitive to quiet talkers.

MIN_SPEECH_DURATION_S (Default: 0.05): The shortest sound it will accept.

In plugins/voiceassistant.py:

COMMAND_TIMEOUT_SECONDS (Default: 30.0): How long the assistant will keep the microphone open waiting for you to start speaking after you trigger the wake word.

📚 Documentation: How It Works Under the Hood
Overview: The "Pass-the-Microphone" Architecture
Operating systems (Windows/Linux/macOS) usually crash if two different AI models try to grab the microphone hardware at the exact same time. To solve this, the system uses a handoff loop managed by background threads:

The Watcher: wake_word.py actively monitors the mic.

The Drop: Once triggered, it drops the mic and signals the manager.

The Listener: The manager pauses for 0.1s to let the OS clear the audio buffer, then hands the mic to sst.py.

The Transcriber: sst.py listens for human speech. When you stop speaking for 0.5s, it transcribes the text, drops the mic, and the loop restarts.

1. voiceassistant.py (The Manager)
This file controls the flow of time and hardware handoffs.

run(): An infinite loop wrapped in a try/except block.

threading.Event(): Acts as a traffic light. triggered.wait() stops the main code (red light). When the wake word hears its name, it calls triggered.set() (green light), allowing the main loop to continue.

Hardware Handoff: You will see time.sleep(0.1) between shutting down one mic stream and opening another. This 100-millisecond pause prevents audio driver kernel panics.

2. sst.py (Speech-to-Text & Silence Detection)
This file uses two models: Silero VAD (finds where the speech is) and Faster-Whisper (finds what the speech is).

Global Model Caching: preload_sst_models() loads these massive models into RAM at startup. Without this, the program would freeze for 5+ seconds after every wake word trigger.

_audio_callback: The raw sounddevice hardware hook. It must run incredibly fast, so it only copies raw audio chunks into a queue and instantly exits.

_worker(): The background thread. It pulls audio from the queue and feeds it to Silero VAD. When Silero detects human speech, it groups the audio chunks. Once Silero detects 0.5s of silence, it glues the chunks together and passes them to _transcribe().

_transcribe(): Runs the audio through Whisper, applies the MAX_NO_SPEECH_PROB anti-hallucination filter, and sends the string back to main.py.

3. wake_word.py (The Custom Neural Network)
This is a custom-trained Convolutional Neural Network (CNN). Unlike Whisper, which knows English, this AI only knows two things: "The Wake Word" (1) and "Everything Else" (0).

_extract_features(): AI cannot "hear" audio files. This function uses librosa to convert a 1.2-second audio clip into a "Log-Mel Spectrogram"—a 2D heatmap picture of frequencies over time. The AI literally performs Image Recognition on a picture of your voice.

_augment(): Because you only record ~25 clips, this function artificially creates thousands of clones of your voice by randomly shifting pitch, adding static, and altering volume to train a robust AI.

train_wake_word_model(): The PyTorch loop. It feeds "pictures" of your voice through Conv2d layers, calculates the error (BCEWithLogitsLoss), and adjusts the weights backwards using an Adam Optimizer until it learns your voice.

The Ring Buffer: Inside the live _worker(), it uses a Rolling Ring Buffer (ring = np.concatenate([ring, chunk])[-window_len:]). Instead of checking 1.2s chunks one after another (which might cut your word in half), it holds 1.2 seconds of audio but shifts forward by just 0.1 seconds at a time. It scans your voice 10 times a second to ensure the wake word is perfectly framed.