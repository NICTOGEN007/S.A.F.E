"""Print what the phone app needs: the server address and the token.

    python -m tools.pair

The address comes from TAILSCALE_HOSTNAME, CLOUDFLARE_HOSTNAME or DUCKDNS_SUBDOMAIN in .env (or pass --host), the token
from ASSISTANT_TOKEN. Type or paste both into the app's Ask tab > Server, or run it with --qr and scan
the code with the phone's camera: the S.A.F.E app opens and offers to pair.
Anyone with the token can talk to your assistant, so don't share the output.
"""

from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
from urllib.parse import quote

from dotenv import dotenv_values


def pairing_link(host: str, token: str) -> str:
    """The link the QR code carries; the Android app registers the safe-pair scheme."""
    return f"safe-pair://pair?address={quote(host, safe='')}&token={quote(token, safe='')}"


def print_qr(link: str) -> bool:
    """Draw the link as a QR code in the terminal. The link goes to qrencode on stdin, not on the
    command line, so the token never appears in the process list."""
    if not shutil.which("qrencode"):
        print("qrencode isn't installed (sudo pacman -S qrencode), so no QR code. Type the values instead.", file=sys.stderr)
        return False
    subprocess.run(["qrencode", "-t", "ansiutf8", "-m", "2"], input=link.encode(), check=True)
    return True


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", help="full host name, e.g. yourname.duckdns.org (default: from .env)")
    parser.add_argument("--qr", action="store_true", help="also show a QR code to scan with the phone's camera")
    args = parser.parse_args(argv)

    env = dotenv_values(".env")
    token = env.get("ASSISTANT_TOKEN") or ""
    host = args.host or env.get("TAILSCALE_HOSTNAME") or env.get("CLOUDFLARE_HOSTNAME") or (
        f"{env['DUCKDNS_SUBDOMAIN']}.duckdns.org" if env.get("DUCKDNS_SUBDOMAIN") else "")
    if len(token) < 32:
        print("ASSISTANT_TOKEN in .env is missing or shorter than 32 characters. Make one with:\n"
              '  python -c "import secrets; print(secrets.token_urlsafe(32))"', file=sys.stderr)
        return 1
    if not host:
        print("Set TAILSCALE_HOSTNAME, CLOUDFLARE_HOSTNAME or DUCKDNS_SUBDOMAIN in .env, or pass --host name.example.org", file=sys.stderr)
        return 1
    print(f"Server address:  wss://{host}/ws")
    print(f"Token:           {token}")
    if args.qr:
        print("\nScan with the phone's camera (the S.A.F.E app asks before saving):\n")
        return 0 if print_qr(pairing_link(host, token)) else 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
