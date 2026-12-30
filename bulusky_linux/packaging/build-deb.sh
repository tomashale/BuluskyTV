#!/usr/bin/env bash
# Build a .deb package for Bulusky Linux.
# NOT YET VERIFIED on a real Ubuntu machine from this repo state:
# run it, install the result, and check playback (needs system libvlc).
set -euo pipefail
cd "$(dirname "$0")/.."

# Version follows the csproj BuluskyVersion unless overridden.
VERSION="${VERSION:-$(grep -o '<BuluskyVersion[^>]*>[^<]*' Bulusky.Linux.csproj | head -1 | sed 's/.*>//')}"
VERSION="${VERSION:-0.0.0}"
# ARCH=x64 (default) or arm64; packages are built per-architecture.
ARCH="${ARCH:-x64}"
case "$ARCH" in
  x64)   RID="linux-x64";   DEB_ARCH="amd64" ;;
  arm64) RID="linux-arm64"; DEB_ARCH="arm64" ;;
  *) echo "ARCH must be x64 or arm64" >&2; exit 1 ;;
esac
OUT="packaging/out"
rm -rf "$OUT"
mkdir -p "$OUT/publish" "$OUT/deb/DEBIAN" "$OUT/deb/usr/lib/bulusky" \
         "$OUT/deb/usr/share/applications" \
         "$OUT/deb/usr/share/icons/hicolor/1024x1024/apps"

dotnet publish Bulusky.Linux.csproj -c Release -r "$RID" \
  --self-contained true -o "$OUT/publish"

cp -r "$OUT/publish/." "$OUT/deb/usr/lib/bulusky/"
cp packaging/bulusky.desktop "$OUT/deb/usr/share/applications/bulusky.desktop"
cp Assets/app-icon-1024.png "$OUT/deb/usr/share/icons/hicolor/1024x1024/apps/bulusky.png"

cat > "$OUT/deb/DEBIAN/control" <<EOF
Package: bulusky
Version: $VERSION
Section: video
Priority: optional
Architecture: $DEB_ARCH
Depends: vlc
Maintainer: Bulusky
Description: Bulusky local and network video / IPTV player
 Pure player: subscriptions and mounted libraries come from the user.
EOF

dpkg-deb --build "$OUT/deb" "$OUT/bulusky-linux_${VERSION}_${DEB_ARCH}.deb"
echo "Built $OUT/bulusky-linux_${VERSION}_${DEB_ARCH}.deb"
