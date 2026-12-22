from __future__ import annotations

import hashlib
import hmac
from dataclasses import dataclass
from typing import List, Tuple

from .models import Platform


@dataclass
class OtaManifest:
    platform: Platform
    version_name: str
    version_code: int
    download_url: str
    sha256: str
    package_name: str
    min_os_version: str
    release_notes: str
    mandatory: bool
    published_at: str


def _parse_version_tuple(version_str: str) -> Tuple[int, ...]:
    parts = []
    for seg in version_str.strip().split("."):
        try:
            parts.append(int(seg))
        except ValueError:
            parts.append(0)
    return tuple(parts)


def verify_sha256_digest(payload: bytes, expected_hex: str) -> bool:
    actual = hashlib.sha256(payload).hexdigest()
    return hmac.compare_digest(actual.lower(), expected_hex.strip().lower())


def validate_ota_manifest(
    manifest: OtaManifest,
    current_platform: Platform,
    current_version_code: int,
    current_os_version: str,
) -> Tuple[bool, List[str]]:
    """Validate an OTA update manifest against platform rules and security requirements."""
    reasons: List[str] = []

    if manifest.platform != current_platform:
        reasons.append(f"platform_mismatch: expected {current_platform.value}, got {manifest.platform.value}")
    if not manifest.download_url.lower().startswith("https://"):
        reasons.append("insecure_download_url: HTTPS is required.")
    if len(manifest.sha256.strip()) != 64:
        reasons.append("invalid_sha256_length")
    if _parse_version_tuple(current_os_version) < _parse_version_tuple(manifest.min_os_version):
        reasons.append(
            f"os_version_too_low: current {current_os_version} < required {manifest.min_os_version}"
        )
    if manifest.version_code <= current_version_code:
        reasons.append("no_newer_version")

    return len(reasons) == 0, reasons
