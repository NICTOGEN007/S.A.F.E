#!/usr/bin/env bash
# Runs secure-assistant.sh, opening a terminal window first when double-clicked
# (no terminal attached), so you can see the pairing details and close it to stop.
HERE="$(dirname "$(readlink -f "$0")")"
TARGET="$HERE/secure-assistant.sh"
if [[ -t 1 ]]; then exec "$TARGET" "$@"; fi
for term in kitty konsole gnome-terminal alacritty foot wezterm xfce4-terminal xterm; do
    command -v "$term" >/dev/null || continue
    case "$term" in
        gnome-terminal|xfce4-terminal) exec "$term" -- "$TARGET" "$@" ;;
        wezterm) exec wezterm start -- "$TARGET" "$@" ;;
        *) exec "$term" -e "$TARGET" "$@" ;;
    esac
done
exec "$TARGET" "$@"
