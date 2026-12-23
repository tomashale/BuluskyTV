[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — Pacote fonte de 6 plataformas pronto para GitHub Actions

Envie este repositório para o GitHub para detectar automaticamente `.github/workflows/` e iniciar compilações para Android, Android TV, iOS, iPadOS, macOS e Windows.

## Principais recursos
- **Interface Liquid Glass unificada** e fundo ambiente em 6 plataformas
- **Layouts adaptativos para dobráveis e telas grandes**
- **Ponte de IA no dispositivo**, motor de IA avançado **BYOK (traga sua própria chave)** opcional e **gerenciador de modelos offline sob demanda**
- **Internacionalização em 11 idiomas (`BuluskyL10n`)** com detecção automática por IP

## Estrutura de diretórios
- `.github/workflows/` — Workflows CI/CD (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Núcleo compartilhado, schema, manifesto OTA, scripts SQLite e testes unitários
- `bulusky_android/` — Aplicativos Android Mobile e Android TV
- `bulusky_apple_complete/` — Aplicativos SwiftUI para iOS, iPadOS e macOS
- `bulusky_windows/` — Aplicativo Windows WinUI 3 (.NET 8)
