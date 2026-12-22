from __future__ import annotations

import hashlib
import json
import re
from collections import Counter
from enum import Enum
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import quote, urlsplit, urlunsplit

from .classifier import classify_channel
from .models import Channel, ChannelStatus, ImportIssue, ImportReport


class DetectedFormat(str, Enum):
    M3U_PLAYLIST = "m3u_playlist"
    HLS_MASTER = "hls_master"
    HLS_MEDIA = "hls_media"
    XMLTV_EPG = "xmltv_epg"
    XTREAM_JSON = "xtream_json"
    UNKNOWN = "unknown"


_ATTR_PATTERN = re.compile(r'([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"|([A-Za-z0-9_-]+)\s*=\s*([^\s,]+)')
_SUPPORTED_SCHEMES = {"http", "https", "rtsp", "rtmp", "udp", "rtp", "file"}


def detect_content_format(content: str, hint_url: str = "") -> DetectedFormat:
    """Detect playlist/media/EPG format strictly by inspecting content first."""
    stripped = (content or "").lstrip("\ufeff \t\r\n")
    if not stripped:
        return DetectedFormat.UNKNOWN

    lower_head = stripped[:2048].lower()

    if lower_head.startswith("<?xml") or "<tv" in lower_head:
        if "<programme" in lower_head or "<channel" in lower_head or "<tv" in lower_head:
            return DetectedFormat.XMLTV_EPG

    if stripped[0] in "[{":
        try:
            data = json.loads(stripped)
            if isinstance(data, list) and data and isinstance(data[0], dict):
                keys = set(data[0].keys())
                if {"stream_id", "name"} & keys or "direct_source" in keys:
                    return DetectedFormat.XTREAM_JSON
            if isinstance(data, dict) and (
                "user_info" in data or "server_info" in data or "available_channels" in data
            ):
                return DetectedFormat.XTREAM_JSON
        except json.JSONDecodeError:
            pass

    if "#extm3u" in lower_head:
        # Distinguish HLS master/media playlists from M3U IPTV channel lists.
        if "#ext-x-stream-inf" in lower_head:
            return DetectedFormat.HLS_MASTER
        if any(tag in lower_head for tag in ("#ext-x-targetduration", "#ext-x-media-sequence", "#ext-x-endlist")):
            return DetectedFormat.HLS_MEDIA
        return DetectedFormat.M3U_PLAYLIST

    if "#extinf:" in lower_head:
        return DetectedFormat.M3U_PLAYLIST

    # Weak fallback only if content is ambiguous.
    if hint_url.lower().endswith(".xml"):
        return DetectedFormat.XMLTV_EPG
    return DetectedFormat.UNKNOWN


def normalize_stream_url(raw_url: str) -> str:
    """Trim whitespace and percent-encode unsafe path/query characters without breaking existing escapes."""
    cleaned = raw_url.strip()
    if "|" in cleaned:
        cleaned = cleaned.split("|", 1)[0].strip()
    parts = urlsplit(cleaned)
    if parts.scheme.lower() not in _SUPPORTED_SCHEMES or not (parts.netloc or parts.scheme.lower() == "file"):
        raise ValueError(f"Unsupported or invalid stream URL scheme: {parts.scheme or 'none'}")
    safe_path = quote(parts.path, safe="/%:@!$&'()*+,;=-._~")
    safe_query = quote(parts.query, safe="=&/%:@!$'()*+,;-._~?")
    return urlunsplit((parts.scheme.lower(), parts.netloc, safe_path, safe_query, ""))


def _extract_inline_headers(raw_url: str) -> Tuple[str, Dict[str, str]]:
    """Parse VLC/IPTV pipe-delimited HTTP headers appended to stream URLs."""
    headers: Dict[str, str] = {}
    if "|" not in raw_url:
        return raw_url.strip(), headers
    url_part, header_part = raw_url.split("|", 1)
    for pair in header_part.split("&"):
        if "=" not in pair:
            continue
        k, v = pair.split("=", 1)
        key = k.strip()
        val = v.strip().strip('"')
        low = key.lower()
        if low in {"user-agent", "ua"}:
            headers["User-Agent"] = val
        elif low in {"referer", "referrer"}:
            headers["Referer"] = val
        elif low == "cookie":
            headers["Cookie"] = val
        elif key:
            headers[key] = val
    return url_part.strip(), headers


def _parse_extinf_line(line: str) -> Tuple[Dict[str, str], str]:
    body = line[len("#EXTINF:") :].strip()
    attrs: Dict[str, str] = {}

    # Split display name at the last comma outside quotes.
    in_quotes = False
    split_idx = -1
    for idx, ch in enumerate(body):
        if ch == '"':
            in_quotes = not in_quotes
        elif ch == "," and not in_quotes:
            split_idx = idx
    meta_part = body[:split_idx] if split_idx != -1 else body
    name_part = body[split_idx + 1 :].strip() if split_idx != -1 else ""

    for m in _ATTR_PATTERN.finditer(meta_part):
        if m.group(1) is not None:
            attrs[m.group(1).lower()] = m.group(2).strip()
        elif m.group(3) is not None:
            attrs[m.group(3).lower()] = m.group(4).strip()

    return attrs, name_part


def _detect_stream_format(url: str) -> Optional[str]:
    path = urlsplit(url).path.lower()
    if path.endswith(".m3u8"):
        return "hls"
    if path.endswith(".mpd"):
        return "dash"
    if path.endswith(".ts") or path.endswith(".mpegts"):
        return "mpeg-ts"
    if path.endswith(".mkv"):
        return "mkv"
    if path.endswith(".mp4"):
        return "mp4"
    return None


def _make_channel_key(name: str, tvg_id: Optional[str], stream_url: str) -> str:
    anchor = (tvg_id or name or stream_url).strip().lower()
    return hashlib.sha1(anchor.encode("utf-8")).hexdigest()[:16]


def parse_m3u_playlist(content: str, subscription_id: str) -> Tuple[List[Channel], ImportReport]:
    """Parse an M3U IPTV subscription with fault isolation per channel."""
    detected = detect_content_format(content)
    if detected in (DetectedFormat.HLS_MASTER, DetectedFormat.HLS_MEDIA):
        report = ImportReport(
            subscription_id=subscription_id,
            detected_format=detected.value,
            total_entries=0,
            parsed_channels=0,
            skipped_invalid=0,
            duplicate_count=0,
            issues=[ImportIssue(line_number=1, reason="Input is an HLS video playlist, not an M3U channel list.")],
        )
        return [], report

    lines = content.lstrip("\ufeff").splitlines()
    channels: List[Channel] = []
    issues: List[ImportIssue] = []
    seen_keys: set[str] = set()
    category_counter: Counter[str] = Counter()

    epg_url: Optional[str] = None
    pending_attrs: Optional[Dict[str, str]] = None
    pending_name: str = ""
    pending_headers: Dict[str, str] = {}
    pending_group: Optional[str] = None
    pending_line: int = 0
    total_entries = 0
    skipped = 0
    duplicates = 0

    for idx, raw_line in enumerate(lines, start=1):
        line = raw_line.strip()
        if not line:
            continue

        if line.upper().startswith("#EXTM3U"):
            m = re.search(r'(?:x-tvg-url|url-tvg)\s*=\s*"([^"]+)"', line, flags=re.IGNORECASE)
            if m:
                epg_url = m.group(1).strip()
            continue

        if line.upper().startswith("#EXTINF:"):
            total_entries += 1
            pending_attrs, pending_name = _parse_extinf_line(line)
            pending_headers = {}
            pending_group = pending_attrs.get("group-title") or None
            pending_line = idx
            continue

        if line.upper().startswith("#EXTVLCOPT:"):
            opt = line[len("#EXTVLCOPT:") :].strip()
            if "=" in opt:
                k, v = opt.split("=", 1)
                low = k.strip().lower()
                if low == "http-user-agent":
                    pending_headers["User-Agent"] = v.strip()
                elif low == "http-referrer":
                    pending_headers["Referer"] = v.strip()
                elif low == "http-cookie":
                    pending_headers["Cookie"] = v.strip()
            continue

        if line.upper().startswith("#EXTGRP:"):
            grp = line[len("#EXTGRP:") :].strip()
            if grp:
                pending_group = grp
            continue

        if line.startswith("#"):
            continue

        # Stream URL line
        if pending_attrs is None:
            total_entries += 1
            pending_attrs = {}
            pending_name = f"Channel {total_entries}"
            pending_line = idx

        try:
            url_no_pipe, inline_headers = _extract_inline_headers(line)
            clean_url = normalize_stream_url(url_no_pipe)
        except ValueError as exc:
            skipped += 1
            issues.append(ImportIssue(line_number=pending_line or idx, reason=str(exc), raw_snippet=line[:120]))
            pending_attrs = None
            pending_headers = {}
            pending_group = None
            continue

        merged_headers = dict(pending_headers)
        merged_headers.update(inline_headers)
        for attr_key, header_name in (("http-user-agent", "User-Agent"), ("http-referrer", "Referer")):
            if attr_key in pending_attrs and header_name not in merged_headers:
                merged_headers[header_name] = pending_attrs[attr_key]

        name = pending_name or pending_attrs.get("tvg-name") or f"Channel {total_entries}"
        tvg_id = pending_attrs.get("tvg-id") or None
        tvg_name = pending_attrs.get("tvg-name") or None
        logo_url = pending_attrs.get("tvg-logo") or None
        category = classify_channel(name=name, raw_group=pending_group)
        ch_key = _make_channel_key(name=name, tvg_id=tvg_id, stream_url=clean_url)

        if ch_key in seen_keys:
            duplicates += 1
        seen_keys.add(ch_key)

        ch_id = hashlib.sha1(f"{subscription_id}:{idx}:{clean_url}".encode("utf-8")).hexdigest()[:16]
        channel = Channel(
            id=ch_id,
            channel_key=ch_key,
            subscription_id=subscription_id,
            name=name,
            stream_url=clean_url,
            tvg_id=tvg_id,
            tvg_name=tvg_name,
            logo_url=logo_url,
            raw_group=pending_group,
            category=category,
            status=ChannelStatus.UNCHECKED,
            http_headers=merged_headers,
            detected_format=_detect_stream_format(clean_url),
        )
        channels.append(channel)
        category_counter[category.value] += 1

        pending_attrs = None
        pending_headers = {}
        pending_group = None

    report = ImportReport(
        subscription_id=subscription_id,
        detected_format=detected.value,
        total_entries=total_entries,
        parsed_channels=len(channels),
        skipped_invalid=skipped,
        duplicate_count=duplicates,
        epg_url=epg_url,
        category_counts=dict(category_counter),
        issues=issues,
    )
    return channels, report


def parse_xtream_streams(
    streams: List[Dict[str, Any]],
    subscription_id: str,
    server_url: str,
    username: str,
    password: str,
    categories: Optional[List[Dict[str, Any]]] = None,
    output_ext: str = "m3u8",
) -> Tuple[List[Channel], ImportReport]:
    """Normalize Xtream Codes API live stream JSON records into unified Channel objects."""
    base = server_url.rstrip("/")
    cat_map: Dict[str, str] = {}
    if categories:
        for cat in categories:
            cid = str(cat.get("category_id", ""))
            if cid:
                cat_map[cid] = str(cat.get("category_name", "")).strip()

    channels: List[Channel] = []
    issues: List[ImportIssue] = []
    category_counter: Counter[str] = Counter()
    seen_keys: set[str] = set()
    skipped = 0
    duplicates = 0

    for idx, item in enumerate(streams, start=1):
        stream_id = item.get("stream_id")
        name = str(item.get("name", "")).strip()
        if not stream_id or not name:
            skipped += 1
            issues.append(ImportIssue(line_number=idx, reason="Missing stream_id or name in Xtream entry."))
            continue

        raw_url = item.get("direct_source") or f"{base}/live/{quote(username)}/{quote(password)}/{stream_id}.{output_ext}"
        try:
            clean_url = normalize_stream_url(raw_url)
        except ValueError as exc:
            skipped += 1
            issues.append(ImportIssue(line_number=idx, reason=str(exc)))
            continue

        raw_group = cat_map.get(str(item.get("category_id", ""))) or item.get("category_name") or None
        tvg_id = item.get("epg_channel_id") or None
        logo_url = item.get("stream_icon") or None
        category = classify_channel(name=name, raw_group=raw_group)
        ch_key = _make_channel_key(name=name, tvg_id=tvg_id, stream_url=clean_url)
        if ch_key in seen_keys:
            duplicates += 1
        seen_keys.add(ch_key)

        ch_id = hashlib.sha1(f"{subscription_id}:xtream:{stream_id}".encode("utf-8")).hexdigest()[:16]
        channels.append(
            Channel(
                id=ch_id,
                channel_key=ch_key,
                subscription_id=subscription_id,
                name=name,
                stream_url=clean_url,
                tvg_id=tvg_id,
                tvg_name=name,
                logo_url=logo_url,
                raw_group=raw_group,
                category=category,
                status=ChannelStatus.UNCHECKED,
                detected_format=_detect_stream_format(clean_url),
            )
        )
        category_counter[category.value] += 1

    report = ImportReport(
        subscription_id=subscription_id,
        detected_format=DetectedFormat.XTREAM_JSON.value,
        total_entries=len(streams),
        parsed_channels=len(channels),
        skipped_invalid=skipped,
        duplicate_count=duplicates,
        category_counts=dict(category_counter),
        issues=issues,
    )
    return channels, report
