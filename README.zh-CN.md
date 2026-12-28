<div align="right">

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [Español](README.es.md) · [Português](README.pt.md) · [Italiano](README.it.md) · [Русский](README.ru.md)

</div>

<div align="center">

# Bulusky

**跨平台 IPTV 直播与媒体库播放器**

覆盖 Windows、Android 手机/平板、Android TV、iPhone、iPad、macOS、Apple TV（tvOS）与 Linux / Ubuntu，共 8 个平台。
沉浸式直播、影视库海报墙、局域网扫码同步，无云端账号，数据只存在本机。

[![Release](https://img.shields.io/github/v/release/tomashale/BuluskyTV?style=flat-square&color=4DA3FF)](https://github.com/tomashale/BuluskyTV/releases)
[![Apple CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/apple-build.yml?style=flat-square&label=Apple%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/apple-build.yml)
[![Multi CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/android-build.yml?style=flat-square&label=Multi%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/android-build.yml)
[![Linux CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/linux-build.yml?style=flat-square&label=Linux%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/linux-build.yml)

[下载安装包](https://github.com/tomashale/BuluskyTV/releases) · [支持平台](#支持平台与获取方式) · [功能](#功能) · [扫码同步](#扫码同步与推源) · [界面预览](#界面预览) · [免责声明](#免责声明)

</div>

---

## 支持平台与获取方式

前往 [Releases](https://github.com/tomashale/BuluskyTV/releases) 或 [Actions](https://github.com/tomashale/BuluskyTV/actions) 获取对应构建产物。各端进度不同，Windows 端最完整，其余平台持续补齐中：

| 平台 | 安装包形态 | 安装与使用说明 |
| :--- | :--- | :--- |
| **Windows** | 桌面构建包 | 解压运行，支持应用内检查更新 |
| **Android 手机/平板** | Release APK（4 种架构） | 直接安装；适配手机、平板横竖屏与折叠屏展开/合拢，宽屏自动切换分栏布局 |
| **Android TV** | Release APK（4 种架构） | 遥控器方向键/确认键/菜单键操作，局域网扫码推送订阅 |
| **iPhone（iOS）** | 未签名 IPA | 个人自签/侧载安装；适配 iPhone Duo 等折叠形态与大屏宽幅布局，展开后自动切换宽屏分栏 |
| **iPad（iPadOS）** | 未签名 IPA | 同上，宽屏分栏与快捷切换 |
| **macOS** | 桌面应用包 | 拖入「应用程序」；首次打开若被拦截，在「系统设置 → 隐私与安全性」中允许 |
| **Apple TV（tvOS）** | 未签名 IPA | 自签安装，遥控器焦点导航 |
| **Linux / Ubuntu** | linux-x64 / linux-arm64 压缩包 | 解压运行，需系统安装 libvlc（`sudo apt install vlc`） |

---

## 功能

* **直播订阅**：导入 M3U / M3U8 / TXT / JSON / Xtream 订阅，多源合并、同名频道多线路切换与自动故障转移；固定分类（全部 / 国家 / 语言 / 电影 / 体育 / 新闻 / 少儿 / 时尚旅游）自动归类，EPG 节目单与频道台标，订阅可跟随发布者自动更新，失效线路自动清理。
* **媒体库挂载**：支持挂载 **WebDAV、Emby、Jellyfin** 等媒体服务器与网络存储，扫描生成海报墙与详情页；优先使用挂载目录内的 NFO / 海报 / 剧照，刮削结果本地缓存、离线可见。海报与评分只来自你的真实资源，不造假数据。
* **沉浸式播放**：全屏播放时界面全部隐藏，点按/移动鼠标唤出液态玻璃控制层；硬件解码优先、失败自动软解重试；直播全屏画面上浮动分类胶囊与频道卡片。
* **液态玻璃界面**：整屏连续背景、无面板分割，真实背景模糊的液态玻璃（Apple 原生 glassEffect、Windows Acrylic/折射、Android 实时模糊），可调节强度，并提供实心「正常」模式与跟随系统。
* **折叠屏与宽屏适配**：iPhone Duo、安卓阔折叠等折叠设备展开/合拢时布局自适应，宽屏自动切换分栏与海报墙密度，平板与桌面同理。
* **无云端、本地隐私**：没有 Bulusky 账号与云端服务器；订阅、挂载凭据（本机加密）、观看记录、收藏与设置只存在设备本地。
* **纯播放器**：不内置、不销售任何直播或影视内容，无第三方统计/崩溃 SDK。

---

## 扫码同步与推源

> Bulusky 为纯播放器工具，**不内置任何直播或影视源**，所有频道、订阅与媒体库均由用户自行添加。

1. 手机先导入订阅或挂载媒体库，本地档案自动创建，观看记录与收藏存在手机上。
2. 电视 / Windows / Apple / Linux 端显示二维码，手机扫码确认首次配对。
3. 配对后订阅、挂载、观看记录、收藏与设置经局域网同步；已配对设备在同一局域网内自动同步新记录，无需云端账号。

---

## 界面预览

> 以下为 8 个平台的界面**效果图**（统一整屏极光背景、液态玻璃与横排导航设计），不是实机截图；各端实机或模拟器验收截图完成后将逐张替换为真实截图。

<p align="center"><img src="docs/screenshots/preview-windows.svg" width="960" alt="Windows 界面效果图"><br><sub>Windows</sub></p>

<p align="center"><img src="docs/screenshots/preview-macos.svg" width="960" alt="macOS 界面效果图"><br><sub>macOS</sub></p>

<p align="center"><img src="docs/screenshots/preview-android-tv.svg" width="960" alt="Android TV 界面效果图"><br><sub>Android TV</sub></p>

<p align="center"><img src="docs/screenshots/preview-tvos.svg" width="960" alt="Apple TV（tvOS） 界面效果图"><br><sub>Apple TV（tvOS）</sub></p>

<p align="center"><img src="docs/screenshots/preview-linux.svg" width="960" alt="Linux / Ubuntu 界面效果图"><br><sub>Linux / Ubuntu</sub></p>

<p align="center"><img src="docs/screenshots/preview-ipad.svg" width="880" alt="iPad（iPadOS） 界面效果图"><br><sub>iPad（iPadOS）</sub></p>

<p align="center"><img src="docs/screenshots/preview-android-mobile.svg" width="420" alt="Android 手机/平板 界面效果图"><br><sub>Android 手机/平板</sub></p>

<p align="center"><img src="docs/screenshots/preview-iphone.svg" width="420" alt="iPhone（iOS） 界面效果图"><br><sub>iPhone（iOS）</sub></p>

---

## 免责声明

本项目仅作为跨平台媒体播放器技术实现与个人学习交流使用，不提供、不存储、不分发任何音视频流媒体节目或第三方源地址。用户导入的任何订阅源、挂载地址及外部链接均由第三方提供，相关可用性、内容合规性与安全风险由用户自行判断与承担。
