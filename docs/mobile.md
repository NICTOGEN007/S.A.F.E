# Talking to the assistant from the phone

The S.A.F.E Android app (in [`android/`](../android)) has an **Ask** tab. You
talk to it, or type, and the answer comes back spoken or as text. The assistant
itself runs on **your own PC** (the one with the GPU), so your questions never
go through a third party.

```
Phone (android/)                          Your PC with a GPU (server/)
┌────────────────────────┐   wss://      ┌──────────────────────────────┐
│ Ask tab                │  (Caddy,      │ Caddy: HTTPS + certificate   │
│  mic ─ PCM stream ───▶ │   DuckDNS)    │   │                          │
│  text ───────────────▶ │ ───────────▶  │   ▼ 127.0.0.1:8765           │
│  ◀─ spoken sentences   │               │ server/app.py                │
│  ◀─ text answers       │ ◀───────────  │  speech-to-text (GPU Whisper)│
└────────────────────────┘               │  AI model (Ollama)           │
                                         │  text-to-speech (Piper)      │
                                         └──────────────────────────────┘
```

When the PC can't be reached, the Ask tab can instead answer, and make reminders, with small models running on the phone; see
[on-device-ai.md](on-device-ai.md).

It is the same server the Raspberry Pi client uses, so the protocol
(documented at the top of [`server/app.py`](../server/app.py)) is shared, and
the assistant's memory, reminders and web search work from both.

## 1. Set up the server on the GPU PC

```bash
git clone https://github.com/NICTOGEN007/S.A.F.E && cd S.A.F.E
uv venv --python 3.12 venv
uv pip install -r server/requirements.txt faster-whisper nvidia-cublas-cu12 nvidia-cudnn-cu12
cp .env.example .env && chmod 600 .env
python -c "import secrets; print(secrets.token_urlsafe(32))"   # paste as ASSISTANT_TOKEN in .env
```

Install Ollama with your card's package and pull a model ([local-llm.md](local-llm.md)).
With a GPU you can use a bigger, smarter model than the default `qwen2.5:7b`:
change `model` under `[llm.ollama]` in `secure.config`.

`[stt] provider = "sttd"` already uses the GPU when there is one (and falls back
to the CPU when there isn't). Try it locally first:

```bash
./start.sh --server              # serves on 127.0.0.1:8765
python -m tools.text_client "hello"   # in another terminal
```

## 2. Make it reachable: DuckDNS + HTTPS

The phone needs an address that works from anywhere, with encryption: the app
refuses plain `ws://` in release builds.

1. Sign in at [duckdns.org](https://www.duckdns.org), create a subdomain
   (say `myassistant`) and copy your token from the top of the page.
2. Put both in `.env` (they are not used by anything else):
   ```
   DUCKDNS_SUBDOMAIN=myassistant
   DUCKDNS_TOKEN=...
   ```
3. Keep the name pointing at your home's changing IP:
   ```bash
   deploy/duckdns-update.sh                 # run once by hand: should print "updated"
   sudo cp deploy/duckdns-update.{service,timer} /etc/systemd/system/
   # edit User= and the path in the .service if the project isn't in /opt/secure
   sudo systemctl daemon-reload && sudo systemctl enable --now duckdns-update.timer
   ```
4. **On your router, forward TCP ports 80 and 443 to this PC.** Port 80 is only
   used to get and renew the free certificate. Nothing else is exposed: the
   assistant itself listens on `127.0.0.1` only.
5. Install Caddy, put your name in [`deploy/Caddyfile`](../deploy/Caddyfile)
   (`myassistant.duckdns.org`), and reload it:
   ```bash
   sudo pacman -S caddy
   sudo cp deploy/Caddyfile /etc/caddy/Caddyfile && sudo systemctl enable --now caddy
   curl https://myassistant.duckdns.org/health        # → {"status":"ok"}
   ```
6. Keep the server running: [`deploy/secure-server.service`](../deploy/secure-server.service)
   (change the paths and `User=` to match), or just `./start.sh --server`.

> **Behind CGNAT?** If your internet provider shares one public address between
> customers, port forwarding can't work. Use a tunnel instead (Tailscale, or a
> Cloudflare Tunnel) and point the app at that address.

## 3. Pair the phone

```bash
python -m tools.pair
# Server address:  wss://myassistant.duckdns.org/ws
# Token:           ...
```

In the app: unlock with your **real** password → **Ask** tab → ⚙ → enter both
and **Save**. The status line says *Connected to your server*. Tap the
**Talk** and speak (it stops by itself when you pause, or tap **Send**), or
type. While it thinks the button says **Cancel**, and while it speaks,
**Interrupt**.

Spoken questions are always answered out loud. Typed ones get a text answer
unless the speaker button next to the box (Voice) is on.

## How it is kept safe

- **Encrypted in transit.** Release builds refuse anything but `wss://`
  (Android blocks cleartext, and the app checks too). Your voice and the token
  only ever cross the internet inside TLS.
- **A long random token.** The server refuses to start with a token under 32
  characters. On the phone it is stored encrypted with a hardware-backed key,
  next to the other app secrets, and is never logged.
- **Guessing is throttled.** After 5 wrong tokens from one address in 10
  minutes, that address is turned away for 15 minutes without the token being
  checked ([`server/auth_guard.py`](../server/auth_guard.py)). Caddy passes the
  real visitor address in `X-Forwarded-For`; it is believed only from the PC
  itself.
- **Real profile only.** The decoy profile has no Ask tab and never touches the
  server. The connection, microphone and any speech stop the moment the app
  locks, which happens when you leave it.
- **The lockdown password wipes it.** The chat history and the saved server
  details live in the app's own storage, so the self-destruct removes them. The
  server's own memory (`data/memory/` on the PC) is separate and stays.
- **Spending caps still apply** (`[budget]`), and a local model costs nothing.

## Limits worth knowing

- The phone is connected only while the app is open and unlocked, so reminders
  the assistant sets are announced in the app when you next open it, not as
  background notifications.
- The microphone can't be shared: if the lecture recorder is running, the Ask
  tab tells you and you can type instead.
- Anyone with the token can use your assistant. If it leaks, put a new
  `ASSISTANT_TOKEN` in `.env`, restart the server, and enter it in the app.

## Trying it without DuckDNS (development)

Debug builds of the app also accept plain `ws://127.0.0.1` so you can test over
USB:

```bash
./start.sh --server
adb reverse tcp:8765 tcp:8765
# in the app: address ws://127.0.0.1:8765/ws, token from .env
```

## When something is wrong

| The app says | Likely cause |
|---|---|
| *The server refused the token…* | Wrong token, or the address is paused after 5 wrong tries (wait 15 minutes, or restart the server). |
| *Can't find that address* | Typo, or the phone is offline, or DuckDNS isn't updated yet (`deploy/duckdns-update.sh`). |
| *Can't reach the server* | PC off, server not running, or ports 80/443 not forwarded. |
| *The secure connection failed* | Caddy hasn't got a certificate yet: check `journalctl -u caddy`, and that port 80 reaches the PC. |
| *…assistant isn't there. The address should end in /ws* | Use `wss://name.duckdns.org/ws`, or just the bare name. |
| Thinking… for a long time | The model is loading, or is running on the CPU. See [local-llm.md](local-llm.md) and set `OLLAMA_KEEP_ALIVE=-1`. |

## One-click start

`launcher/` starts Ollama, the server and (when set up) Caddy, then prints the
pairing details. Close its window to stop everything it started.

```bash
launcher/setup-tailscale.sh                                        # one time: Tailscale (free, private to your devices)
launcher/setup-cloudflare.sh                                       # one time: Cloudflare Tunnel (no port forwarding)
launcher/setup-remote.sh                                           # or: DuckDNS + Caddy (needs ports 80/443 open)
cp launcher/safe-assistant.desktop ~/.local/share/applications/   # app-menu entry
launcher/build-appimage.sh /path/to/appimagetool                  # optional AppImage
```
