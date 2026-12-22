# bulusky TV — Windows 10/11 (WinUI 3) 工程骨架

采用 **C# / .NET 8 / WinUI 3 / Windows App SDK / MVVM / SQLite** 架构，与 `bulusky_core` v1.0 协议严格对齐。

## 结构

- `BuluskyTV.Windows.csproj` — .NET 8 Windows 目标项目文件（含 Windows App SDK、`Microsoft.Data.Sqlite` 与 MSIX 工具支持）。
- `Package.appxmanifest` — Windows 10/11 应用清单（含网络、摄像头扫码与 `runFullTrust` 能力）。
- `Models/CoreModels.cs` — 与共享协议一致的平台、频道、分类、HDR/Dolby Vision 枚举与记录类型。
- `Services/SecurityService.cs` — PBKDF2-HMAC-SHA256 随机盐密码哈希与 URL 凭据脱敏。
- `Services/ChannelClassifier.cs` — 自动频道分类器（支持手动覆盖）。
- `Services/WindowsPlaybackAdapter.cs` — 可插拔 `IMediaPlayerEngine` 接口与 `MediaFoundationEngine` 适配骨架（预留经许可审查的 FFmpeg 组件接入点）。
- `ViewModels/MainViewModel.cs` — MVVM 状态管理。
- `MainWindow.xaml` / `MainWindow.xaml.cs` — 深色桌面主界面与快捷键入口。

## Windows 构建与打包步骤

1. 在 **Windows 10/11** 安装 **Visual Studio 2022**（勾选 ".NET Desktop Development" 与 "Windows App SDK C# Templates"）。
2. 打开 `BuluskyTV.Windows.csproj` 并还原 NuGet 包。
3. 使用 Visual Studio 发布向导或 `dotnet publish` 生成 **EXE / MSIX**，并配置代码签名证书与 SHA-256 校验清单。
4. 在不同 GPU 与 HDR 显示器上实测 Media Foundation / 可选 FFmpeg 的 4K、HDR10 与 Dolby Vision 链路。

## 声明与边界

本工程在当前无 Windows SDK / .NET 编译器的 Linux 环境中生成，**尚未编译为 EXE/MSIX 或经过真机测试**；不虚构安装包或测试报告。
