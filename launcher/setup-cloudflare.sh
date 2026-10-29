#!/usr/bin/env bash
# One-time setup so the phone can reach this PC through a Cloudflare Tunnel.
# No router changes, no open ports. Run it yourself (it asks for sudo once):
#
#   launcher/setup-cloudflare.sh
#
# You need a free Cloudflare account with a domain on it (the tunnel's address
# is a name on that domain, e.g. assistant.yourdomain.com).
#
# It will:
#   1. install cloudflared
#   2. log in to Cloudflare (opens a link; pick your domain)
#   3. create a tunnel and point your chosen name at it
#   4. save CLOUDFLARE_HOSTNAME in .env so the launcher starts the tunnel
#   5. switch off the old Caddy + DuckDNS setup (it needed open ports)
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")/.."

NAME=safe-assistant
CF_DIR="$HOME/.cloudflared"
CONFIG="$CF_DIR/$NAME.yml"

[[ $EUID -ne 0 ]] || { echo "Run this as your normal user, not root."; exit 1; }
[[ -f .env ]] || { echo "No .env in $PWD. Copy .env.example to .env first."; exit 1; }

setvalue() {  # setvalue KEY VALUE: replace the line, or append it
    if grep -qE "^#?\s*$1=" .env; then
        sed -i --follow-symlinks -E "s|^#?\s*$1=.*|$1=$2|" .env
    else
        printf '%s=%s\n' "$1" "$2" >> .env
    fi
}

read -rp "Name for the phone to use (e.g. assistant.yourdomain.com): " HOSTNAME_
HOSTNAME_="${HOSTNAME_,,}"
[[ "$HOSTNAME_" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]] \
    || { echo "That doesn't look like a host name."; exit 1; }

# 1. cloudflared
command -v cloudflared >/dev/null || sudo pacman -S --needed --noconfirm cloudflared

# 2. Log in (writes ~/.cloudflared/cert.pem)
if [[ ! -f "$CF_DIR/cert.pem" ]]; then
    echo "Open the link below, choose your domain, and authorize."
    cloudflared tunnel login
fi

# 3. Tunnel + DNS record
if ! cloudflared tunnel list -o json 2>/dev/null | grep -q "\"name\": *\"$NAME\""; then
    cloudflared tunnel create "$NAME"
fi
UUID="$(cloudflared tunnel list -o json | python3 -c \
    'import json,sys; print(next(t["id"] for t in json.load(sys.stdin) if t["name"]=="'"$NAME"'"))')"
cloudflared tunnel route dns --overwrite-dns "$NAME" "$HOSTNAME_"

umask 077
cat > "$CONFIG" <<YAML
tunnel: $UUID
credentials-file: $CF_DIR/$UUID.json
ingress:
  - hostname: $HOSTNAME_
    service: http://127.0.0.1:8765
  - service: http_status:404
YAML

# 4. Remember the name
setvalue CLOUDFLARE_HOSTNAME "$HOSTNAME_"

# 5. The old setup needed open ports; it's no longer used.
if systemctl is-enabled --quiet caddy 2>/dev/null || systemctl is-enabled --quiet duckdns-update.timer 2>/dev/null; then
    sudo systemctl disable --now caddy duckdns-update.timer 2>/dev/null || true
fi

cat <<DONE

Done. Click the launcher; the app address is  wss://$HOSTNAME_/ws
(the launcher prints it with the token). Nothing needs forwarding on the router.
DONE
