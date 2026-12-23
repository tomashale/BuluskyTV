[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — 六端 GitHub Actions 就緒原始碼總包

推送至 GitHub 儲存庫根目錄即可自動識別 `.github/workflows/`，觸發 Android、Android TV、iOS、iPadOS、macOS、Windows 六端建置與發佈。

## 核心特色
- **六端統一液態玻璃 UI** 與全域微光背景
- **摺疊螢幕與大螢幕自適應版面**
- **裝置端 AI 橋接**、可選 **BYOK（自備金鑰）** 進階 AI 引擎及 **按需離線模型管理器**
- **11 語種國際化（`BuluskyL10n`）**，支援依 IP 自動識別使用者語言

## 目錄結構
- `.github/workflows/` — CI/CD 工作流程（`core-tests.yml`、`android-build.yml`、`apple-build.yml`、`windows-build.yml`）
- `bulusky_core/` — 共享核心、Schema、OTA 清單範本、SQLite 腳本與單元測試
- `bulusky_android/` — Android 手機端與 TV 端
- `bulusky_apple_complete/` — iOS、iPadOS 與 macOS SwiftUI 應用
- `bulusky_windows/` — Windows WinUI 3 (.NET 8) 應用
