[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — 6-Platform GitHub Actions Ready Source Bundle

Push this repository directly to GitHub to automatically detect `.github/workflows/` and trigger cross-platform builds across Android, Android TV, iOS, iPadOS, macOS, and Windows.

## Key Features
- **Unified Liquid Glass UI** & ambient background across 6 platforms
- **Foldable & Large-Screen Adaptive Layouts**
- **On-Device AI Bridge**, optional **BYOK (Bring Your Own Key)** advanced AI engine, and **on-demand offline model manager**
- **11-Language i18n (`BuluskyL10n`)** with IP-based automatic language detection

## Directory Structure
- `.github/workflows/` — CI/CD workflows (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Shared core, schema, OTA manifest template, SQLite scripts & unit tests
- `bulusky_android/` — Android Mobile & Android TV apps
- `bulusky_apple_complete/` — iOS, iPadOS & macOS SwiftUI apps
- `bulusky_windows/` — Windows WinUI 3 (.NET 8) app
