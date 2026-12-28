# Bulusky for Linux / Ubuntu

Native Linux desktop client built with Avalonia and LibVLCSharp.

Current stage: M3U subscription import, channel list, LibVLC playback, whole-screen dark aurora layout, unified Bulusky branding.

Not yet verified: local compile, Ubuntu device playback, AppImage/deb packaging, liquid-glass shader, WebDAV library, EPG, QR sync, OTA.

Build on Ubuntu:

```bash
dotnet publish Bulusky.Linux.csproj -c Release -r linux-x64 --self-contained true
```

## Runtime dependency

Linux has no VideoLAN.LibVLC NuGet package; LibVLCSharp loads the system
libvlc at runtime. On Ubuntu install it first:

    sudo apt install vlc

## Tests

Headless unit tests (M3U/EPG parsing, settings persistence, fixed
categories, dead-route pruning) live in `bulusky_linux.Tests` and run in
CI before packaging:

    dotnet run --project bulusky_linux.Tests -c Release
