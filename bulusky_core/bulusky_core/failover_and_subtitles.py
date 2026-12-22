from __future__ import annotations
from dataclasses import dataclass
from typing import List, Optional

@dataclass
class FailoverDecision:
    action: str
    kernel: str
    target_url: str
    reason: str

class AutoFailoverPlanner:
    def __init__(self, urls: List[str], max_native_retries: int = 2) -> None:
        self.urls = [u for u in urls if u.strip()]
        self.max_native_retries = max_native_retries
        self.index = 0
        self.native_retries = 0
        self.kernel = "native"

    def current_url(self) -> str:
        return self.urls[self.index] if self.urls else ""

    def on_failure(self, error_category: str = "playback_error") -> FailoverDecision:
        if not self.urls:
            return FailoverDecision("give_up", self.kernel, "", "没有可用的播放源地址。")
        if error_category == "decoder_unsupported" and self.kernel == "native":
            self.kernel = "ffmpeg_vlc"
            return FailoverDecision("switch_ffmpeg", self.kernel, self.current_url(), "原生解码器不支持，自动切换至 FFmpeg/libVLC 内核。")
        if self.kernel == "native" and self.native_retries < self.max_native_retries:
            self.native_retries += 1
            return FailoverDecision("retry_native", self.kernel, self.current_url(), f"原生内核重试（第 {self.native_retries}/{self.max_native_retries} 次）。")
        if self.kernel == "native":
            self.kernel = "ffmpeg_vlc"
            return FailoverDecision("switch_ffmpeg", self.kernel, self.current_url(), "原生内核多次失败，自动切换至 FFmpeg/libVLC 兜底。")
        if self.index + 1 < len(self.urls):
            self.index += 1
            self.kernel = "native"
            self.native_retries = 0
            return FailoverDecision("switch_backup", self.kernel, self.current_url(), f"主源失败，自动切换到备用源 #{self.index + 1}。")
        return FailoverDecision("give_up", self.kernel, self.current_url(), "所有内核与备用源均已尝试失败。")

@dataclass
class AiSubtitleConfig:
    enabled: bool = False
    endpoint_url: str = ""
    target_language: str = "zh-CN"
    max_visible_lines: int = 2

@dataclass
class SubtitleCue:
    text: str
    translated_text: Optional[str] = None
    source_language: Optional[str] = None
    timestamp_ms: int = 0
