#!/usr/bin/env bash
# Build an AppImage for Bulusky Linux using appimagetool if present.
# NOT YET VERIFIED: requires appimagetool on PATH and a system libvlc
# on the target machine (sudo apt install vlc); libvlc is not bundled.
set -euo pipefail
cd "$(dirname "$0")/.."

if ! command -v appimagetool >/dev/null 2>&1; then
  echo "appimagetool not found on PATH; install it first." >&2
  exit 1
fi

OUT="packaging/out"
APPDIR="$OUT/Bulusky.AppDir"
rm -rf "$APPDIR"
mkdir -p "$APPDIR/usr/lib/bulusky" "$APPDIR/usr/share/applications" \
         "$APPDIR/usr/share/icons/hicolor/1024x1024/apps"

dotnet publish Bulusky.Linux.csproj -c Release -r linux-x64 \
  --self-contained true -o "$APPDIR/usr/lib/bulusky"

cp packaging/bulusky.desktop "$APPDIR/bulusky.desktop"
cp packaging/bulusky.desktop "$APPDIR/usr/share/applications/bulusky.desktop"
cp Assets/app-icon-1024.png "$APPDIR/bulusky.png"
cp Assets/app-icon-1024.png "$APPDIR/usr/share/icons/hicolor/1024x1024/apps/bulusky.png"

cat > "$APPDIR/AppRun" <<'EOF'
#!/usr/bin/env bash
HERE="$(dirname "$(readlink -f "$0")")"
exec "$HERE/usr/lib/bulusky/Bulusky" "$@"
EOF
chmod +x "$APPDIR/AppRun"

appimagetool "$APPDIR" "$OUT/Bulusky-x86_64.AppImage"
echo "Built $OUT/Bulusky-x86_64.AppImage (requires system libvlc: sudo apt install vlc)"
