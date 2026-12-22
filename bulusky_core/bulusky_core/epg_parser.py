from __future__ import annotations

import hashlib
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Dict, List, Optional, Tuple

from .models import EpgProgram


@dataclass
class EpgLookupResult:
    current: Optional[EpgProgram]
    next_program: Optional[EpgProgram]


def _parse_xmltv_time(raw: str) -> Optional[datetime]:
    """Parse XMLTV timestamp like '20261222180000 +0800' into UTC datetime."""
    if not raw:
        return None
    text = raw.strip()
    for fmt in ("%Y%m%d%H%M%S %z", "%Y%m%d%H%M%S%z", "%Y%m%d%H%M %z"):
        try:
            return datetime.strptime(text, fmt).astimezone(timezone.utc)
        except ValueError:
            continue
    for fmt in ("%Y%m%d%H%M%S", "%Y%m%d%H%M"):
        try:
            return datetime.strptime(text, fmt).replace(tzinfo=timezone.utc)
        except ValueError:
            continue
    return None


def parse_xmltv_safe(xml_content: str) -> Tuple[List[EpgProgram], List[str]]:
    """Parse XMLTV content safely so EPG failures never crash or block video playback."""
    programs: List[EpgProgram] = []
    warnings: List[str] = []
    if not xml_content or not xml_content.strip():
        return programs, ["Empty XMLTV payload."]

    try:
        root = ET.fromstring(xml_content.lstrip("\ufeff"))
    except ET.ParseError as exc:
        return [], [f"Malformed XMLTV ignored safely: {exc}"]

    for node in root.findall("programme"):
        channel_id = (node.attrib.get("channel") or "").strip()
        start_dt = _parse_xmltv_time(node.attrib.get("start", ""))
        end_dt = _parse_xmltv_time(node.attrib.get("stop", ""))
        title_el = node.find("title")
        title = (title_el.text or "").strip() if title_el is not None else ""
        if not channel_id or not start_dt or not end_dt or not title:
            warnings.append(f"Skipped incomplete programme for channel={channel_id or 'unknown'}")
            continue
        desc_el = node.find("desc")
        cat_el = node.find("category")
        pid = hashlib.sha1(f"{channel_id}:{start_dt.isoformat()}:{title}".encode("utf-8")).hexdigest()[:16]
        programs.append(
            EpgProgram(
                id=pid,
                channel_tvg_id=channel_id,
                title=title,
                start_utc=start_dt,
                end_utc=end_dt,
                description=(desc_el.text or "").strip() if desc_el is not None else None,
                category=(cat_el.text or "").strip() if cat_el is not None else None,
            )
        )

    programs.sort(key=lambda p: (p.channel_tvg_id, p.start_utc))
    return programs, warnings


def get_now_and_next(
    programs: List[EpgProgram],
    channel_tvg_id: str,
    now_utc: Optional[datetime] = None,
) -> EpgLookupResult:
    now = (now_utc or datetime.now(timezone.utc)).astimezone(timezone.utc)
    matching = [p for p in programs if p.channel_tvg_id == channel_tvg_id]
    matching.sort(key=lambda p: p.start_utc)

    current: Optional[EpgProgram] = None
    next_prog: Optional[EpgProgram] = None
    for p in matching:
        if p.start_utc <= now < p.end_utc:
            current = p
        elif p.start_utc >= now and next_prog is None:
            next_prog = p
    return EpgLookupResult(current=current, next_program=next_prog)


def build_epg_index(programs: List[EpgProgram]) -> Dict[str, List[EpgProgram]]:
    index: Dict[str, List[EpgProgram]] = {}
    for p in programs:
        index.setdefault(p.channel_tvg_id, []).append(p)
    return index
