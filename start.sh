#!/usr/bin/env bash
# Start the assistant on one machine: the server in the background, then the
# voice client in this terminal. Ctrl+C stops both.
#
#   ./start.sh            server + voice client
#   ./start.sh --check    run tools.check_setup first
#   ./start.sh --text     server + type instead of talking
#   ./start.sh --server   server only (e.g. when the client runs on a Pi)
#   ./start.sh --timing   print how long each step takes (server and client together)
#   ./start.sh --debug    detailed server log: what was heard, answered, timings
#
# To try one part on its own (AI model, speech-to-text, text-to-speech...),
# see python -m tools.debug --help.
#
# Server output goes to data/logs/server.log. Override the address with
# SECURE_HOST / SECURE_PORT (the client's server_url in secure.config must match).

set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"

HOST="${SECURE_HOST:-127.0.0.1}"
PORT="${SECURE_PORT:-8765}"
PY="venv/bin/python"
LOG="data/logs/server.log"

mode="voice"
check=0
for arg in "$@"; do
    case "$arg" in
        --check) check=1 ;;
        --text) mode="text" ;;
        --server) mode="server" ;;
        --timing) export SECURE_TIMING=1 ;;
        --debug) export SECURE_LOG_LEVEL=DEBUG ;;
        -h|--help) sed -n '2,17p' "$0"; exit 0 ;;
        *) echo "Unknown option: $arg (see --help)"; exit 1 ;;
    esac
done

if [[ ! -x "$PY" ]]; then
    echo "No virtual environment found. Create it first:"
    echo "  uv venv --python 3.12 venv"
    echo "  uv pip install -r server/requirements.txt -r pi_client/requirements.txt"
    exit 1
fi
if [[ ! -f .env ]]; then
    echo "No .env file. Copy .env.example to .env and fill it in."
    exit 1
fi

# The local AI model, if that's what secure.config uses.
if grep -Eq '^\s*provider\s*=\s*"ollama"' secure.config; then
    if ! "$PY" -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:11434', timeout=2)" 2>/dev/null; then
        echo "Ollama isn't running. Start it with:  sudo systemctl enable --now ollama"
        exit 1
    fi
fi

if (( check )); then
    "$PY" -m tools.check_setup
fi

if "$PY" -c "import urllib.request; urllib.request.urlopen('http://$HOST:$PORT/health', timeout=2)" 2>/dev/null; then
    echo "A server is already running on $HOST:$PORT. Stop it first."
    exit 1
fi

mkdir -p "$(dirname "$LOG")"
echo "Starting the server (log: $LOG)..."
"$PY" -m uvicorn server.app:create_app --factory --host "$HOST" --port "$PORT" >>"$LOG" 2>&1 &
SERVER_PID=$!

stop_server() {
    if kill -0 "$SERVER_PID" 2>/dev/null; then
        echo "Stopping the server..."
        kill "$SERVER_PID" 2>/dev/null || true
        wait "$SERVER_PID" 2>/dev/null || true
    fi
}
trap stop_server EXIT
trap 'exit 130' INT TERM

# Wait until it answers (the first start downloads the voice, so allow time).
for _ in $(seq 1 120); do
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then
        echo "The server stopped while starting. Last lines of $LOG:"
        tail -n 20 "$LOG"
        exit 1
    fi
    if "$PY" -c "import urllib.request; urllib.request.urlopen('http://$HOST:$PORT/health', timeout=2)" 2>/dev/null; then
        break
    fi
    sleep 1
done
if ! "$PY" -c "import urllib.request; urllib.request.urlopen('http://$HOST:$PORT/health', timeout=2)" 2>/dev/null; then
    echo "The server didn't start within 2 minutes. See $LOG."
    exit 1
fi
echo "Server ready on $HOST:$PORT."

# Show the server's timing lines here too, next to the client's.
if [[ -n "${SECURE_TIMING:-}" && "$mode" != "server" ]]; then
    tail -n 0 --pid=$$ -F "$LOG" 2>/dev/null | grep --line-buffered -F "[timing]" &
fi

case "$mode" in
    voice) "$PY" -m pi_client.main ;;
    text) "$PY" -m tools.text_client --url "ws://$HOST:$PORT/ws" ;;
    server) echo "Press Ctrl+C to stop."; tail -n 0 -f "$LOG" ;;  # includes [timing] lines
esac
