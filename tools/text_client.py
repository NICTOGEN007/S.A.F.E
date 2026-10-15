"""Talk to the server without a Raspberry Pi.

    python -m tools.text_client "what's the capital of Australia?"
    python -m tools.text_client --wav question.wav
    python -m tools.text_client            # interactive prompt

Each sentence is printed as it arrives, with the time since the request was
sent, which shows how long you'd wait before the Pi starts talking. The spoken
reply is saved to reply.wav (override with --out).
"""

from __future__ import annotations

import argparse
import io
import json
import os
import sys
import time
import wave

from websockets.sync.client import connect

from core.config import load_config, section


def save_wavs(parts: list[bytes], out_path: str) -> None:
    """Join the reply's per-sentence WAVs into one file."""
    with wave.open(out_path, "wb") as out:
        for i, part in enumerate(parts):
            with wave.open(io.BytesIO(part)) as w:
                if i == 0:
                    out.setparams(w.getparams())
                out.writeframes(w.readframes(w.getnframes()))
    print(f"(audio saved to {out_path})")


def ask(ws, payload: str | bytes, out_path: str) -> None:
    started = time.monotonic()
    audio: list[bytes] = []

    def stamp() -> str:
        return f"[{time.monotonic() - started:5.2f}s]"

    ws.send(payload)
    while True:
        event = json.loads(ws.recv())
        kind = event.get("type")
        if kind == "transcript":
            print(f"{stamp()} heard:     {event['text']}")
        elif kind == "announcement":
            print(f"{stamp()} announcement: {event['text']}")
            if event.get("audio"):
                ws.recv()
        elif kind == "reply_chunk":
            print(f"{stamp()} assistant: {event['text']}")
            if event.get("audio"):
                audio.append(ws.recv())
        elif kind == "reply_end":
            print(f"{stamp()} (done)")
            if audio:
                save_wavs(audio, out_path)
            return
        elif kind == "reply":
            print(f"{stamp()} assistant: {event['text']}")
            if event.get("audio"):
                save_wavs([ws.recv()], out_path)
            return
        else:
            print(f"{stamp()} {kind}: {event.get('message', '')}")
            return


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("text", nargs="?", help="what to say (omit for an interactive prompt)")
    parser.add_argument("--wav", help="send this WAV file as if it were spoken")
    parser.add_argument("--url", default="ws://127.0.0.1:8765/ws", help="server URL (default: the local server)")
    parser.add_argument("--out", default="reply.wav", help="where to save the spoken reply")
    args = parser.parse_args()

    config = load_config()
    token = os.environ.get(section(config, "server").get("token_env", "ASSISTANT_TOKEN"))
    if not token:
        sys.exit("Set ASSISTANT_TOKEN in .env (see .env.example).")

    with connect(args.url, additional_headers={"Authorization": f"Bearer {token}"}, max_size=16 * 1024 * 1024) as ws:
        if args.wav:
            with open(args.wav, "rb") as f:
                ask(ws, f.read(), args.out)
        elif args.text:
            ask(ws, json.dumps({"type": "text", "text": args.text}), args.out)
        else:
            print("Type a message (Ctrl+D to quit).")
            for line in sys.stdin:
                if line.strip():
                    ask(ws, json.dumps({"type": "text", "text": line.strip()}), args.out)


if __name__ == "__main__":
    main()
