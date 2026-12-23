[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — 6 プラットフォーム対応 GitHub Actions ソースバンドル

このリポジトリを GitHub にプッシュすると、`.github/workflows/` を自動認識し、Android / Android TV / iOS / iPadOS / macOS / Windows のビルドを実行します。

## 主な機能
- **6 プラットフォーム統一 Liquid Glass UI** とアンビエント背景
- **折りたたみ端末・大画面向けアダプティブレイアウト**
- **オンデバイス AI ブリッジ**、任意の **BYOK（API キー持ち込み）** AI エンジン、**オンデマンド・オフラインモデル管理**
- **11 言語対応（`BuluskyL10n`）**（IP ベースの自動言語判定付き）

## ディレクトリ構成
- `.github/workflows/` — CI/CD ワークフロー（`core-tests.yml`, `android-build.yml`, `apple-build.yml`, `windows-build.yml`）
- `bulusky_core/` — 共有コア、スキーマ、OTA マニフェスト、SQLite スクリプト、ユニットテスト
- `bulusky_android/` — Android モバイル / Android TV アプリ
- `bulusky_apple_complete/` — iOS / iPadOS / macOS SwiftUI アプリ
- `bulusky_windows/` — Windows WinUI 3 (.NET 8) アプリ
