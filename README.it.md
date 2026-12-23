[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — Pacchetto sorgente multipiattaforma (6 piattaforme) per GitHub Actions

Carica questo repository su GitHub per rilevare automaticamente `.github/workflows/` e avviare le compilazioni per Android, Android TV, iOS, iPadOS, macOS e Windows.

## Funzionalità principali
- **Interfaccia Liquid Glass unificata** e sfondo ambientale su 6 piattaforme
- **Layout adattivi per pieghevoli e grandi schermi**
- **Bridge IA sul dispositivo**, motore IA avanzato **BYOK (usa la tua chiave)** opzionale e **gestore di modelli offline su richiesta**
- **Internazionalizzazione in 11 lingue (`BuluskyL10n`)** con rilevamento automatico tramite IP

## Struttura delle directory
- `.github/workflows/` — Workflow CI/CD (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Core condiviso, schema, manifest OTA, script SQLite e test unitari
- `bulusky_android/` — App Android Mobile e Android TV
- `bulusky_apple_complete/` — App SwiftUI per iOS, iPadOS e macOS
- `bulusky_windows/` — App Windows WinUI 3 (.NET 8)
