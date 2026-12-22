"""bulusky TV - Shared Core Package (v1.0.0)."""

from .classifier import classify_channel
from .diagnostics import (
    classify_http_error,
    diagnose_playback_failure,
    resolve_dolby_vision_policy,
)
from .epg_parser import EpgLookupResult, get_now_and_next, parse_xmltv_safe
from .models import (
    Channel,
    ChannelCategory,
    ChannelStatus,
    DolbyVisionMode,
    EpgProgram,
    HdrType,
    ImportReport,
    Platform,
    VideoCapability,
)
from .ota import OtaManifest, validate_ota_manifest, verify_sha256_digest
from .pairing import PairingManager
from .security import (
    hash_password,
    redact_sensitive_text,
    redact_url,
    verify_password,
)
from .subscription_parser import (
    DetectedFormat,
    detect_content_format,
    parse_m3u_playlist,
    parse_xtream_streams,
)

__all__ = [
    "Channel",
    "ChannelCategory",
    "ChannelStatus",
    "DetectedFormat",
    "DolbyVisionMode",
    "EpgLookupResult",
    "EpgProgram",
    "HdrType",
    "ImportReport",
    "OtaManifest",
    "PairingManager",
    "Platform",
    "VideoCapability",
    "classify_channel",
    "classify_http_error",
    "detect_content_format",
    "diagnose_playback_failure",
    "get_now_and_next",
    "hash_password",
    "parse_m3u_playlist",
    "parse_xmltv_safe",
    "parse_xtream_streams",
    "redact_sensitive_text",
    "redact_url",
    "resolve_dolby_vision_policy",
    "validate_ota_manifest",
    "verify_password",
    "verify_sha256_digest",
]
