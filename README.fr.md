[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — Pack source 6 plateformes prêt pour GitHub Actions

Poussez ce dépôt sur GitHub pour détecter automatiquement `.github/workflows/` et lancer les compilations pour Android, Android TV, iOS, iPadOS, macOS et Windows.

## Fonctionnalités clés
- **Interface Liquid Glass unifiée** et arrière-plan ambiant sur 6 plateformes
- **Mises en page adaptatives pour écrans pliables et grands écrans**
- **Passerelle IA locale**, moteur IA avancé **BYOK (votre propre clé)** optionnel et **gestionnaire de modèles hors ligne à la demande**
- **Internationalisation en 11 langues (`BuluskyL10n`)** avec détection automatique par IP

## Structure du dépôt
- `.github/workflows/` — Workflows CI/CD (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Cœur partagé, schéma, manifeste OTA, scripts SQLite et tests unitaires
- `bulusky_android/` — Applications Android mobile et Android TV
- `bulusky_apple_complete/` — Applications SwiftUI iOS, iPadOS et macOS
- `bulusky_windows/` — Application Windows WinUI 3 (.NET 8)
