"""Shared 4K HDR / high-bitrate playback routing & buffering profile for all 6 platforms."""
from dataclasses import dataclass
from urllib.parse import urlparse


@dataclass(frozen=True)
class HighBitratePlaybackProfile:
    vlc_network_caching_ms: int = 8000
    vlc_file_caching_ms: int = 5000
    live_caching_ms: int = 3000
    media3_min_buffer_ms: int = 15000
    media3_max_buffer_ms: int = 60000
    prefer_hardware_decoding: bool = True

    def choose_apple_engine(self, url: str, preferred_mode: str = "AUTO") -> str:
        mode = (preferred_mode or "AUTO").lower()
        if any(k in mode for k in ("vlc", "ffmpeg", "compat")):
            return "VLCKIT_COMPAT"
        if any(k in mode for k in ("av", "native", "system")):
            return "AVPLAYER_NATIVE"
        lower = (url or "").lower()
        path = urlparse(lower).path
        if path.endswith((".mp4", ".m4v", ".mov", ".m3u8")) or ".m3u8" in lower:
            return "AVPLAYER_NATIVE"
        return "VLCKIT_COMPAT"

    def choose_android_engine(self, url: str, preferred_mode: str = "AUTO") -> str:
        mode = (preferred_mode or "AUTO").lower()
        if any(k in mode for k in ("vlc", "compat")):
            return "LIBVLC_COMPAT"
        if any(k in mode for k in ("media3", "exo", "hw")):
            return "MEDIA3_HW"
        lower = (url or "").lower()
        if lower.endswith((".avi", ".wmv", ".rmvb", ".flv")) or lower.startswith("rtmp://"):
            return "LIBVLC_COMPAT"
        return "MEDIA3_HW"
