# bulusky TV — 架构与发布基线

```mermaid
flowchart TB
  Core["Shared Core Protocol v1.0 (JSON Schema / SQLite / Parser / Classifier / Diagnostics / Pairing / OTA)"]
  Core --> AM["Android Mobile (Compose / Material 3 / Media3)"]
  Core --> ATV["Android TV (Leanback / D-pad / Media3)"]
  Core --> IOS["iOS (SwiftUI / AVFoundation / Keychain)"]
  Core --> IPAD["iPadOS (3-Column Split View / AVFoundation)"]
  Core --> MAC["macOS (Multi-Window / Shortcuts / Drag-Drop)"]
  Core --> WIN["Windows (C# / .NET 8 / WinUI 3 / Media Foundation)"]
```

## 分阶段交付清单

1. `bulusky_tv_core.zip` — 共享核心协议、SQLite 建表脚本、可运行 Python 核心及 12/12 通过的单元测试。
2. `bulusky_tv_android_scaffold.zip` — Android Mobile + Android TV 多模块 Gradle 工程源码骨架。
3. `bulusky_tv_apple_scaffold.zip` — iOS / iPadOS / macOS SwiftPM + SwiftUI 工程源码骨架。
4. `bulusky_tv_windows_scaffold.zip` — Windows 10/11 C# / .NET 8 / WinUI 3 工程源码骨架。
5. `bulusky_tv_cicd_and_qa_pack.zip` — GitHub Actions 多平台 CI 工作流、OpenAPI 3.1 联调规范、六端验收矩阵（如实区分 `UNIT_TESTED_IN_CORE` 与 `PENDING_DEVICE_TEST`）。

## 已知边界与合规说明

- 当前所有核心规则与数据模型均已在 Linux 沙盒通过单元测试验证；原生播放、4K/HDR10/Dolby Vision 输出链路、应用签名与真机交互必须在对应平台工具链与物理设备上实测后，方可更新 `qa_acceptance_matrix.csv` 为通过状态。
- Apple 平台不允许绕过 App Store/Developer ID 公证，亦不允许强制控制不支持的 Dolby Vision 解码路径；Windows 端对 MKV/DTS 需按许可审查要求决定是否集成 FFmpeg。
