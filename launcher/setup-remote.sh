#!/usr/bin/env bash
# One-time setup so the phone can reach this PC: DuckDNS name + Caddy HTTPS.
# Run it yourself (it asks for sudo):   launcher/setup-remote.sh
#
# It will:
#   1. ask for your DuckDNS subdomain and token (unless already in .env)
#   2. check DuckDNS accepts them
#   3. install Caddy and point it at the assistant (https://<name>.duckdns.org)
#   4. keep the DuckDNS address up to date every 5 minutes
# You still have to forward TCP ports 80 and 443 on your router to this PC.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")/.."
ROOT="$PWD"

[[ $EUID -ne 0 ]] || { echo "Run this as your normal user, not root (it uses sudo where needed)."; exit 1; }
[[ -f .env ]] || { echo "No .env in $ROOT. Copy .env.example to .env first."; exit 1; }

value() { grep -E "^$1=" .env | head -n1 | cut -d= -f2- | tr -d "\"'" || true; }
setvalue() {  # setvalue KEY VALUE: replace the line, or append it
    if grep -qE "^#?\s*$1=" .env; then
        sed -i --follow-symlinks -E "s|^#?\s*$1=.*|$1=$2|" .env
    else
        printf '%s=%s\n' "$1" "$2" >> .env
    fi
}

# 1. DuckDNS name and token
SUB="$(value DUCKDNS_SUBDOMAIN)"
TOKEN="$(value DUCKDNS_TOKEN)"
if [[ -z "$SUB" ]]; then
    read -rp "DuckDNS subdomain (the part before .duckdns.org): " SUB
    SUB="${SUB%.duckdns.org}"
fi
if [[ -z "$TOKEN" ]]; then
    read -rsp "DuckDNS token (from the top of duckdns.org, hidden as you type): " TOKEN; echo
fi
[[ "$SUB" =~ ^[a-z0-9-]+$ ]] || { echo "The subdomain may only contain a-z, 0-9 and -."; exit 1; }
[[ -n "$TOKEN" ]] || { echo "No token given."; exit 1; }
setvalue DUCKDNS_SUBDOMAIN "$SUB"
setvalue DUCKDNS_TOKEN "$TOKEN"

# 2. Does DuckDNS accept them?
bash deploy/duckdns-update.sh

# 3. Caddy
sudo pacman -S --needed --noconfirm caddy
sudo install -d /etc/caddy
[[ -f /etc/caddy/Caddyfile ]] && sudo cp /etc/caddy/Caddyfile "/etc/caddy/Caddyfile.bak.$(date +%s)"
sudo tee /etc/caddy/Caddyfile >/dev/null <<CADDY
# Written by S.A.F.E-mobile/launcher/setup-remote.sh
# Caddy gets the certificate and forwards to the assistant on localhost.
# X-Forwarded-For carries the real visitor address, which the server uses to
# lock out anyone guessing the token.
$SUB.duckdns.org {
	reverse_proxy 127.0.0.1:8765
}
CADDY
sudo caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
sudo systemctl enable --now caddy
sudo systemctl reload caddy || sudo systemctl restart caddy

# 4. Keep the DuckDNS address current
sudo tee /etc/systemd/system/duckdns-update.service >/dev/null <<UNIT
[Unit]
Description=Update the DuckDNS address
After=network-online.target
Wants=network-online.target

[Service]
Type=oneshot
User=$USER
ExecStart=$ROOT/deploy/duckdns-update.sh
NoNewPrivileges=true
PrivateTmp=true
UNIT
sudo cp deploy/duckdns-update.timer /etc/systemd/system/duckdns-update.timer
sudo systemctl daemon-reload
sudo systemctl enable --now duckdns-update.timer

cat <<DONE

Done. Remaining by hand:
  - On your router, forward TCP ports 80 and 443 to this PC.
  - Click the launcher; the app address is  wss://$SUB.duckdns.org/ws
  - The first certificate can take a minute:  journalctl -u caddy -f
DONE
