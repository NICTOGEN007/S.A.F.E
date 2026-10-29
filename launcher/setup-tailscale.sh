#!/usr/bin/env bash
# One-time setup so the phone can reach this PC through Tailscale (free, no
# domain, no router changes). Run it yourself (it asks for sudo):
#
#   launcher/setup-tailscale.sh
#
# Only devices signed in to YOUR Tailscale account can reach the server; it is
# not put on the public internet. You also need:
#   - a free Tailscale account (login.tailscale.com)
#   - the Tailscale app on your phone, signed in to the same account, and on
#   - MagicDNS and HTTPS Certificates enabled once in the admin console:
#       https://login.tailscale.com/admin/dns
#
# It will: install Tailscale, sign this PC in, publish the assistant over HTTPS
# on your tailnet name, and save TAILSCALE_HOSTNAME in .env for the launcher.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")/.."
PORT=8765

[[ $EUID -ne 0 ]] || { echo "Run this as your normal user, not root."; exit 1; }
[[ -f .env ]] || { echo "No .env in $PWD. Copy .env.example to .env first."; exit 1; }

setvalue() {  # setvalue KEY VALUE: replace the line, or append it
    if grep -qE "^#?\s*$1=" .env; then
        sed -i --follow-symlinks -E "s|^#?\s*$1=.*|$1=$2|" .env
    else
        printf '%s=%s\n' "$1" "$2" >> .env
    fi
}

command -v tailscale >/dev/null || sudo pacman -S --needed --noconfirm tailscale
sudo systemctl enable --now tailscaled

# Let your user run tailscale commands without sudo (the launcher needs this).
sudo tailscale set --operator="$USER"

if ! tailscale status >/dev/null 2>&1; then
    echo "Open the link below to sign this PC in to Tailscale."
    tailscale up
fi

cat <<'MSG'

Before continuing: in https://login.tailscale.com/admin/dns make sure
MagicDNS is on and "HTTPS Certificates" is enabled.
MSG
read -rp "Press Enter when that's done. " _

# Publish the local server over HTTPS (port 443) to the tailnet only. Not Funnel.
tailscale serve --bg --https=443 "http://127.0.0.1:$PORT"

HOST="$(tailscale status --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["Self"]["DNSName"].rstrip("."))')"
[[ "$HOST" == *.ts.net ]] || { echo "Couldn't read this PC's Tailscale name (got \"$HOST\"). Is MagicDNS on?"; exit 1; }
setvalue TAILSCALE_HOSTNAME "$HOST"

# The old public setup isn't used any more.
if systemctl is-enabled --quiet caddy 2>/dev/null || systemctl is-enabled --quiet duckdns-update.timer 2>/dev/null; then
    sudo systemctl disable --now caddy duckdns-update.timer 2>/dev/null || true
fi

cat <<DONE

Done. Install Tailscale on your phone and sign in to the same account.
Then click the launcher; the app address is  wss://$HOST/ws
DONE
