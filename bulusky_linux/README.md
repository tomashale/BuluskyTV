# Bulusky for Linux / Ubuntu

Native Linux desktop client built with Avalonia 11.2.3 and LibVLCSharp
(.NET 8). Pure player: no built-in content, no fabricated posters/ratings;
everything shown comes from the user's own subscriptions and mounts.

## Desktop layout

Optimized for the desktop form factor, not copied from TV/phone:
whole-screen continuous aurora background, top bar with icon only and
bare text nav （直播/影视库/收藏/搜索/设置， no whole-bar tray),
transparent left info rail, wide multi-column channel/poster walls whose
column count adapts to window width, mouse-hover info + muted preview in
the left rail, Hero banner from a real mounted item, full-window playback
with idle-hiding controls and customizable shortcuts.

## Features

- Brand 3D icon; splash animates icon first, then B-u-l-u-s-k-y whole
  letters one by one (~1.8s, click/key skips).
- Live: fixed categories 全部/国家/语言/电影/体育/新闻/少儿/时尚旅游;
  M3U / TXT / JSON / Xtream subscriptions, multi-source merge with
  switchable routes per channel, UA/Referer pass-through to LibVLC,
  6-hour auto-update (failure keeps the old list), dead routes pruned
  after 3 failures for 7 days, EPG now/next.
- Library: 8 mount types in one icon-switched form (WebDAV / Emby /
  Jellyfin / FnOS 8005 / UGREEN 9443 with per-mount cert toggle /
  ZSpace 8021 / SMB not wired up and not saveable / local folder),
  poster wall, Hero, detail view, NFO-first scraping with sibling-poster
  fallback. Cached wall shows first; background incremental scan only
  when the cache is empty, incomplete, or older than 12h; manual refresh
  is the full rescan; partial results persist marked incomplete and
  deletions apply only after a complete scan. Mount passwords are
  AES-GCM encrypted on-device; media-server tokens are memory-only and
  never written to the cache. WebDAV uses Basic + Digest auth, and
  playback credentials go through LibVLC options. NAS media-server
  compatibility (FnOS/UGREEN/ZSpace) is not yet verified on real hardware.
- 收藏 = liked channels/media + watch history. 搜索 covers channels and
  the mounted library with real-metadata filters only.
- Settings: eight categories （播放与画质/订阅与节目单/影视库与网盘/
  声音与字幕/主题/网络与缓存/更新与关于/支持与打赏）; donation QR is not
  configured yet and no placeholder is shown.
- Online update: checks GitHub Releases formal versions, matches the
  Linux package for this architecture (x64/arm64 separate), downloads
  with SHA-256 verification when the release provides a digest, and
  hands installation to the user (no silent install). No formal release
  is shown honestly.
- Hidden security & privacy: settings page F9 x5 within 3s reveals the
  section; password optional; protected groups hidden from live/search/
  likes/history while locked; switching protected -> normal auto-locks.
- Appearance: liquid glass (real Avalonia acrylic blur on the detail overlay; cards are translucent over the continuous background —
  an honest Linux downgrade, labelled in settings), Normal (solid), and
  Follow System; adjustable glass strength.
- Smart decode: hardware first, soft retry, per-channel memory.
- LAN QR sync (bulusky-sync/1, no cloud): one-time 6-digit pair code,
  5-minute expiry, AES-256-GCM encrypted payload. Emby/Jellyfin mounts
  are not part of the sync protocol and are not sent.
- Errors are plain Chinese: no error codes, no raw URLs.
- Config: XDG config dir, backup + atomic write, corrupt config is kept
  aside instead of overwritten; upgrades keep subscriptions/mounts.

## Build

```bash
dotnet build bulusky_linux
dotnet run --project bulusky_linux.Tests -c Release
dotnet publish bulusky_linux/Bulusky.Linux.csproj -c Release -r linux-x64 --self-contained true
```

## Runtime dependency

Linux has no VideoLAN.LibVLC NuGet package; LibVLCSharp loads the system
libvlc at runtime. On Ubuntu install it first:

    sudo apt install vlc

Do not add a VideoLAN.LibVLC.Linux package reference; it does not exist.

## Packaging

`packaging/build-deb.sh` and `packaging/build-appimage.sh` build a .deb /
AppImage (desktop entry + icon included), per architecture via
`ARCH=x64|arm64`. Both are **not yet verified** on a real Ubuntu
machine (arm64 runtime included); the AppImage does not bundle libvlc.

## Tests

Headless unit tests (parsers, merge, categories, pruning, privacy gate,
sync crypto/merge, library parsing, settings persistence) live in
`bulusky_linux.Tests`:

    dotnet run --project bulusky_linux.Tests -c Release
