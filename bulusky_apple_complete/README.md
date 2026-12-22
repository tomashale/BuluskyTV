# bulusky TV — Apple 三端独立原生 SwiftUI 界面包

本包在之前 `BuluskyCore` 共享包的基础上，为 **iOS（iPhone）**、**iPadOS** 与 **macOS** 分别提供**完全独立、符合各端原生交互规范的 SwiftUI 界面代码**，而非将手机界面简单拉伸。

## 模块说明

- `Sources/BuluskyAppleShared/`
  - `BuluskyTheme.swift`：统一品牌色彩、中文分类名称/图标与 `HdrBadgeView`。
  - `BuluskyAppState.swift`：跨页面共享状态（频道筛选、稳定 `channelKey` 收藏、历史记录、Keychain 密码校验锁、订阅导入与播放控制）。
  - `ProtectionGateView.swift`：海外/成人分类密码解锁视图。
- `Apps/iOS/BuluskyIOSApp.swift`：iPhone 触控优先 `TabView`（首页 / 直播 / 订阅 / 诊断），内置 `AVRoutePickerView` AirPlay 按钮、横向分类胶囊、搜索、M3U 导入 Sheet 与六位配对码入口。
- `Apps/iPadOS/BuluskyIPadApp.swift`：iPad 三栏 `NavigationSplitView` 大屏工作区（分类与快捷入口 | 频道列表与搜索 | 播放窗口、上一台/下一台、画质与 Dolby Vision 切换）。
- `Apps/macOS/BuluskyMacApp.swift`：macOS 原生桌面界面，含 `WindowGroup` + `Settings`（`Cmd+,`）、菜单栏快捷键（`Space`、`↑`、`↓`）、`Table` 双击播放与右键菜单、文件拖放导入 M3U，以及右侧可折叠诊断 `inspector` 面板。

## 使用与边界说明

1. 将本包与 `bulusky_tv_apple_scaffold.zip` 中的 `BuluskyCore` 一起加入 Xcode 工程（iOS 17+ / iPadOS 17+ / macOS 14+），分别绑定三个平台 Target。
2. 当前 Linux 环境无 macOS / Xcode / Swift 编译器，代码**尚未在 Xcode 中执行真实编译、签名或真机验收**。
