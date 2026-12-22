# bulusky TV — 六端 GitHub Actions 就绪源码总包

解压后直接推送到 GitHub 仓库根目录，即可自动识别 `.github/workflows/` 并触发四平台构建校验。

## 目录结构

- `.github/workflows/` — 已置于根目录，路径已对齐：
  - `core-tests.yml`（共享核心 Schema 与单元测试）
  - `android-build.yml`（Android Mobile / TV Debug APK 编译）
  - `apple-build.yml`（SwiftPM `BuluskyCore` + `BuluskyAppleShared` macOS 编译）
  - `windows-build.yml`（Windows WinUI 3 .NET 8 编译）
- `bulusky_core/` — 共享核心、`bulusky_core_schema.json`、**六端 OTA 清单模板** `release_manifest.json`、SQLite 建表脚本与单元测试。
- `bulusky_android/` — Android Mobile & TV（新增 `AndroidDeviceDetector` 与 `UpdateEvaluator`）。
- `bulusky_apple_complete/` — Apple iOS / iPadOS / macOS 统一包（新增 `AppleDeviceDetector`、`UpdateEvaluator` 与 `VersionAndUpdateCard`）。
- `bulusky_windows/` — Windows 10/11 WinUI 3（新增 `UpdateAndDeviceService` 与系统/版本识别显示）。
- `docs/` — 架构说明、OpenAPI 3.1 联调规范与六端真机验收矩阵。
