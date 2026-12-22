# bulusky TV — Android Mobile + Android TV 工程骨架

采用 Gradle 多模块结构，与 `bulusky_core` v1.0 共享协议严格对齐。

## 模块划分

- `:core-domain` — Kotlin 统一数据模型、自动分类、PBKDF2 密码哈希与 URL 脱敏、M3U 内容识别与单频道错误隔离解析、HTTP 错误分类与 Dolby Vision `AUTO/ON/OFF` 策略。
- `:core-data` — Room 数据库实体与 DAO（`subscriptions`、`channels`、`favorites`、`epg_programs`），收藏表绑定稳定 `channelKey`，避免刷新订阅丢失收藏。
- `:core-player` — AndroidX Media3 (`ExoPlayer`) + `OkHttpDataSource` 适配层，支持自定义 HTTP Header 注入，并通过 `MediaCodecList` 与 `Display.HdrCapabilities` 真实探测 4K / HDR10 / HDR10+ / HLG / Dolby Vision Profile 5/7/8 能力。
- `:app-mobile` — Android 手机/平板端 Jetpack Compose + Material 3 独立入口。
- `:app-tv` — Android TV / Google TV 独立 Leanback 入口与 D-pad 遥控器按键映射（上下切台、左键频道列表、右键 EPG、确认键控制栏）。

## 本地编译步骤（Android Studio）

1. 使用 **Android Studio Ladybug+**（JDK 17+，Android SDK 35）打开本目录。
2. 等待 Gradle Sync 完成（首次需联网拉取 Maven 依赖）。
3. 分别选择运行配置：
   - `app-mobile` → 输出手机/平板 APK 或 AAB。
   - `app-tv` → 输出 Android TV APK（建议在电视或盒子真机验证遥控器焦点、HDMI HDR 与 Dolby Vision 输出）。

## 声明与边界

本工程在当前无 Android SDK / Gradle 的 Linux 环境中生成，**尚未在当前环境执行 Gradle 编译、APK 签名或真机测试**；不附带虚构 APK 或模拟测试报告。
