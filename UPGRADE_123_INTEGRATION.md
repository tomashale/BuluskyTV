# bulusky TV 1+2+3 合并升级包说明

本包为纯新增原生模块，不覆盖现有 CI/CD 或播放器主文件，确保 Android / Apple / Windows 现有绿灯构建零回归。

## 包含模块

1. **目录镜像轮询与多源故障切换**
   - `bulusky_core/bulusky_core/catalog_failover.py`
   - `bulusky_android/core-data/src/main/kotlin/com/bulusky/tv/data/CatalogFailover.kt`
   - `bulusky_apple_complete/Sources/BuluskyAppleShared/CatalogFailover.swift`
   - `bulusky_windows/Services/CatalogFailover.cs`
   - 始终先尝试原始 URL，再按用户配置的镜像前缀依次回退；支持按 `tvgId` 聚合多线路并切换备用源。

2. **局域网扫码上传订阅（内嵌轻量 HTTP 服务）**
   - `bulusky_android/core-data/src/main/kotlin/com/bulusky/tv/data/LanPlaylistUploadServer.kt`
   - 手机扫码访问 `http://<电视局域网IP>:8989/` 即可推送远程订阅链接或粘贴 M3U/TXT/JSON 内容到电视，零第三方云端依赖。

3. **增强型 EPG 引擎（Gzip + 磁盘 TTL 缓存 + 模糊匹配）**
   - `bulusky_core/bulusky_core/epg_enhanced.py`
   - `bulusky_android/core-data/src/main/kotlin/com/bulusky/tv/data/EnhancedEpgEngine.kt`
   - `bulusky_apple_complete/Sources/BuluskyAppleShared/EnhancedEpgEngine.swift`（注：Apple 端使用系统 `XMLParser` + TTL 扩展/模糊匹配；`.xml.gz` 如需解压可结合系统 `zlib`/预解压 XML）
   - `bulusky_windows/Services/EnhancedEpgEngine.cs`
   - 支持 `.xml.gz` 自动识别解压（Android/Windows/Python）、本地 6 小时 TTL 缓存，以及 `tvg-id` 精确匹配失败后的归一化模糊匹配（如 `CCTV-1 综合` -> `CCTV1`）。
