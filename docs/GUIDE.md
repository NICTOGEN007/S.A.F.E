# S.E.C.U.R.E: the complete guide

Everything in one place: what each command does, how a question travels
through the code, what every file is for, and how to change or extend it.
The other pages in `docs/` go deeper on single topics; they're linked where
they matter.

Commands are written as `venv/bin/python -m ...` so they work the same in
bash and fish without activating the venv. If you've activated it
(`source venv/bin/activate.fish` in fish), plain `python -m ...` works too.

**Contents**

1. [What it is](#1-what-it-is)
2. [Setting it up](#2-setting-it-up)
3. [Every command](#3-every-command)
4. [How one question flows through the code](#4-how-one-question-flows-through-the-code)
5. [The main ideas in the code](#5-the-main-ideas-in-the-code)
6. [Every file](#6-every-file)
7. [Configuration (`secure.config` and `.env`)](#7-configuration-secureconfig-and-env)
8. [Files it creates](#8-files-it-creates)
9. [Changing and extending it](#9-changing-and-extending-it)
10. [When something's wrong](#10-when-somethings-wrong)

---

## 1. What it is

A personal voice assistant in two halves:

- **The client** listens for your wake word, records what you say, and plays
  the answer. It's meant for a Raspberry Pi, but runs on any computer with a
  mic and speaker (`pi_client/`).
- **The server** turns your speech into text, asks the AI model, turns the
  answer back into speech, and keeps your memory, notes and reminders
  (`server/`). It's meant for a VPS, but can run on the same computer as the
  client.

They talk over one WebSocket connection. The AI model can be local (Ollama,
free) or a cloud API (Claude, OpenAI...). Speech-to-text, text-to-speech, web
search and notifications are also swappable "providers", chosen in
`secure.config` without changing code.

```
 ┌──────────────── client (Pi or your PC) ─────────────────┐        ┌──────────────────── server (VPS or your PC) ──────────────────────┐
 │                                                         │        │                                                                   │
 │  wake word ──► recorder ──► audio chunks ───────────────┼──WS───►│  speech-to-text ──► agent ──► AI model ◄──► tools                 │
 │  (custom_cnn)   (silero VAD)  sent while you talk        │        │  (Deepgram)          │        (Ollama)       (memory, search,     │
 │                                                         │        │                      │                       spending)           │
 │  speaker ◄── reply player ◄── sentence + WAV ◄──────────┼──WS────┤  text-to-speech ◄── sentence splitter                            │
 │  (sounddevice)  (plays in order, interruptible)         │        │  (Piper)                                                          │
 └─────────────────────────────────────────────────────────┘        │  reminder scheduler ──► announcement to client + Telegram          │
                                                                    └───────────────────────────────────────────────────────────────────┘
```

What it can do:

- Answer questions, briefly and in plain spoken English.
- Remember facts about you on its own ("my sister is Aisha"), take notes, and
  set reminders. **It always reads a reminder back and waits for your "yes"
  before saving it.**
- Search the web for news, weather and anything recent.
- Speak the answer sentence by sentence while it's still being written, so
  you hear the start quickly.
- Stop talking when you say the wake word over it, and listen again.
- Keep track of what paid services cost and stop at daily and monthly limits.

There's also the original fully offline assistant (`main.py` and `plugins/`),
which still works on its own; see the bottom of the [README](../README.md).

---

## 2. Setting it up

This is for one computer running both halves (e.g. a Linux desktop). For a
real Pi + VPS setup, follow [remote-assistant.md](remote-assistant.md).

**1. Python environment** (Python 3.12, using [uv](https://docs.astral.sh/uv/)):

```bash
uv venv --python 3.12 venv
uv pip install --python venv/bin/python -r server/requirements.txt -r pi_client/requirements.txt
```

A uv venv has no `pip` inside it: always install with `uv pip install --python venv/bin/python ...`.

**2. The local AI model** (details in [local-llm.md](local-llm.md)):

```bash
sudo pacman -S ollama-cuda            # NVIDIA; ollama-rocm for AMD, ollama for CPU only
sudo systemctl edit ollama            # add OLLAMA_CONTEXT_LENGTH=8192 and OLLAMA_KEEP_ALIVE=-1
sudo systemctl enable --now ollama
ollama pull qwen2.5:7b
```

Only use the background service; don't also run `ollama serve` by hand.
Each one keeps its own folder of models, so a model pulled through one is
invisible to the other.

**3. Secrets** in `.env` (copy `.env.example`):

```bash
cp .env.example .env
venv/bin/python -c "import secrets; print(secrets.token_urlsafe(32))"   # paste as ASSISTANT_TOKEN
```

Also set `DEEPGRAM_API_KEY` (speech-to-text). Everything else is optional.

**4. `secure.config`** for one machine:

```toml
[client]
server_url = "ws://127.0.0.1:8765/ws"

[client.wake_word]
provider = "keyboard"     # press Enter to talk, until you've trained a wake word
```

**5. Check each part, then run:**

```bash
venv/bin/python -m tools.check_setup
./start.sh --text          # type to it first
./start.sh                 # then talk to it
```

---

## 3. Every command

### Running it

| Command | What it does |
|---|---|
| `./start.sh` | Starts the server in the background, waits until it's ready, then runs the voice client in this terminal. Ctrl+C stops both. |
| `./start.sh --text` | Same, but you type instead of talking. Replies are printed with timings and saved to `reply.wav`. |
| `./start.sh --server` | Server only, showing its log (for when the client runs on a Pi). |
| `./start.sh --check` | Runs `tools.check_setup` before starting. |
| `./start.sh --timing` | Prints how long each step takes, from both the client and the server, plus a summary per question. Combine with `--text`. |
| `./start.sh --debug` | The server log (`data/logs/server.log`) shows what was heard, asked, answered and spoken, with timings. It contains what you said, so don't leave it on. |
| `./start.sh --help` | Lists these options. |
| `SECURE_HOST=0.0.0.0 SECURE_PORT=9000 ./start.sh --server` | Listen on another address or port (the client's `server_url` must match). |
| `venv/bin/python -m pi_client.main` | Runs just the voice client (on the Pi). |
| `venv/bin/uvicorn server.app:create_app --factory --host 127.0.0.1 --port 8765` | Runs just the server (what the VPS's systemd service runs). |

`start.sh` refuses to start when the venv or `.env` is missing, when the
config uses Ollama and it isn't running, or when a server is already
running on that port. If the server crashes while starting, it prints the
end of the log.

### Testing one part at a time: `tools.debug`

These run a single component straight from `secure.config` and `.env`,
without the server. Audio is saved in `data/debug/`. Full guide:
[debugging.md](debugging.md).

| Command | What it does |
|---|---|
| `venv/bin/python -m tools.debug llm "question"` | Asks the AI model. Shows the answer as it streams, every tool call and its result, time to first words, token counts and the cost. |
| `venv/bin/python -m tools.debug llm` | Chat mode: type several messages; the conversation is kept. |
| `... llm --real-memory` | Uses your real memory files (and saves to them). By default it uses an empty scratch memory, so tests don't fill yours with junk. |
| `... llm --no-tools` | Plain chat: no memory, search or other tools. |
| `... llm --show-prompt` | Also prints the full system prompt and messages sent to the model. |
| `venv/bin/python -m tools.debug tts "text"` | Speaks the text with the configured text-to-speech, shows how long it took, plays it and saves `data/debug/tts.wav`. Without text: type several. `--no-play` only saves. |
| `venv/bin/python -m tools.debug stt` | Records you from the mic, saves `data/debug/stt-input.wav`, and prints what speech-to-text heard. |
| `venv/bin/python -m tools.debug stt file.wav` | Transcribes a WAV file. |
| `venv/bin/python -m tools.debug stt --say "text"` | Makes the audio with text-to-speech, then transcribes it (no mic needed). |
| `... stt --stream` | Uses the live mode the server uses while you talk, and shows how soon after you stop the text is ready. |
| `venv/bin/python -m tools.debug search "query"` | Runs a web search and lists the results. |
| `venv/bin/python -m tools.debug notify "text"` | Sends a test notification (e.g. to Telegram). |
| `venv/bin/python -m tools.debug mic` | Records one command the way the client does after the wake word, then plays it back. |
| `venv/bin/python -m tools.debug speaker [file.wav]` | Plays the three cues (and a WAV file if given). |
| `venv/bin/python -m tools.debug wake` | Prints a line every time the wake word is heard. Ctrl+C stops. |

Options for every `tools.debug` command:

| Option | Meaning |
|---|---|
| `--provider NAME` | Use another provider this once, e.g. `stt --provider groq`. |
| `--set KEY=VALUE` | Change one of its options this once (repeatable), e.g. `llm --set model=llama3.1:8b`. Values are read like in `secure.config`: numbers, `true`/`false`, text. |
| `-v` | Detailed logs and full error tracebacks. |

### Checking and monitoring

| Command | What it does |
|---|---|
| `venv/bin/python -m tools.check_setup` | Quick pass over everything: settings, prices, the AI model, web search, text-to-speech, and speech-to-text (by transcribing what text-to-speech just said). Exits with an error if anything fails. |
| `... check_setup --notify` | Also sends a test notification. |
| `... check_setup --search` | Also tests Claude's built-in web search (costs about 3 cents). |
| `venv/bin/python -m tools.usage` | Estimated spending for the last 7 days and this month, by category (AI, speech-to-text, text-to-speech, search). |
| `venv/bin/python -m tools.usage --days 30` | The same for the last 30 days. |
| `tail -f data/logs/server.log` | Follows the server log when started with `start.sh`. |

### Talking to the server without a mic: `tools.text_client`

The server must be running (e.g. `./start.sh --server`).

| Command | What it does |
|---|---|
| `venv/bin/python -m tools.text_client "hello"` | Sends one typed question. Prints each sentence with the time it arrived, and saves the spoken reply to `reply.wav`. |
| `venv/bin/python -m tools.text_client` | Interactive: type several questions (Ctrl+D quits). |
| `... text_client --wav question.wav` | Sends a recording as if you'd spoken it (tests speech-to-text through the server). |
| `... --url wss://assistant.example.com/ws` | Talks to a remote server instead of the local one. |
| `... --out answer.wav` | Where to save the reply's audio. |

### Training the wake word

Run on the machine whose mic you'll use. It learns your voice saying your
chosen word.

| Command | What it does |
|---|---|
| `venv/bin/python plugins/wake_word.py record positive 25` | Records 25 samples of you saying the wake word (press Enter before each). |
| `venv/bin/python plugins/wake_word.py record negative 50` | Records 50 samples of anything else: silence, background noise, other words. |
| `venv/bin/python plugins/wake_word.py train` | Trains the model and writes `wake_word_model.pt`. |
| `venv/bin/python plugins/wake_word.py listen` | Tests it: prints each detection. (`tools.debug wake` does the same through the client's settings.) |

Then set `[client.wake_word] provider = "custom_cnn"`. Too many false
triggers → raise `threshold` (0.85 by default); missed → lower it or
record more samples.

### The AI model (Ollama)

| Command | What it does |
|---|---|
| `ollama list` | Models installed in the running Ollama. The name in `[llm.ollama] model` must match one exactly. |
| `ollama pull qwen2.5:7b` | Downloads a model. |
| `ollama ps` | What's loaded right now and whether it's on the GPU or the CPU (run it while it answers). |
| `systemctl status ollama` | Whether the service is running. |
| `journalctl -u ollama -n 50` | Its log (e.g. out-of-memory errors). |

### Development

| Command | What it does |
|---|---|
| `uv pip install --python venv/bin/python -r requirements-dev.txt` | Test tools. |
| `venv/bin/python -m pytest` | Runs the test suite (no network, no API keys, no audio hardware needed: everything external is faked). |
| `venv/bin/python -m pytest tests/test_streaming.py -k ollama` | Runs some of the tests. |

### Deploying on a VPS and a Pi

| Command | What it does |
|---|---|
| `sudo cp deploy/secure-server.service /etc/systemd/system/ && sudo systemctl enable --now secure-server` | Runs the server at boot (VPS). |
| `journalctl -u secure-server -f` | Follows its log. |
| `sudo cp deploy/secure-pi.service /etc/systemd/system/ && sudo systemctl enable --now secure-pi` | Runs the client at boot (Pi). |
| `deploy/Caddyfile` | HTTPS in front of the server (`wss://`); edit the domain first. |

Full walkthrough: [remote-assistant.md](remote-assistant.md).

### Environment variables

| Variable | Meaning |
|---|---|
| `SECURE_CONFIG` | Use another config file instead of `secure.config`. |
| `SECURE_TIMING=1` | Print timings (what `start.sh --timing` sets). Works for any command, e.g. `SECURE_TIMING=1 venv/bin/python -m pi_client.main`. |
| `SECURE_LOG_LEVEL=DEBUG` | Server log level (what `start.sh --debug` sets). |
| `SECURE_HOST`, `SECURE_PORT` | Where `start.sh` runs the server. |

---

## 4. How one question flows through the code

Following "remind me to call mum at five" from your mouth to the speaker.

### On the client (`pi_client/`)

1. **Waiting for the wake word.** `VoiceClient.run()` in `pi_client/main.py`
   starts the wake word detector (`providers/wake_word/custom_cnn.py`, which
   uses the neural network in `plugins/wake_word.py`). It listens on a
   background thread, scoring the last 1.2 seconds of audio ten times a
   second. When the score passes `threshold`, it sets the `triggered` event.
2. **Handing over the microphone.** Only one thing can use the mic at a
   time, so the detector is stopped (`release_mic`) before recording.
3. **Recording.** `handle_turn()` plays the "listening" cue and calls the
   recorder (`providers/recorder/silero_vad.py`). The Silero voice-activity
   model decides when speech starts and when you've stopped (after `pause_s`
   of silence). From the moment you start talking, each 32 ms piece of audio
   goes to the server immediately (`audio_start`, then binary chunks), so
   the server can transcribe while you're still speaking.
4. **Done talking.** The client sends `audio_end`, then plays the "done" cue.
5. **Receiving the answer.** `_receive_reply()` reads messages from
   `connection.py`, which runs the WebSocket on its own thread and puts
   events in an inbox queue. Each `reply_chunk` (one sentence plus its WAV)
   goes to `ReplyPlayer` (`reply_player.py`), which plays sentences in order
   on another thread while more are still arriving.
6. **Interrupting.** As soon as the first sentence arrives, the wake word
   detector is started again. If you say the wake word, the client stops
   playback, sends `cancel`, and starts a new turn. Leftover sentences from
   the old answer are ignored until the server confirms with `cancelled`.

If the server can't be reached, the client says so with its offline voice
(`providers/fallback_voice/`).

### On the server (`server/`)

7. **The connection.** `server/app.py` accepts the WebSocket only with the
   right `ASSISTANT_TOKEN`. Each request runs as its own asyncio task, so
   the connection keeps reading and can act on a `cancel` mid-answer.
8. **Spending check.** If a daily or monthly limit is reached, the server
   answers with a short notice (spoken offline by the client) and calls no
   paid service.
9. **Speech-to-text.** `handle_stream()` feeds the chunks to the provider's
   `transcribe_stream` (Deepgram's live WebSocket in
   `providers/stt/deepgram.py`) as they arrive, so the text is ready almost
   the moment you stop. Providers without live mode get the whole recording
   at the end. The text goes back to the client as `transcript`.
10. **The agent.** `Agent.reply()` (`server/agent.py`) builds the request:
    - the system prompt (voice-assistant rules, the memory instructions, web
      search instructions...),
    - your saved facts (all of them, every time),
    - today's conversation so far (the last `history_turns` turns),
    - your message, stamped with the current date and time so "at five" and
      "tomorrow" can be resolved.
11. **The AI model.** The provider (`providers/llm/openai_compatible.py` for
    Ollama) sends this with the list of tools and streams the answer back.
    If the model calls a tool, here `create_reminder`, the provider runs it
    through `ToolRunner` (`server/tooling.py`) and sends the result back to
    the model, repeating until it gives a final answer. For a reminder, the
    model first reads back the text and time and asks you to confirm; only
    after your "yes" (the next turn) does it call `create_reminder`.
12. **Tools.** Memory tools are in `server/memory/tools.py` and store data
    through `server/memory/store.py` into JSON files. Web search and
    spending are in `server/assistant_tools.py`.
13. **Sentence by sentence.** Each piece of text the model writes goes to
    `ReplySpeaker` (`server/speech_stream.py`). Its `SentenceSplitter` cuts
    the text into sentences; each finished sentence is turned into speech
    (`providers/tts/piper.py`) and sent as `reply_chunk` + WAV while the
    model is still writing the next. When everything has been sent:
    `reply_end`.
14. **Saving.** The exchange is added to today's conversation. Each AI
    request's tokens, the speech-to-text seconds, the characters spoken and
    the searches are added to `data/usage.json` with their estimated cost.

### Reminders, later

15. `ReminderScheduler` (`server/reminders.py`) checks every 15 seconds for
    due reminders. A due reminder is spoken on every connected client as an
    `announcement` and sent through the notifier (Telegram, if configured),
    so you get it even when the Pi is off. Reminders that came due while
    the server was down are delivered when it starts, marked as missed.
    Daily and weekly reminders are rescheduled.

---

## 5. The main ideas in the code

### Providers and registries

Every swappable part has:

- an interface in its folder's `base.py` (e.g. `server/providers/stt/base.py`:
  `async transcribe(wav_bytes) -> str`),
- one file per implementation (`deepgram.py`, `groq`...),
- a short name in a registry (`server/providers/__init__.py`,
  `pi_client/providers/__init__.py`).

`core/registry.py` turns `provider = "deepgram"` plus the `[stt.deepgram]`
table into an object: it imports the class only when it's chosen (so you only
install packages for what you use), passes the table's keys as keyword
arguments, and injects shared things the class asks for by parameter name
(e.g. `http`, the server's shared HTTP client). A misspelled option or a
missing key stops startup with a message saying what's wrong.

`provider = "my_module:MyClass"` loads your own class without touching the
registry. Placeholder providers (`core/placeholder.py`) exist for services
not written yet; choosing one stops startup and names the file to fill in.

### Configuration and secrets

`core/config.py` reads `secure.config` (TOML) and loads `.env` into the
environment. The config holds no secrets: options ending in `_env` name the
environment variable that holds the secret (e.g. `api_key_env =
"DEEPGRAM_API_KEY"`). `server/settings.py` and `pi_client/settings.py` turn
their sections into typed, validated settings; `server/components.py` builds
the server's providers.

### The agent and tools

`server/agent.py` is the only place that knows about prompts, memory and
time; it doesn't know which AI model it's talking to. A tool is a `ToolSpec`
(name, description, JSON schema of its arguments) plus an async handler
(`server/tooling.py`). The AI provider translates tool specs into its API's
format and calls `run_tool(name, args)` when the model asks; that's all a
provider needs to do for memory and search to work.

A tool refusing a request (e.g. "no reminder with id r9") raises
`ToolError`; the message goes back to the model, which can correct itself or
tell you.

### Memory

Four JSON files in `data/memory/` (see [memory.md](memory.md)):
`facts.json`, `notes.json`, `reminders.json`, `conversation.json`.
`server/memory/jsonfile.py` writes them atomically (write a temporary file,
then rename), so a crash can't leave a half-written file, and re-reads a
file when you've edited it by hand. A file with a syntax error is never
overwritten; the server reports it instead. The conversation starts fresh
each day at `day_starts_at`.

### Streaming

Two things stream, so you wait less:

- **Your voice → server**: audio is sent while you talk and transcribed live.
- **Answer → you**: the model's text is split into sentences; each is spoken
  and sent as soon as it's complete.

Interruption is the `cancel` message: the server cancels the request's task,
saves what was already said to the conversation (marked as interrupted), and
replies `cancelled`. `Device.send_spoken` (`server/devices.py`) makes sure a
sentence's text and audio are always sent together, even when cancelled.

### The WebSocket protocol

| Direction | Message | Meaning |
|---|---|---|
| client → server | binary WAV | one whole recording |
| client → server | `{"type": "audio_start", "sample_rate": 16000}` + binary PCM chunks + `{"type": "audio_end"}` | audio streamed while you talk |
| client → server | `{"type": "audio_abort"}` | it wasn't speech after all |
| client → server | `{"type": "text", "text": "..."}` | a typed question |
| client → server | `{"type": "cancel"}` | stop the current answer |
| server → client | `transcript` | what it heard |
| server → client | `empty` | nothing intelligible |
| server → client | `reply_chunk` (+ WAV) | one sentence of the answer |
| server → client | `reply_end` | the answer is complete |
| server → client | `reply` (+ WAV) | a whole answer at once (streaming off, or a spending-limit notice) |
| server → client | `cancelled` | the interrupted answer has stopped |
| server → client | `announcement` (+ WAV) | unprompted, e.g. a due reminder |
| server → client | `error` | the request failed |

The authoritative description is the docstring at the top of `server/app.py`.

### Spending caps

`server/budget.py` estimates the cost of everything paid from the prices in
`[budget.prices]` (per million tokens per model, per minute of speech, per
1,000 characters spoken, per search) and keeps daily totals in
`data/usage.json`. You get a notification at `warn_at_percent` of a limit and
when it's reached; at the limit the assistant stops answering questions but
still delivers reminders. A local model has zero prices, so only speech and
search cost anything. You can ask it "how much have you spent today?". See
[search-and-budget.md](search-and-budget.md).

### Debugging aids

- `tools/debug.py`: run one component on its own (section 3).
- `core/timing.py`: with `SECURE_TIMING=1`, `timing.begin()` starts a
  stopwatch per request (server) or turn (client), `timing.mark()` prints a
  step with the time since the start, and `summary()` prints how long each
  stage took. The server's marks are in `app.py`, `agent.py`, `tooling.py`,
  `speech_stream.py` and the AI providers; the client's are in
  `pi_client/main.py`.
- Server log: INFO by default (connections, tool names, errors; never what
  you said); DEBUG adds the content and timings.

---

## 6. Every file

```
secure.config            all settings: which provider for each part, and their options (no secrets)
.env.example             template for .env: API keys and the device token
start.sh                 runs the server and the client together on one machine
main.py, plugins/        the original fully offline assistant (still works on its own)
  plugins/wake_word.py     record samples, train and run the custom wake word network
  plugins/sst.py           offline speech-to-text (faster-whisper) used by main.py
  plugins/tts.py           offline text-to-speech used by main.py
  plugins/voiceassistant.py  the offline assistant's main loop
deploy/                  systemd units for the server and the Pi, and the Caddy config for HTTPS
data/                    created at runtime: memory, spending, voices, logs (never committed)
```

### `core/`: shared by the server and the client

| File | Purpose |
|---|---|
| `config.py` | Loads `secure.config` and `.env`; `provider_choice()` finds a component's provider and options; `require_env()` reads a secret with a clear error. |
| `registry.py` | `Registry`: provider names → classes, lazy imports, option checking, dependency injection. `ConfigError` for anything misconfigured. |
| `placeholder.py` | Base for providers not written yet. |
| `timing.py` | The `--timing` stopwatches and prints. |

### `server/`

| File | Purpose |
|---|---|
| `app.py` | The FastAPI app: WebSocket endpoint, protocol, request tasks, cancel, `/health`. `create_app()` wires everything from the config. |
| `agent.py` | Builds the prompt, calls the AI model, handles failures, refusals and interruptions, saves the conversation, records spending. |
| `tooling.py` | `Tool`, `ToolRunner` (runs tool calls safely), `ToolError`. |
| `assistant_tools.py` | The `web_search` and `get_spending` tools and their instructions to the model. |
| `memory/store.py` | `MemoryStore`: facts, notes, reminders and the conversation, with limits and the daily reset. |
| `memory/tools.py` | The memory tools the model can call, and the instructions telling it when to use them. |
| `memory/jsonfile.py` | Safe JSON file reading and writing. |
| `reminders.py` | `ReminderScheduler`: delivers due reminders. |
| `speech_stream.py` | `SentenceSplitter` and `ReplySpeaker`: sentence-by-sentence speech. `pcm_to_wav()`. |
| `devices.py` | `Device` (one connected client) and `DeviceHub` (all of them, for announcements). |
| `budget.py` | Prices, cost estimates, daily/monthly limits and notices. |
| `settings.py` | `ServerSettings` from the config; builds the memory store and the budget. |
| `components.py` | Builds the chosen AI, speech-to-text, text-to-speech, notification and search providers. |
| `providers/llm/` | `claude.py` (Claude API, streaming, built-in web search, fallbacks), `openai_compatible.py` (OpenAI-style APIs and `OllamaLLM`), `echo.py` (repeats you, for testing), `gemini.py` (placeholder). |
| `providers/stt/` | `deepgram.py` (with live streaming), `openai.py` (also Groq), `google_web.py`, `faster_whisper.py`, and placeholders. |
| `providers/tts/` | `piper.py` (free, local), `openai.py`, `none.py` (client speaks offline), and placeholders. |
| `providers/search/` | `duckduckgo.py`, `tavily.py`, `brave.py`, `searxng.py`, and placeholders; `base.py` has `SearchResult`. |
| `providers/notify/` | `telegram.py`, `console.py` (log only), `whatsapp.py` (placeholder). |
| `requirements.txt` | The server's packages. |

### `pi_client/`

| File | Purpose |
|---|---|
| `main.py` | `VoiceClient`: the wake word → record → send → play loop, interruption, announcements. |
| `connection.py` | The WebSocket on a background thread with automatic reconnection; merges each message with the audio that follows it. |
| `reply_player.py` | Plays an answer's sentences in order while more arrive; stops instantly when interrupted. |
| `settings.py` | `ClientSettings` and building the client's providers. |
| `providers/wake_word/` | `custom_cnn.py` (your trained model), `keyboard.py` (press Enter), placeholders for openWakeWord and Porcupine. |
| `providers/recorder/` | `silero_vad.py` (records until you stop talking, can stream), `fixed_duration.py`, `wav.py` (audio conversion). |
| `providers/player/` | `sounddevice_player.py` (cues and WAV playback), `none.py`. |
| `providers/fallback_voice/` | `pyttsx3_voice.py` (offline voice for when the server can't speak), `print_voice.py`. |
| `requirements.txt` | The client's packages. |

### `tools/`

| File | Purpose |
|---|---|
| `debug.py` | Run one component on its own. |
| `check_setup.py` | Check every configured provider. |
| `text_client.py` | Talk to the server by typing, or with a WAV file. |
| `usage.py` | Spending report. |

### `tests/`

| File | Covers |
|---|---|
| `fakes.py`, `conftest.py` | Fake providers and shared fixtures. |
| `test_server.py` | The WebSocket protocol, auth, errors. |
| `test_memory.py` | Memory store, tools, reminders, the scheduler. |
| `test_providers.py` | Registry, config, each provider's requests (against fake HTTP). |
| `test_search_budget.py` | Web search tools and spending caps. |
| `test_streaming.py` | Sentence streaming, interruption, Claude and Ollama streaming, the client's playback. |
| `test_live_audio.py` | Streaming audio from the client and live speech-to-text. |
| `test_debug_tool.py` | `tools.debug` and the timing prints. |

---

## 7. Configuration (`secure.config` and `.env`)

`secure.config` is commented line by line; this is the map. For every
component, `provider = "..."` picks the implementation, and the table named
after it (`[stt.deepgram]`) holds its options. Unused tables are ignored.

| Section | What it controls |
|---|---|
| `[server]` | `timezone` (used for "tomorrow at 3"; set yours, e.g. `"Asia/Kolkata"`), `stream_replies`, `max_audio_bytes`, `token_env`. |
| `[assistant]` | `name`, `history_turns` (how much of today's chat the AI sees), `system_prompt` (replace the built-in one). |
| `[memory]` | Where the files go, `day_starts_at`, limits on facts and notes. |
| `[reminders]` | `max_pending`, `check_interval_s`. |
| `[llm]` | The AI model: `ollama`, `claude`, `openai_compatible`, `echo`. Options: model, `max_tokens`, `timeout_s`, `temperature`, `tools`, `stream`. |
| `[stt]` | Speech-to-text: `deepgram`, `openai`, `groq`, `google_web`, `faster_whisper`. |
| `[tts]` | Text-to-speech: `piper` (`voice`, `speed`, `volume`), `openai`, `none`. |
| `[notify]` | Where reminders are also sent: `telegram`, `console`. |
| `[search]` | Web search: `duckduckgo`, `tavily`, `brave`, `searxng`, `builtin` (Claude only), `none`; `max_results`. |
| `[budget]` | `enabled`, `daily_usd`, `monthly_usd` (0 = no limit), `warn_at_percent`, and `[budget.prices]`. |
| `[client]` | `server_url`, `token_env`, `reply_timeout_s`, `interrupt_with_wake_word`, `stream_audio`. |
| `[client.wake_word]` | `custom_cnn` (`model_path`, `threshold`, `cooldown_s`, `device`), `keyboard`. |
| `[client.recorder]` | `silero_vad` (`vad_threshold`, `pause_s`, `listen_timeout_s`, `max_utterance_s`, `device`), `fixed_duration`. |
| `[client.player]` | `sounddevice` (`device`, `cue_volume`, `cues`), `none`. |
| `[client.fallback_voice]` | `pyttsx3`, `print`. |

`.env` holds secrets only (`.env.example` lists them all):

| Variable | Needed for |
|---|---|
| `ASSISTANT_TOKEN` | Always: the shared password between client and server (32+ characters). |
| `DEEPGRAM_API_KEY` | `[stt] provider = "deepgram"` |
| `ANTHROPIC_API_KEY` | `[llm] provider = "claude"` |
| `OPENAI_API_KEY`, `GROQ_API_KEY` | Those providers |
| `TAVILY_API_KEY`, `BRAVE_API_KEY` | Those search providers |
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` | Telegram notifications |

---

## 8. Files it creates

All under `data/` (ignored by git):

| Path | What | Safe to delete? |
|---|---|---|
| `data/memory/*.json` | Your facts, notes, reminders and today's conversation. Personal: keep private and backed up. | Only if you want it to forget everything. |
| `data/usage.json` | Spending per day (400 days kept). | Yes (resets the totals). |
| `data/voices/` | Downloaded Piper voices. | Yes (downloaded again on start). |
| `data/logs/server.log` | The server log when started by `start.sh`. | Yes. |
| `data/debug/` | Audio saved by `tools.debug`. | Yes. |
| `reply.wav` | The last reply saved by `tools.text_client`. | Yes. |
| `wake_word_model.pt`, `wake_word_data/` | Your trained wake word and its samples. | Only if you'll retrain. |

---

## 9. Changing and extending it

| You want to... | Do this |
|---|---|
| Use another AI model, voice or speech-to-text | Change `provider` / options in `secure.config` and restart. Try it first with `tools.debug ... --provider X --set key=value`. |
| Change how it talks | `[assistant] system_prompt`, or `SYSTEM_PROMPT` in `server/agent.py`. |
| Add a service that isn't supported | Write a class with the methods in that folder's `base.py` and select it with `provider = "my_module:MyClass"`, or add it to the registry. See [providers.md](providers.md). |
| Give the AI a new ability | Write a `Tool(ToolSpec(name, description, schema), handler)` (see `server/assistant_tools.py` for small examples) and add it in `build_agent()` in `server/app.py`. The handler gets the arguments as a dict and returns text for the model; raise `ToolError` to refuse. |
| Make it remember something new | Add a method to `MemoryStore` and a tool for it in `server/memory/tools.py`; see [memory.md](memory.md). |
| Run on a Pi + VPS | [remote-assistant.md](remote-assistant.md). |

After any change, run `venv/bin/python -m pytest`.

---

## 10. When something's wrong

1. `venv/bin/python -m tools.check_setup` shows which part fails.
2. `venv/bin/python -m tools.debug <part> -v` tests that part alone with full errors.
3. `./start.sh --timing` shows where the time goes if it's slow.
4. `./start.sh --debug` and `data/logs/server.log` if every part works alone
   but not together.

| Symptom | Likely cause |
|---|---|
| "Sorry, I'm having trouble thinking right now" | The AI model request failed. `tools.debug llm -v` shows why. With Ollama: `404` = model not installed under that name (`ollama list`, `ollama pull ...`); connection refused = Ollama isn't running. |
| `fish: Unknown command: pip` | uv venvs have no pip: `uv pip install --python venv/bin/python ...`. |
| "Wake word model ... not found" | Train it (section 3), or use `provider = "keyboard"`. |
| "Didn't catch that" every time | Check the mic with `tools.debug mic` and the transcript with `tools.debug stt`. |
| Slow answers | `./start.sh --timing`; see "Finding what's slow" in [debugging.md](debugging.md). |
| It never answers about recent news | Web search is off or failing: `tools.debug search "news"`. |
| It stopped answering, says a limit was reached | Spending cap: `tools.usage`; raise `[budget] daily_usd` or wait for tomorrow. |
| Reminders don't arrive | The server must be running at that time; `[server] timezone` must be yours. |

More: [debugging.md](debugging.md), [local-llm.md](local-llm.md).

### All the guides

| Page | About |
|---|---|
| [GUIDE.md](GUIDE.md) | This page: everything in one place. |
| [debugging.md](debugging.md) | Testing parts alone, timing, common errors. |
| [local-llm.md](local-llm.md) | Running the AI model with Ollama. |
| [providers.md](providers.md) | Swapping components, interfaces, writing your own. |
| [memory.md](memory.md) | Facts, notes, reminders, the files. |
| [search-and-budget.md](search-and-budget.md) | Web search providers, spending caps, prices. |
| [remote-assistant.md](remote-assistant.md) | Deploying on a VPS and a Raspberry Pi. |
