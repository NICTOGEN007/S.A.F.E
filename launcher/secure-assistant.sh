#!/usr/bin/env bash
# One-click launcher: starts the AI backend (Ollama + the assistant server) and,
# when it's set up, the HTTPS tunnel the phone connects through. Then prints the
# address and token to type into the app. Close the window or press Ctrl+C to
# stop everything this script started.
#
# Used by the .desktop file and the AppImage, or run it directly.
# SECURE_HOME=/path/to/S.A.F.E-mobile overrides where the project is.

set -uo pipefail
HERE="$(dirname "$(readlink -f "$0")")"
cd "${SECURE_HOME:-$HERE/..}" || exit 1
ROOT="$PWD"

# The virtualenv lives next to the project or in the sibling S.A.F.E folder.
PY=""
for candidate in "$ROOT/venv/bin/python" "$ROOT/../S.A.F.E/venv/bin/python"; do
    [[ -x "$candidate" ]] && PY="$candidate" && break
done

HOST=127.0.0.1
PORT="${SECURE_PORT:-8765}"
LOG="$ROOT/data/logs/server.log"
STARTED=()

say()  { printf '\n\033[1m%s\033[0m\n' "$*"; }
note() { command -v notify-send >/dev/null && notify-send -a "S.A.F.E" "S.A.F.E assistant" "$*" 2>/dev/null; true; }
die()  { printf '\n\033[31m%s\033[0m\n' "$*"; note "$*"; read -rp "Press Enter to close." _ </dev/tty 2>/dev/null; exit 1; }
healthy() { "$PY" -c "import urllib.request,sys; urllib.request.urlopen('$1', timeout=2)" 2>/dev/null; }
env_value() { grep -E "^$1=" .env 2>/dev/null | head -n1 | cut -d= -f2- | tr -d "\"'"; }

cleanup() {
    trap - EXIT HUP INT TERM
    for pid in "${STARTED[@]}"; do kill "$pid" 2>/dev/null; done
    wait 2>/dev/null
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

[[ -n "$PY" ]] || die "No Python virtualenv found (looked in $ROOT/venv and ../S.A.F.E/venv)."
[[ -f .env ]] || die "No .env file in $ROOT. Copy .env.example to .env and set ASSISTANT_TOKEN."
mkdir -p "$(dirname "$LOG")"

# --- AI model (Ollama) --------------------------------------------------------
if grep -Eq '^\s*provider\s*=\s*"ollama"' secure.config; then
    if ! healthy http://127.0.0.1:11434; then
        say "Starting Ollama..."
        if systemctl list-unit-files ollama.service >/dev/null 2>&1 && systemctl start ollama 2>/dev/null; then :
        else
            ollama serve >>"$ROOT/data/logs/ollama.log" 2>&1 & STARTED+=("$!")
        fi
        for _ in $(seq 1 30); do healthy http://127.0.0.1:11434 && break; sleep 1; done
        healthy http://127.0.0.1:11434 || die "Ollama didn't start. Try:  sudo systemctl enable --now ollama"
    fi

    # Ollama started before the GPU was on falls back to the CPU and stays there
    # (answers take a minute instead of seconds). Restart it once if that happened.
    if nvidia-smi -L >/dev/null 2>&1 && systemctl is-active --quiet ollama; then
        last="$(journalctl -u ollama -n 400 -o cat --no-pager 2>/dev/null | grep 'inference compute' | tail -n1)"
        if [[ "$last" == *"library=cpu"* ]]; then
            say "Ollama is using the CPU although a GPU is available. Restarting it..."
            systemctl restart ollama 2>/dev/null || pkexec systemctl restart ollama 2>/dev/null \
                || printf '\033[33mCouldn'"'"'t restart Ollama. Run:  sudo systemctl restart ollama\033[0m\n'
            for _ in $(seq 1 30); do healthy http://127.0.0.1:11434 && break; sleep 1; done
        fi
    fi
fi

# --- Assistant server ---------------------------------------------------------
if healthy "http://$HOST:$PORT/health"; then
    say "The assistant server is already running."
else
    say "Starting the assistant server..."
    LOG_START=$(( $(stat -c %s "$LOG" 2>/dev/null || echo 0) + 1 ))
    "$PY" -m uvicorn server.app:create_app --factory --host "$HOST" --port "$PORT" >>"$LOG" 2>&1 &
    SERVER_PID=$!; STARTED+=("$SERVER_PID")
    # A first start may download a speech model (over 1 GB). The 2-minute limit
    # doesn't apply while that runs; the wait goes on as long as the server is alive.
    waited=0; downloading=""
    while (( waited < 120 )) || [[ -n "$downloading" ]]; do
        kill -0 "$SERVER_PID" 2>/dev/null || { tail -n 15 "$LOG"; die "The server stopped while starting (log: $LOG)."; }
        healthy "http://$HOST:$PORT/health" && break
        if [[ -z "$downloading" ]] && tail -c "+$LOG_START" "$LOG" 2>/dev/null | grep -q "is not downloaded yet; downloading"; then
            downloading=1
            say "Downloading the speech model (one time, can take several minutes)..."
        fi
        if [[ -n "$downloading" ]] && (( waited % 30 == 0 )); then
            size="$(du -sh "$HOME/.cache/huggingface/hub" 2>/dev/null | cut -f1)"
            printf '  still downloading... %s so far\n' "${size:-?}"
        fi
        sleep 1; waited=$((waited + 1))
    done
    healthy "http://$HOST:$PORT/health" || die "The server didn't start within 2 minutes (log: $LOG)."
fi
say "Backend is running on $HOST:$PORT"

# --- Phone access: Tailscale, Cloudflare Tunnel, or DuckDNS name + Caddy ------
TS_HOST="$(env_value TAILSCALE_HOSTNAME)"
CF_HOST="$(env_value CLOUDFLARE_HOSTNAME)"
CF_CONFIG="$HOME/.cloudflared/safe-assistant.yml"
SUB="$(env_value DUCKDNS_SUBDOMAIN)"
REMOTE=""
if [[ -n "$TS_HOST" ]]; then
    if ! command -v tailscale >/dev/null; then
        REMOTE="Tailscale isn't installed. Run:  launcher/setup-tailscale.sh"
    else
        systemctl is-active --quiet tailscaled || systemctl start tailscaled 2>/dev/null \
            || pkexec systemctl start tailscaled 2>/dev/null
        for _ in $(seq 1 10); do tailscale status >/dev/null 2>&1 && break; sleep 1; done
        if ! tailscale status >/dev/null 2>&1; then
            REMOTE="Tailscale is logged out. Run:  tailscale up"
        else
            tailscale serve status 2>/dev/null | grep -q "127.0.0.1:$PORT" \
                || tailscale serve --bg --https=443 "http://127.0.0.1:$PORT" >/dev/null 2>&1 \
                || REMOTE="Couldn't publish the server on Tailscale. Run:  launcher/setup-tailscale.sh"
        fi
    fi
elif [[ -n "$CF_HOST" ]]; then
    if ! command -v cloudflared >/dev/null || [[ ! -f "$CF_CONFIG" ]]; then
        REMOTE="Cloudflare Tunnel isn't set up. Run:  launcher/setup-cloudflare.sh"
    elif ! pgrep -f "cloudflared.*safe-assistant.yml" >/dev/null; then
        say "Starting the Cloudflare tunnel..."
        cloudflared tunnel --config "$CF_CONFIG" --no-autoupdate run >>"$ROOT/data/logs/cloudflared.log" 2>&1 &
        STARTED+=("$!")
    fi
elif [[ -z "$SUB" ]]; then
    REMOTE="No CLOUDFLARE_HOSTNAME or DUCKDNS_SUBDOMAIN in .env, so the phone has no address to reach. Run launcher/setup-cloudflare.sh"
else
    [[ -n "$(env_value DUCKDNS_TOKEN)" ]] && { bash deploy/duckdns-update.sh || true; }
    if healthy "https://$SUB.duckdns.org/health"; then
        :
    elif systemctl list-unit-files caddy.service >/dev/null 2>&1; then
        systemctl is-active --quiet caddy || systemctl start caddy 2>/dev/null \
            || pkexec systemctl start caddy 2>/dev/null \
            || REMOTE="Couldn't start Caddy. Run:  sudo systemctl enable --now caddy"
    else
        REMOTE="Caddy isn't installed, so there's no HTTPS for the phone. Run:  sudo pacman -S caddy  (docs/mobile.md step 5)"
    fi
fi

say "Phone pairing"
"$PY" -m tools.pair || true
if [[ -n "$REMOTE" ]]; then
    printf '\n\033[33mPhone access not ready: %s\033[0m\n' "$REMOTE"
    note "Backend running, but phone access needs setup."
else
    note "Backend running. Open the app on your phone."
fi

printf '\nLeave this window open. Close it or press Ctrl+C to stop the assistant.\n'
printf 'Press p to show a QR code that pairs the phone app (scan it with the camera).\n'
note "Assistant started."
# Keep running while the server we started (or found) is alive.
while healthy "http://$HOST:$PORT/health"; do
    if read -rsn1 -t 5 key </dev/tty 2>/dev/null; then
        [[ "$key" == [pP] ]] && { "$PY" -m tools.pair --qr || true; }
    else
        (( $? > 128 )) || sleep 5   # read timed out (>128) or there is no terminal to read from
    fi
done
die "The server stopped. See $LOG."
