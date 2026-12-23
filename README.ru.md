[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — Исходный пакет для 6 платформ с поддержкой GitHub Actions

Загрузите этот репозиторий на GitHub, чтобы автоматически обнаружить `.github/workflows/` и запустить сборку для Android, Android TV, iOS, iPadOS, macOS и Windows.

## Основные возможности
- **Единый интерфейс Liquid Glass** и фоновая подсветка на 6 платформах
- **Адаптивная вёрстка для складных и больших экранов**
- **Локальный ИИ-мост**, опциональный движок **BYOK (собственный API-ключ)** и **менеджер офлайн-моделей по запросу**
- **Локализация на 11 языков (`BuluskyL10n`)** с автоматическим определением по IP

## Структура каталогов
- `.github/workflows/` — CI/CD рабочие процессы (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Общее ядро, схема, OTA-манифест, скрипты SQLite и модульные тесты
- `bulusky_android/` — Приложения Android Mobile и Android TV
- `bulusky_apple_complete/` — Приложения SwiftUI для iOS, iPadOS и macOS
- `bulusky_windows/` — Приложение Windows WinUI 3 (.NET 8)
