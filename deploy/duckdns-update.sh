#!/usr/bin/env bash
# Keeps your DuckDNS name pointing at this network's current public IP.
# Reads DUCKDNS_SUBDOMAIN (just the part before .duckdns.org) and
# DUCKDNS_TOKEN from the .env next to this project. Run it from the
# duckdns-update.timer, or by hand to test:  deploy/duckdns-update.sh
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")/.."

# Read just the two values; .env is not sourced because it holds other secrets.
value() { grep -E "^$1=" .env | head -n1 | cut -d= -f2- | tr -d '"' | tr -d "'"; }
SUBDOMAIN="$(value DUCKDNS_SUBDOMAIN)"
TOKEN="$(value DUCKDNS_TOKEN)"
if [[ -z "$SUBDOMAIN" || -z "$TOKEN" ]]; then
    echo "Set DUCKDNS_SUBDOMAIN and DUCKDNS_TOKEN in .env" >&2
    exit 1
fi

# The token goes to curl on stdin (-K -), not on the command line, so it never
# shows up in `ps` or in the service log. An empty ip= makes DuckDNS use the
# address the request comes from.
RESULT="$(printf 'url = "https://www.duckdns.org/update?domains=%s&token=%s&ip="\n' "$SUBDOMAIN" "$TOKEN" \
    | curl -fsS --max-time 20 -K -)"
if [[ "$RESULT" != "OK" ]]; then
    echo "DuckDNS refused the update ($RESULT). Check the subdomain and token." >&2
    exit 1
fi
echo "DuckDNS: $SUBDOMAIN.duckdns.org updated"
