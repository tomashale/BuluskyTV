[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — 6개 플랫폼 GitHub Actions 소스 번들

이 저장소를 GitHub에 푸시하면 `.github/workflows/`를 자동으로 감지하여 Android, Android TV, iOS, iPadOS, macOS, Windows 빌드를 실행합니다.

## 주요 기능
- **6개 플랫폼 통합 Liquid Glass UI** 및 앰비언트 배경
- **폴더블 및 대화면 적응형 레이아웃**
- **온디바이스 AI 브리지**, 선택형 **BYOK(자체 키 사용)** 고급 AI 엔진, **온디맨드 오프라인 모델 관리자**
- **11개 언어 지원(`BuluskyL10n`)** 및 IP 기반 자동 언어 감지

## 디렉터리 구조
- `.github/workflows/` — CI/CD 워크플로 (`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`)
- `bulusky_core/` — 공유 코어, 스키마, OTA 매니페스트, SQLite 스크립트 및 단위 테스트
- `bulusky_android/` — Android 모바일 및 TV 앱
- `bulusky_apple_complete/` — iOS, iPadOS, macOS SwiftUI 앱
- `bulusky_windows/` — Windows WinUI 3 (.NET 8) 앱
