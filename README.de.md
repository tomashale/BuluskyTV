[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — 6-Plattformen GitHub Actions Quellpaket

Laden Sie dieses Repository auf GitHub hoch, um `.github/workflows/` automatisch zu erkennen und Builds für Android, Android TV, iOS, iPadOS, macOS und Windows zu starten.

## Hauptfunktionen
- **Einheitliches Liquid-Glass-UI** & Ambient-Hintergrund auf 6 Plattformen
- **Adaptive Layouts für Foldables & große Bildschirme**
- **On-Device-KI-Bridge**, optionales **BYOK (Bring Your Own Key)** KI-Engine und **On-Demand-Offline-Modellmanager**
- **11-Sprachen-i18n (`BuluskyL10n`)** mit automatischer IP-basierter Spracherkennung

## Verzeichnisstruktur
- `.github/workflows/` — CI/CD-Workflows (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Gemeinsamer Kern, Schema, OTA-Manifest, SQLite-Skripte & Unit-Tests
- `bulusky_android/` — Android Mobile- & Android TV-Apps
- `bulusky_apple_complete/` — iOS-, iPadOS- & macOS-SwiftUI-Apps
- `bulusky_windows/` — Windows WinUI 3 (.NET 8) App
