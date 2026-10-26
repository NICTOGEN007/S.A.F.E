#!/usr/bin/env python3
"""
Study Planner — laptop lockdown unlock.

When the app is in lockdown it drops a request file into your WebDAV cloud
folder. This script reads that request, asks for your recovery code, and writes
back a signed acknowledgement that the phone verifies to lift the lockdown.

It needs nothing from the phone except the recovery code you wrote down at
setup. It only talks to the same WebDAV folder the app syncs to.

Usage:
    python3 unlock.py
    python3 unlock.py --url https://host/dav/planner --user me
    python3 unlock.py --config my_cloud.json   # {"url":..,"user":..,"password":..}

Requires only the Python standard library.
"""
import argparse
import base64
import getpass
import hashlib
import hmac
import json
import sys
import urllib.request

REQUEST_NAME = "planner_sync.json"
ACK_NAME = "planner_ack.json"
PBKDF2_ITERS = 210_000  # must match Kdf.ITERATIONS in the app


def _auth_header(user, password):
    token = base64.b64encode(f"{user}:{password}".encode()).decode()
    return f"Basic {token}"


def _dav(method, url, user, password, data=None):
    req = urllib.request.Request(url, method=method, data=data)
    req.add_header("Authorization", _auth_header(user, password))
    if data is not None:
        req.add_header("Content-Type", "application/octet-stream")
    return urllib.request.urlopen(req, timeout=30)


def fetch_request(base, user, password):
    url = f"{base.rstrip('/')}/{REQUEST_NAME}"
    with _dav("GET", url, user, password) as resp:
        return json.loads(resp.read().decode())


def put_ack(base, user, password, ack):
    url = f"{base.rstrip('/')}/{ACK_NAME}"
    _dav("PUT", url, user, password, data=json.dumps(ack).encode())


def normalize_code(code):
    # Must match RecoveryCode.normalize in the app: upper-case, drop dashes/spaces.
    return "".join(c for c in code.strip().upper() if c not in "- ")


def main():
    ap = argparse.ArgumentParser(description="Lift a Study Planner lockdown from your laptop.")
    ap.add_argument("--url", help="WebDAV folder URL the app syncs to")
    ap.add_argument("--user", help="WebDAV username")
    ap.add_argument("--config", help="JSON file with url/user/password")
    args = ap.parse_args()

    url = args.url
    user = args.user
    password = None
    if args.config:
        with open(args.config) as f:
            cfg = json.load(f)
        url = url or cfg.get("url")
        user = user or cfg.get("user")
        password = cfg.get("password")

    if not url:
        url = input("WebDAV folder URL: ").strip()
    if not user:
        user = input("WebDAV username: ").strip()
    if not password:
        password = getpass.getpass("WebDAV password: ")

    print("Reading lockdown request from the cloud...")
    try:
        request = fetch_request(url, user, password)
    except Exception as e:
        print(f"Could not read {REQUEST_NAME}: {e}", file=sys.stderr)
        print("Is the phone actually in lockdown, and is the URL correct?", file=sys.stderr)
        return 1

    req_id = request["id"]
    salt = base64.b64decode(request["salt"])

    code = normalize_code(getpass.getpass("Recovery code: "))
    unlock_key = hashlib.pbkdf2_hmac("sha256", code.encode(), salt, PBKDF2_ITERS, 32)
    mac = hmac.new(unlock_key, req_id.encode(), hashlib.sha256).hexdigest()

    ack = {"v": 1, "id": req_id, "mac": mac}
    try:
        put_ack(url, user, password, ack)
    except Exception as e:
        print(f"Could not write {ACK_NAME}: {e}", file=sys.stderr)
        return 1

    print("Done. The phone will lift the lockdown within ~15 minutes, or the")
    print("moment you next open the app. Then unlock with your real password.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
