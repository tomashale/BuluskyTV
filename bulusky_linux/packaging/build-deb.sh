#!/usr/bin/env bash
# Build a .deb package for Bulusky Linux.
# NOT YET VERIFIED on a real Ubuntu machine from this repo state:
# run it, install the result, and check playback (needs system libvlc).
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="${VERSION:-0.2.0}"
OUT="packaging/out"
rm -rf "$OUT"
mkdir -p "$OUT/publish" "$OUT/deb/DEBIAN" "$OUT/deb/usr/lib/bulusky" \
         "$OUT/deb/usr/share/applications" \
         "$OUT/deb/usr/share/icons/hicolor/1024x1024/apps"

dotnet publish Bulusky.Linux.csproj -c Release -r linux-x64 \
  --self-contained true -o "$OUT/publish"

cp -r "$OUT/publish/." "$OUT/deb/usr/lib/bulusky/"
cp packaging/bulusky.desktop "$OUT/deb/usr/share/applications/bulusky.desktop"
cp Assets/app-icon-1024.png "$OUT/deb/usr/share/icons/hicolor/1024x1024/apps/bulusky.png"

cat > "$OUT/deb/DEBIAN/control" <<EOF
Package: bulusky
Version: $VERSION
Section: video
Priority: optional
Architecture: amd64
Depends: vlc
Maintainer: Bulusky
Description: Bulusky local and network video / IPTV player
 Pure player: subscriptions and mounted libraries come from the user.
EOF

dpkg-deb --build "$OUT/deb" "$OUT/bulusky_${VERSION}_amd64.deb"
echo "Built $OUT/bulusky_${VERSION}_amd64.deb"
