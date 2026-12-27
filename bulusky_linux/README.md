# Bulusky for Linux / Ubuntu

Native Linux desktop client built with Avalonia and LibVLCSharp.

Current stage: M3U subscription import, channel list, LibVLC playback, whole-screen dark aurora layout, unified Bulusky branding.

Not yet verified: local compile, Ubuntu device playback, AppImage/deb packaging, liquid-glass shader, WebDAV library, EPG, QR sync, OTA.

Build on Ubuntu:

```bash
dotnet publish Bulusky.Linux.csproj -c Release -r linux-x64 --self-contained true
```
