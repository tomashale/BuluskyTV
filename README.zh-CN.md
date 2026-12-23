[English](README.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Deutsch](README.de.md) | [Español](README.es.md) | [Français](README.fr.md) | [Português](README.pt.md) | [Русский](README.ru.md) | [Italiano](README.it.md)

---

# Bulusky TV — 六端 GitHub Actions 就绪源码总包

推送至 GitHub 仓库根目录即可自动识别 `.github/workflows/`，触发 Android、Android TV、iOS、iPadOS、macOS、Windows 六端构建与发布。

## 核心特性
- **六端统一液态玻璃 UI** 与全局微光背景
- **折叠屏与大屏自适应布局**
- **设备端 AI 桥接**、可选 **BYOK（自带密钥）** 高级 AI 引擎及 **按需离线模型管理器**
- **11 语种国际化（`BuluskyL10n`）**，支持根据 IP 自动识别用户语言

## 目录结构
- `.github/workflows/` — CI/CD 工作流（`core-tests.yml`、`android-build.yml`、`apple-build.yml`、`windows-build.yml`）
- `bulusky_core/` — 共享核心、Schema、OTA 清单模板、SQLite 脚本与单元测试
- `bulusky_android/` — Android 手机端与 TV 端
- `bulusky_apple_complete/` — iOS、iPadOS 与 macOS SwiftUI 应用
- `bulusky_windows/` — Windows WinUI 3 (.NET 8) 应用
