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

# ARCH=x64 (default) or arm64; AppImages are built per-architecture.
ARCH="${ARCH:-x64}"
case "$ARCH" in
  x64)   RID="linux-x64";   APPIMAGE_ARCH="x86_64" ;;
  arm64) RID="linux-arm64"; APPIMAGE_ARCH="aarch64" ;;
  *) echo "ARCH must be x64 or arm64" >&2; exit 1 ;;
esac
OUT="packaging/out"
APPDIR="$OUT/Bulusky.AppDir"
rm -rf "$APPDIR"
mkdir -p "$APPDIR/usr/lib/bulusky" "$APPDIR/usr/share/applications" \
         "$APPDIR/usr/share/icons/hicolor/1024x1024/apps"

dotnet publish Bulusky.Linux.csproj -c Release -r "$RID" \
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

ARCH="$APPIMAGE_ARCH" appimagetool "$APPDIR" "$OUT/Bulusky-linux-$APPIMAGE_ARCH.AppImage"
echo "Built $OUT/Bulusky-linux-$APPIMAGE_ARCH.AppImage (requires system libvlc: sudo apt install vlc)"
