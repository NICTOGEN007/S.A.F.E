# Remote voice assistant (Pi + VPS)

The Raspberry Pi listens for your trained wake word and records what you say.
It sends the recording over an encrypted WebSocket to your VPS, which transcribes
it, asks the AI model (local or Claude), and sends back a spoken reply.

```
Raspberry Pi (pi_client/)                     VPS (server/)
┌──────────────────────────────┐   wss://    ┌─────────────────────────────┐
│ wake word  (plugins/wake_word)│  ─ WAV ──▶  │ speech-to-text (Deepgram)   │
│ record     (Silero VAD)       │             │ AI model (server/agent.py)  │
│ play reply / chimes           │  ◀─ WAV ──  │ text-to-speech (Piper,      │
└──────────────────────────────┘             │   runs on the VPS)          │
                                             └─────────────────────────────┘
```

The wake word runs on the Pi, so no audio leaves your home until it triggers.
API keys live only on the VPS. The Pi only holds the shared `ASSISTANT_TOKEN`.

**Every component is swappable** (AI model, speech-to-text, text-to-speech, wake
word, ...) from `secure.config`. See [providers.md](providers.md). Secrets go in
`.env`; `secure.config` holds no secrets.

| Path | What it is |
|---|---|
| `secure.config` | Chooses every provider and its options |
| `core/` | Config loader and the provider registry |
| `server/app.py` | FastAPI WebSocket server; the wire protocol is documented at the top |
| `server/agent.py` | Voice-style system prompt and memory; works with any AI model |
| `server/memory/` | JSON memory files and the tools the AI uses to change them |
| `server/reminders.py` | Delivers due reminders to the Pi and the notifier |
| `server/budget.py` | Spending estimate and daily/monthly caps |
| `server/assistant_tools.py` | Web search and spending tools for the AI |
| `server/providers/` | AI model, speech-to-text, text-to-speech and notification providers |
| `pi_client/main.py` | Wake word → record → send → play loop |
| `pi_client/providers/` | Wake word, recorder, speaker and offline-voice providers |
| `pi_client/connection.py` | Auto-reconnecting WebSocket |
| `tools/check_setup.py` | Tests the configured providers (Phase 0) |
| `tools/text_client.py` | Talk to the server without a Pi |
| `tools/usage.py` | Day-by-day spending report |
| `deploy/` | systemd units and Caddy (TLS) config |

## Phase 0: accounts and keys

Get keys only for the providers you choose in `secure.config`. The defaults are:

1. **AI model**: by default a free local model through Ollama, no key needed
   (see [local-llm.md](local-llm.md)). For Claude instead, set
   `[llm] provider = "claude"` and create an API key at console.anthropic.com.
2. **Deepgram** (`[stt] provider = "deepgram"`): an API key. Alternatives: `openai`,
   `groq`, or `google_web` (free, no key).
3. **Text-to-speech** needs no key: Piper runs on the VPS for free
   (`[tts] provider = "piper"`). Its voice (about 60 MB) downloads the first
   time you run `check_setup` or start the server. To use OpenAI's more natural
   paid voices instead, set `provider = "openai"` and add `OPENAI_API_KEY`.
4. **Telegram bot** (used for reminders in Phase 2):
   - Message `@BotFather` and send `/newbot`. That gives you `TELEGRAM_BOT_TOKEN`.
   - Send your new bot any message.
   - Open `https://api.telegram.org/bot<TOKEN>/getUpdates` and copy
     `message.chat.id`. That is your `TELEGRAM_CHAT_ID`.
   - Set `[notify] provider = "telegram"` in `secure.config`.
5. **Domain**: point a DNS A record (e.g. `assistant.yourdomain.com`) at the VPS.
   TLS needs a domain. A free subdomain from DuckDNS works too.

## VPS setup

```bash
# As root: a dedicated user, firewall, and Caddy for TLS
adduser --system --group --home /opt/secure secure
apt install -y python3-venv git caddy ufw
ufw allow OpenSSH && ufw allow 80,443/tcp && ufw enable
# SSH keys only: set "PasswordAuthentication no" in /etc/ssh/sshd_config

# Code and dependencies
git clone <this repo> /opt/secure && cd /opt/secure
python3 -m venv venv && venv/bin/pip install -r server/requirements.txt
cp .env.example .env && chmod 600 .env   # fill in the keys your providers need
nano secure.config                       # set timezone; pick providers
chown -R secure:secure /opt/secure

# Check the keys before going further
sudo -u secure venv/bin/python -m tools.check_setup            # add --notify to test Telegram

# Run it
cp deploy/secure-server.service /etc/systemd/system/
systemctl daemon-reload && systemctl enable --now secure-server
# Edit the domain in deploy/Caddyfile, then:
cp deploy/Caddyfile /etc/caddy/Caddyfile && systemctl reload caddy

curl https://assistant.yourdomain.com/health    # → {"status":"ok"}
```

The server listens only on `127.0.0.1:8765`. Caddy is the only way in, and it
adds HTTPS.

### Test without the Pi

```bash
venv/bin/python -m tools.text_client "what's the capital of Australia?"
venv/bin/python -m tools.text_client --wav some_recording.wav   # tests speech-to-text too
```

## Raspberry Pi setup

```bash
sudo apt install -y python3-venv libportaudio2 libsndfile1 espeak-ng
git clone <this repo> ~/S.E.C.U.R.E && cd ~/S.E.C.U.R.E
python3 -m venv venv && venv/bin/pip install -r pi_client/requirements.txt
cp .env.example .env && chmod 600 .env   # the Pi only needs ASSISTANT_TOKEN
nano secure.config                       # [client] server_url = "wss://your-domain/ws"

# Train your wake word on the Pi's own mic (see README), if you haven't already:
venv/bin/python plugins/wake_word.py record positive 25
venv/bin/python plugins/wake_word.py record negative 50
venv/bin/python plugins/wake_word.py train

venv/bin/python -m pi_client.main          # try it in the foreground first
sudo cp deploy/secure-pi.service /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now secure-pi
```

Train the wake word with the Pi's own microphone, in the room where it will
live. A model trained on a different mic usually detects poorly. Until it's trained,
set `[client.wake_word] provider = "keyboard"` and press Enter to talk.

## What you'll hear

| Sound | Meaning |
|---|---|
| Rising two-note chime | Wake word heard, speak now |
| Falling two-note chime | Got it, sending to the server |
| Low two-note tone | Didn't catch that, or the server returned an error |
| Robotic offline voice | The Pi can't reach the server |

## Faster and interruptible replies

- **Transcribed while you talk:** once you start speaking, the Pi sends your
  voice in small pieces instead of one recording at the end. With
  `[stt] provider = "deepgram"`, the server passes it straight on to
  Deepgram's live transcription, so the text is ready moments after you stop.
  - If the live connection fails, it falls back to transcribing the whole
    recording, so nothing is lost.
  - Other speech-to-text providers still work: the server collects the pieces
    and transcribes them when you stop.
  - Turn it off with `[client] stream_audio = false`.
  - Deepgram charges more per minute for live audio (see
    `[budget.prices.stt]`).
- **Sentence by sentence:** the Pi starts speaking as soon as the first
  sentence of the answer is written, while the rest is still being generated
  and turned into speech.
- **Interrupting:** say the wake word while it's talking. It stops at once
  and listens for your new command. Today's conversation keeps only the part of
  the answer that had been sent before you interrupted, marked as
  interrupted.
- **Settings:**
  - `[client] interrupt_with_wake_word`: set it to `false` if the assistant's
    own voice sets off the wake word. That can happen if it says a word that
    sounds like yours, or if the speaker sits close to the mic.
  - `[server] stream_replies`: set it to `false` to send whole replies, as
    before.
- **Checking the timing:** `python -m tools.text_client "a question"` shows
  when each sentence arrives.

## Tuning

All of these are in `secure.config`:

- **Wake word false triggers or misses**: `threshold` in
  `[client.wake_word.custom_cnn]`. Recording more negative samples (TV, talking)
  helps most.
- **Cuts you off, or waits too long**: `pause_s` and `vad_threshold` in
  `[client.recorder.silero_vad]`.
- **Slow replies**: keep `effort = "low"` in `[llm.claude]`, or try a faster
  speech-to-text such as `groq`. The wait before it starts talking is
  speech-to-text, then the AI's first sentence, then speaking that sentence.
  A web search adds a few seconds. `tools.text_client` prints the timings.

## Security notes

- `ASSISTANT_TOKEN` is compared in constant time, and wrong tokens are rejected
  before the WebSocket opens. Rotate it by changing both `.env` files.
- Recordings are processed in memory and never written to disk on the server.
- Recordings over `max_audio_bytes` (5 MB) are rejected.
- With the `claude` provider, requests use server-side refusal fallbacks
  (`server-side-fallback-2026-07-01`). If Claude declines a request, it is
  retried on a fallback model rather than failing outright.

## Memory and reminders

The assistant remembers facts about you, notes and reminders in JSON files on
the VPS, and speaks reminders on the Pi (and sends them via Telegram). See
[memory.md](memory.md).

## Web search and spending caps

The assistant searches the web for news, weather and anything recent, and stops
answering (reminders keep working) once a daily or monthly spending limit is
reached. See [search-and-budget.md](search-and-budget.md).

## Possible next steps

- Implementing more of the placeholder providers (Gemini, WhatsApp,
  ElevenLabs, ...).
