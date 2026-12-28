<div align="right">

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [Español](README.es.md) · [Português](README.pt.md) · [Italiano](README.it.md) · [Русский](README.ru.md)

</div>

<div align="center">

# Bulusky

**A cross-platform IPTV live TV and media library player**

Covering 8 platforms: Windows, Android phone/tablet, Android TV, iPhone, iPad, macOS, Apple TV (tvOS), and Linux / Ubuntu.
Immersive live TV, a poster-wall media library, and LAN QR-code sync — no cloud account, your data stays on your device.

[![Release](https://img.shields.io/github/v/release/tomashale/BuluskyTV?style=flat-square&color=4DA3FF)](https://github.com/tomashale/BuluskyTV/releases)
[![Apple CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/apple-build.yml?style=flat-square&label=Apple%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/apple-build.yml)
[![Multi CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/android-build.yml?style=flat-square&label=Multi%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/android-build.yml)
[![Linux CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/linux-build.yml?style=flat-square&label=Linux%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/linux-build.yml)

[Download](https://github.com/tomashale/BuluskyTV/releases) · [Platforms](#platforms-and-downloads) · [Features](#features) · [QR Sync](#qr-sync) · [Preview](#preview) · [Disclaimer](#disclaimer)

</div>

---

## Platforms and Downloads

Get builds from [Releases](https://github.com/tomashale/BuluskyTV/releases) or [Actions](https://github.com/tomashale/BuluskyTV/actions). Platforms are at different stages of completeness — Windows is the most complete, the rest are being filled in:

| Platform | Package | Install notes |
| :--- | :--- | :--- |
| **Windows** | Desktop build | Unzip and run; in-app update check supported |
| **Android phone/tablet** | Release APK (4 architectures) | Direct install; adapts to phone/tablet portrait & landscape and foldables — wide screens switch to split layout |
| **Android TV** | Release APK (4 architectures) | Remote D-pad / OK / Menu operation; push subscriptions over LAN by QR code |
| **iPhone (iOS)** | Unsigned IPA | Self-sign / sideload; adapts to foldable forms such as iPhone Duo and large wide screens with split layout |
| **iPad (iPadOS)** | Unsigned IPA | Same as above, wide-screen split view |
| **macOS** | Desktop app bundle | Drag into Applications; if blocked on first launch, allow it in System Settings → Privacy & Security |
| **Apple TV (tvOS)** | Unsigned IPA | Self-sign install; remote focus navigation |
| **Linux / Ubuntu** | linux-x64 / linux-arm64 archive | Unzip and run; requires system libvlc (`sudo apt install vlc`) |

---

## Features

* **Live subscriptions**: Import M3U / M3U8 / TXT / JSON / Xtream subscriptions; multi-source merge, same-name channels with switchable lines and automatic failover; fixed categories (All / Country / Language / Movies / Sports / News / Kids / Fashion & Travel) with automatic classification, EPG guide and channel logos; subscriptions can follow the publisher for auto-updates, dead lines are cleaned up automatically.
* **Media library mounts**: Mount **WebDAV, Emby, Jellyfin** and other media servers / network storage; scanning builds a poster wall and detail pages; NFO / posters / stills inside the mounted folders are used first, scraped metadata is cached locally and visible offline. Posters and ratings come only from your real resources — no fabricated data.
* **Immersive playback**: Full-screen playback hides all UI; tap or move the mouse to reveal the liquid-glass control layer; hardware decoding first with automatic software fallback; floating category capsules and channel cards over live full-screen video.
* **Liquid Glass UI**: One continuous full-screen background with no panel segmentation; real background-blur liquid glass (Apple native glassEffect, Windows Acrylic/refraction, Android real-time blur), adjustable strength, plus a solid "Normal" mode and follow-system option.
* **Foldable & wide-screen adaptation**: Layout adapts when foldable devices such as iPhone Duo and wide Android foldables open or close; wide screens switch to split view and denser poster walls, same on tablets and desktop.
* **No cloud, local privacy**: No Bulusky account and no cloud server; subscriptions, mount credentials (encrypted on-device), watch history, favorites and settings live only on your device.
* **Pure player**: No built-in or sold live/movie content, no third-party analytics or crash SDKs.

---

## QR Sync

> Bulusky is a pure player tool. It **does not include any live or movie sources** — all channels, subscriptions and media libraries are added by the user.

1. Import subscriptions or mount a media library on your phone first; a local profile is created automatically, with watch history and favorites stored on the phone.
2. The TV / Windows / Apple / Linux device shows a QR code; scan it with the phone and confirm the first pairing.
3. After pairing, subscriptions, mounts, watch history, favorites and settings sync over your LAN; paired devices on the same LAN sync new records automatically — no cloud account needed.

---

## Preview

> The images below are UI **mockups** for the 8 platforms (unified full-screen aurora background, liquid glass and horizontal navigation design), not real device screenshots; each will be replaced with a real screenshot after on-device or emulator acceptance.

<p align="center"><img src="docs/screenshots/preview-windows.svg" width="960" alt="Windows UI mockup"><br><sub>Windows</sub></p>

<p align="center"><img src="docs/screenshots/preview-macos.svg" width="960" alt="macOS UI mockup"><br><sub>macOS</sub></p>

<p align="center"><img src="docs/screenshots/preview-android-tv.svg" width="960" alt="Android TV UI mockup"><br><sub>Android TV</sub></p>

<p align="center"><img src="docs/screenshots/preview-tvos.svg" width="960" alt="Apple TV UI mockup"><br><sub>Apple TV (tvOS)</sub></p>

<p align="center"><img src="docs/screenshots/preview-linux.svg" width="960" alt="Linux UI mockup"><br><sub>Linux / Ubuntu</sub></p>

<p align="center"><img src="docs/screenshots/preview-ipad.svg" width="880" alt="iPad UI mockup"><br><sub>iPad (iPadOS)</sub></p>

<p align="center"><img src="docs/screenshots/preview-android-mobile.svg" width="420" alt="Android phone/tablet UI mockup"><br><sub>Android phone/tablet</sub></p>

<p align="center"><img src="docs/screenshots/preview-iphone.svg" width="420" alt="iPhone UI mockup"><br><sub>iPhone (iOS)</sub></p>

---

## Disclaimer

This project is a cross-platform media player implementation for technical and personal learning purposes only. It does not provide, store, or distribute any audio/video streams or third-party source addresses. Any subscriptions, mount addresses and external links imported by the user come from third parties; their availability, content compliance and security risks are for the user to judge and bear.
