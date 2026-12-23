[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — Paquete fuente multiplataforma (6 plataformas) para GitHub Actions

Sube este repositorio a GitHub para detectar automáticamente `.github/workflows/` y compilar para Android, Android TV, iOS, iPadOS, macOS y Windows.

## Características principales
- **Interfaz Liquid Glass unificada** y fondo ambiental en 6 plataformas
- **Diseños adaptativos para plegables y pantallas grandes**
- **Puente de IA en el dispositivo**, motor de IA avanzado **BYOK (usa tu propia clave)** opcional y **gestor de modelos sin conexión bajo demanda**
- **Internacionalización en 11 idiomas (`BuluskyL10n`)** con detección automática por IP

## Estructura de directorios
- `.github/workflows/` — Flujos CI/CD (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — Núcleo compartido, esquema, manifiesto OTA, scripts SQLite y pruebas unitarias
- `bulusky_android/` — Aplicaciones Android móvil y Android TV
- `bulusky_apple_complete/` — Aplicaciones SwiftUI para iOS, iPadOS y macOS
- `bulusky_windows/` — Aplicación Windows WinUI 3 (.NET 8)
