# bulusky TV — 共享核心与可运行测试包 (v1.0.0)

本包为 bulusky TV 六端（Android Mobile / Android TV / iOS / iPadOS / macOS / Windows）的**零第三方依赖共享核心协议、参考实现与自动化测试套件**，可直接在 Python 3.10+ 环境中离线运行与验证。

## 目录结构

- `schemas/bulusky_core_schema.json`：覆盖 11 个核心实体的版本化 JSON Schema（Draft 2020-12）。
- `db/schema.sql`：跨平台 SQLite 3 建表、索引与迁移记录脚本（收藏表使用稳定 `channel_key`，订阅刷新不丢收藏）。
- `bulusky_core/`：共享核心模块参考实现
  - `models.py`：平台、频道状态、分类、HDR/Dolby Vision 模式与能力数据模型。
  - `classifier.py`：频道自动分类（国内、港澳台、海外、体育、新闻、电影、电视剧、儿童、音乐、成人、其他）及手动覆盖。
  - `security.py`：PBKDF2-HMAC-SHA256 随机盐密码哈希、常量时间校验，以及 URL/日志凭据脱敏。
  - `subscription_parser.py`：基于内容识别 M3U 订阅、HLS 播放清单、XMLTV 与 Xtream JSON；支持中文名、特殊字符 URL 编码、VLCOPT/管道 Header、单频道错误隔离与导入报告。
  - `epg_parser.py`：XMLTV 安全解析器（异常不阻断视频播放）、时区转 UTC、当前/下期节目查询。
  - `diagnostics.py`：HTTP/DNS/TLS/超时错误分类、Dolby Vision `AUTO`/`ON`/`OFF` 策略与如实回退、本地 AI 故障诊断报告（强制脱敏）。
  - `pairing.py`：动态二维码与六位配对码管理、短时令牌过期、防重放 Nonce 与授权撤销。
  - `ota.py`：六端独立 OTA 清单校验（HTTPS、平台匹配、版本比较、最低系统版本、SHA-256 校验）。
- `samples/`：离线测试样本（M3U、HLS、XMLTV、Xtream JSON）。
- `tests/test_bulusky_core.py`：自动化单元测试套件。

## 运行测试

```bash
python3 -m unittest discover -s tests -v
```

## 边界说明

本包交付的是经过实测验证的**共享核心、数据协议与数据库基线**。原生视频播放引擎（Media3 / AVFoundation / Media Foundation）、硬件 4K/HDR/Dolby Vision 输出链路、平台专属 UI 与 APK/IPA/DMG/EXE/MSIX 签名安装包，需在对应的 Android Studio、Xcode 与 Visual Studio/Windows App SDK 构建环境及真机上实现与验收。
