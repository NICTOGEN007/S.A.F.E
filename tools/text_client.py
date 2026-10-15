"""Talk to the server without a Raspberry Pi.

    python -m tools.text_client "what's the capital of Australia?"
    python -m tools.text_client --wav question.wav
    python -m tools.text_client            # interactive prompt

The spoken reply is saved to reply.wav (override with --out).
"""

from __future__ import annotations

import argparse
import json
import os
import sys

from dotenv import load_dotenv
from websockets.sync.client import connect


def ask(ws, payload: str | bytes, out_path: str) -> None:
    ws.send(payload)
    while True:
        event = json.loads(ws.recv())
        kind = event.get("type")
        if kind == "transcript":
            print(f"heard:     {event['text']}")
        elif kind == "reply":
            print(f"assistant: {event['text']}")
            if event.get("audio"):
                with open(out_path, "wb") as f:
                    f.write(ws.recv())
                print(f"(audio saved to {out_path})")
            return
        else:
            print(f"{kind}: {event.get('message', '')}")
            return


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("text", nargs="?", help="what to say (omit for an interactive prompt)")
    parser.add_argument("--wav", help="send this WAV file as if it were spoken")
    parser.add_argument("--url", help="server URL (default: ASSISTANT_SERVER_URL or ws://127.0.0.1:8765/ws)")
    parser.add_argument("--out", default="reply.wav", help="where to save the spoken reply")
    args = parser.parse_args()

    load_dotenv(".env", override=False)
    url = args.url or os.environ.get("ASSISTANT_SERVER_URL") or "ws://127.0.0.1:8765/ws"
    token = os.environ.get("ASSISTANT_TOKEN")
    if not token:
        sys.exit("Set ASSISTANT_TOKEN (see .env.example).")

    with connect(url, additional_headers={"Authorization": f"Bearer {token}"}, max_size=16 * 1024 * 1024) as ws:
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
