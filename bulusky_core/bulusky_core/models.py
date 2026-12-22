from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime
from enum import Enum
from typing import Dict, List, Optional


class Platform(str, Enum):
    ANDROID_MOBILE = "android_mobile"
    ANDROID_TV = "android_tv"
    IOS = "ios"
    IPADOS = "ipados"
    MACOS = "macos"
    WINDOWS = "windows"


class ChannelStatus(str, Enum):
    UNCHECKED = "unchecked"
    AVAILABLE = "available"
    CHECK_FAILED = "check_failed"
    NETWORK_ERROR = "network_error"
    AUTH_FAILED = "auth_failed"
    TEMPORARILY_UNREACHABLE = "temporarily_unreachable"
    UNSUPPORTED_FORMAT = "unsupported_format"


class ChannelCategory(str, Enum):
    DOMESTIC = "domestic"
    OVERSEAS = "overseas"
    HK_MO_TW = "hk_mo_tw"
    SPORTS = "sports"
    NEWS = "news"
    MOVIES = "movies"
    TV_SERIES = "tv_series"
    KIDS = "kids"
    MUSIC = "music"
    ADULT = "adult"
    OTHER = "other"


class HdrType(str, Enum):
    SDR = "sdr"
    HLG = "hlg"
    HDR10 = "hdr10"
    HDR10_PLUS = "hdr10_plus"
    DOLBY_VISION_P5 = "dolby_vision_p5"
    DOLBY_VISION_P7 = "dolby_vision_p7"
    DOLBY_VISION_P8 = "dolby_vision_p8"


class DolbyVisionMode(str, Enum):
    AUTO = "auto"
    ON = "on"
    OFF = "off"


@dataclass
class Channel:
    id: str
    channel_key: str
    subscription_id: str
    name: str
    stream_url: str
    tvg_id: Optional[str] = None
    tvg_name: Optional[str] = None
    logo_url: Optional[str] = None
    raw_group: Optional[str] = None
    category: ChannelCategory = ChannelCategory.OTHER
    category_manual_override: bool = False
    status: ChannelStatus = ChannelStatus.UNCHECKED
    status_message: Optional[str] = None
    http_headers: Dict[str, str] = field(default_factory=dict)
    detected_format: Optional[str] = None


@dataclass
class ImportIssue:
    line_number: int
    reason: str
    raw_snippet: str = ""


@dataclass
class ImportReport:
    subscription_id: str
    detected_format: str
    total_entries: int
    parsed_channels: int
    skipped_invalid: int
    duplicate_count: int
    epg_url: Optional[str] = None
    category_counts: Dict[str, int] = field(default_factory=dict)
    issues: List[ImportIssue] = field(default_factory=list)


@dataclass
class EpgProgram:
    id: str
    channel_tvg_id: str
    title: str
    start_utc: datetime
    end_utc: datetime
    description: Optional[str] = None
    category: Optional[str] = None


@dataclass
class VideoCapability:
    platform: Platform
    device_model: str
    os_version: str
    max_width: int
    max_height: int
    hardware_decode_supported: bool = True
    supported_video_codecs: List[str] = field(default_factory=list)
    supported_audio_codecs: List[str] = field(default_factory=list)
    supported_hdr_types: List[HdrType] = field(default_factory=lambda: [HdrType.SDR])
    display_supports_hdr: bool = False
    hdmi_output_capable: bool = False
