"""Print what the phone app needs: the server address and the token.

    python -m tools.pair

The address comes from DUCKDNS_SUBDOMAIN in .env (or pass --host), the token
from ASSISTANT_TOKEN. Type or paste both into the app's Ask tab > Server.
Anyone with the token can talk to your assistant, so don't share the output.
"""

from __future__ import annotations

import argparse
import sys

from dotenv import dotenv_values


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", help="full host name, e.g. yourname.duckdns.org (default: from .env)")
    args = parser.parse_args(argv)

    env = dotenv_values(".env")
    token = env.get("ASSISTANT_TOKEN") or ""
    host = args.host or (f"{env['DUCKDNS_SUBDOMAIN']}.duckdns.org" if env.get("DUCKDNS_SUBDOMAIN") else "")
    if len(token) < 32:
        print("ASSISTANT_TOKEN in .env is missing or shorter than 32 characters. Make one with:\n"
              '  python -c "import secrets; print(secrets.token_urlsafe(32))"', file=sys.stderr)
        return 1
    if not host:
        print("Set DUCKDNS_SUBDOMAIN in .env, or pass --host yourname.duckdns.org", file=sys.stderr)
        return 1
    print(f"Server address:  wss://{host}/ws")
    print(f"Token:           {token}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
