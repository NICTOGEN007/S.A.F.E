#!/usr/bin/env bash
# Builds S.A.F.E-Assistant-x86_64.AppImage next to this script. The AppImage is a
# thin launcher: it starts the project in the folder it was built from, so if you
# move the project, rebuild. Needs appimagetool (on PATH, or pass its path).
set -euo pipefail
HERE="$(dirname "$(readlink -f "$0")")"
TOOL="${1:-$(command -v appimagetool || true)}"
[[ -n "$TOOL" ]] || { echo "appimagetool not found. Install it (AUR: appimagetool-bin) or pass its path."; exit 1; }
APPDIR="$(mktemp -d)/S.A.F.E.AppDir"
mkdir -p "$APPDIR"
cat > "$APPDIR/AppRun" <<APPRUN
#!/usr/bin/env bash
export SECURE_HOME="$(readlink -f "$HERE/..")"
exec "\$SECURE_HOME/launcher/run-in-terminal.sh" "\$@"
APPRUN
chmod +x "$APPDIR/AppRun"
cat > "$APPDIR/safe-assistant.desktop" <<'DESK'
[Desktop Entry]
Type=Application
Name=S.A.F.E Assistant
Comment=Start the AI backend for the phone app
Exec=AppRun
Icon=safe-assistant
Categories=Utility;
Terminal=false
DESK
cp "$HERE/safe-assistant.svg" "$APPDIR/safe-assistant.svg"
ARCH=x86_64 "$TOOL" --appimage-extract-and-run "$APPDIR" "$HERE/S.A.F.E-Assistant-x86_64.AppImage"
echo "Built $HERE/S.A.F.E-Assistant-x86_64.AppImage"
