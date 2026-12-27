<div align="center">

# Bulusky TV

**跨平台极简 IPTV 直播与媒体播放器**

覆盖 Android、Android TV、iOS、iPadOS、macOS 与 Windows。  
聚焦沉浸式 IPTV 直播体验、遥控器快捷交互、局域网扫码推源与本地隐私存储。

[![Release](https://img.shields.io/github/v/release/tomashale/BuluskyTV?style=flat-square&color=4DA3FF)](https://github.com/tomashale/BuluskyTV/releases)
[![Apple CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/apple-build.yml?style=flat-square&label=Apple%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/apple-build.yml)
[![Android CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/android-build.yml?style=flat-square&label=Android%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/android-build.yml)
[![Windows CI](https://img.shields.io/github/actions/workflow/status/tomashale/BuluskyTV/windows-build.yml?style=flat-square&label=Windows%20Build)](https://github.com/tomashale/BuluskyTV/actions/workflows/windows-build.yml)

[下载安装包](https://github.com/tomashale/BuluskyTV/releases) · [核心设计](#核心设计) · [扫码推源](#扫码推源) · [界面预览](#界面预览) · [免责声明](#免责声明)

</div>

---

## 支持平台与获取方式

前往 [Releases](https://github.com/tomashale/BuluskyTV/releases) 或 [Actions](https://github.com/tomashale/BuluskyTV/actions) 获取对应构建产物：

| 平台 | 安装包形态 | 安装与使用说明 |
| :--- | :--- | :--- |
| **Android** | Release APK | 直接安装使用，适配手机与平板横竖屏 |
| **Android TV** | Release APK | 支持电视遥控器方向键、确认键与菜单键操作，可通过局域网扫码推送订阅 |
| **iOS** | 未签名 IPA | 使用个人自签/侧载工具签名安装 |
| **iPadOS** | 未签名 IPA | 同上，支持宽屏分栏与快捷切换 |
| **macOS** | 桌面应用包 | 拖入「应用程序」使用；首次打开若被拦截，可在「系统设置 → 隐私与安全性」中允许 |
| **Windows** | 桌面构建包 | 解压或按构建产物说明运行 |

---

## 核心设计

* **默认「全部频道」直达**：导入 M3U / M3U8 订阅后直接展示全部可用频道，无需先在分类里逐个翻找。
* **沉浸式直播与遥控器交互**：电视端以全屏播放为核心，支持方向键切台、确认键呼出半透明频道列表与播放控制、菜单键直达设置与扫码推源，前台不常驻技术调试参数。
* **左右分栏「扫码推源」**：电视端通过局域网地址与二维码接收手机推送的订阅链接，左侧管理已导入订阅源，右侧常驻展示扫码与访问地址。
* **统一深海蓝/电光青视觉**：全端收敛至深海暗色与电光蓝/青高亮体系，硬件能力、HDR/杜比开关、遥测指标与诊断日志统一收拢进「设置 → 高级与诊断」二级页面。

---

## 扫码推源

> Bulusky TV 为纯播放器工具，**不内置任何直播或影视源**，所有频道与订阅均由用户自行添加。

1. 确保手机与电视处于同一局域网。
2. 在电视端进入 **设置 → 扫码推源**（或通过遥控器菜单键呼出），查看右侧显示的局域网地址与二维码。
3. 手机扫码或用浏览器打开该地址，填写订阅名称与 M3U / 订阅链接后推送即可。

---

## 界面预览

> 实机或模拟器/桌面新界面截图放入 `docs/screenshots/` 后，以下位置将自动展示：

| iOS / iPadOS 直播 | Android TV 沉浸播放与分栏推源 | macOS / Windows 桌面端 |
| :---: | :---: | :---: |
| ![iOS Preview](docs/screenshots/ios-live.png) | ![TV Preview](docs/screenshots/tv-live.png) | ![Desktop Preview](docs/screenshots/desktop-view.png) |

---

## 免责声明

本项目仅作为开源跨平台媒体播放器技术实现与个人学习交流使用，不提供、不存储、不分发任何音视频流媒体节目或第三方源地址。用户导入的任何订阅源及外部链接均由第三方提供，相关可用性、内容合规性与安全风险由用户自行判断与承担。

## 鐣岄潰棰勮

> 浠ヤ笅涓烘寜 Windows 绔摑鐗堢敓鎴愮殑鐣岄潰鏁堟灉鍥撅紝姣忎釜绔?3 寮狅紝Logo 宸茬粺涓€锛涘疄鏈烘垨妯℃嫙鍣ㄩ獙鏀舵埅鍥惧畬鎴愬悗灏嗘浛鎹负鐪熷疄鎴浘銆?
| iOS / iPadOS | Android TV | macOS / Windows 妗岄潰绔?|
| :---: | :---: | :---: |
| ![iOS Home](docs/screenshots/ios-home.png) | ![TV Home](docs/screenshots/tv-home.png) | ![Desktop Home](docs/screenshots/desktop-home.png) |
| ![iOS Live](docs/screenshots/ios-live.png) | ![TV Live](docs/screenshots/tv-live.png) | ![Desktop Live](docs/screenshots/desktop-live.png) |
| ![iOS Detail](docs/screenshots/ios-detail.png) | ![TV Detail](docs/screenshots/tv-detail.png) | ![Desktop Settings](docs/screenshots/desktop-settings.png) |
