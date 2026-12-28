# Bulusky for Linux / Ubuntu

Native Linux desktop client built with Avalonia 11.2.3 and LibVLCSharp
(.NET 8). Pure player: no built-in content, no fabricated posters/ratings;
everything shown comes from the user's own subscriptions and mounts.

## Desktop layout

Optimized for the desktop form factor, not copied from TV/phone:
whole-screen continuous aurora background with a floating top bar,
transparent left info rail, wide multi-column channel/poster walls whose
column count adapts to window width, mouse-hover info + muted preview in
the left rail, Hero banner from a real mounted item, full-window playback
with idle-hiding controls and customizable shortcuts.

## Features

- Brand 3D logo (icon + Bulusky, no TV, no small text), ~2s splash.
- Live: fixed categories 全部/国家/语言/电影/体育/新闻/少儿/时尚旅游;
  M3U / TXT / JSON / Xtream subscriptions, multi-source merge with
  switchable routes per channel, UA/Referer pass-through to LibVLC,
  6-hour auto-update (failure keeps the old list), dead routes pruned
  after 3 failures for 7 days, EPG now/next.
- Library: WebDAV / Emby / Jellyfin / local folder mounts, poster wall,
  Hero, detail view, NFO-first scraping with sibling-poster fallback,
  poster + index offline cache. Mount passwords are AES-GCM encrypted
  on-device. Emby/Jellyfin client is implemented against the documented
  REST API but not yet verified against a real server.
- 我的 = watch history + liked channels/media.
- Hidden security & privacy: settings page F9 x5 within 3s reveals the
  section; password optional; protected groups hidden from live/search/
  likes/history while locked; switching protected -> normal auto-locks.
- Appearance: liquid glass (real Avalonia acrylic blur on the top bar and
  detail overlay; cards are translucent over the continuous background —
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
AppImage (desktop entry + icon included). Both are **not yet verified**
on a real Ubuntu machine; the AppImage does not bundle libvlc.

## Tests

Headless unit tests (parsers, merge, categories, pruning, privacy gate,
sync crypto/merge, library parsing, settings persistence) live in
`bulusky_linux.Tests`:

    dotnet run --project bulusky_linux.Tests -c Release
