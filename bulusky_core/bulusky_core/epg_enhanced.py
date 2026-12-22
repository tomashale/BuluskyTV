#!/usr/bin/env python3
"""Item 3: Enhanced XMLTV EPG engine with gzip support, TTL disk cache, and fuzzy matching."""
import gzip
import hashlib
import os
import re
import time
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from typing import Dict, List, Optional

SUFFIX_RE = re.compile(
    r"(超高清|高清|标清|综合|频道|台|\buhd\b|\bfhd\b|\bhd\b|\bsd\b|\b4k\b|\b1080p\b|\b720p\b|\+)",
    re.IGNORECASE,
)
STRIP_RE = re.compile(r"[\s\-_.·()（）\[\]【】]+")


def normalize_channel_key(value: str) -> str:
    """Normalizes channel identifiers/names: 'CCTV-1 综合' -> 'cctv1'."""
    if not value:
        return ""
    s = value.strip().lower()
    s = SUFFIX_RE.sub("", s)
    s = STRIP_RE.sub("", s)
    return s


@dataclass
class EpgProgram:
    channel_id: str
    title: str
    start: str
    stop: str
    description: str = ""


def decompress_if_gzip(raw: bytes) -> bytes:
    """Detects gzip magic bytes (0x1F 0x8B) and transparently decompresses."""
    if len(raw) >= 2 and raw[0] == 0x1F and raw[1] == 0x8B:
        return gzip.decompress(raw)
    return raw


class EnhancedEpgEngine:
    def __init__(self, cache_dir: str = ".bulusky_epg_cache", ttl_seconds: int = 21600):
        self.cache_dir = cache_dir
        self.ttl_seconds = ttl_seconds
        self._exact_map: Dict[str, List[EpgProgram]] = {}
        self._fuzzy_map: Dict[str, List[EpgProgram]] = {}

    def _cache_path(self, url: str) -> str:
        digest = hashlib.sha256(url.encode("utf-8")).hexdigest()[:16]
        return os.path.join(self.cache_dir, f"epg_{digest}.xml")

    def load_url(self, url: str, timeout: int = 20, force_refresh: bool = False) -> int:
        os.makedirs(self.cache_dir, exist_ok=True)
        path = self._cache_path(url)
        xml_bytes: Optional[bytes] = None
        if not force_refresh and os.path.exists(path):
            age = time.time() - os.path.getmtime(path)
            if age < self.ttl_seconds:
                with open(path, "rb") as f:
                    xml_bytes = f.read()
        if xml_bytes is None:
            req = urllib.request.Request(url, headers={"User-Agent": "bulusky-tv-epg/1.0"})
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                xml_bytes = decompress_if_gzip(resp.read())
            with open(path, "wb") as f:
                f.write(xml_bytes)
        return self.parse_bytes(xml_bytes)

    def parse_bytes(self, raw: bytes) -> int:
        xml_bytes = decompress_if_gzip(raw)
        root = ET.fromstring(xml_bytes)

        self._exact_map.clear()
        self._fuzzy_map.clear()
        id_to_display_names: Dict[str, List[str]] = {}

        for ch in root.findall("channel"):
            cid = (ch.attrib.get("id") or "").strip()
            if not cid:
                continue
            names = [(el.text or "").strip() for el in ch.findall("display-name") if (el.text or "").strip()]
            id_to_display_names[cid] = names

        count = 0
        for prog in root.findall("programme"):
            cid = (prog.attrib.get("channel") or "").strip()
            title = (prog.findtext("title") or "").strip()
            start = (prog.attrib.get("start") or "").strip()
            stop = (prog.attrib.get("stop") or "").strip()
            desc = (prog.findtext("desc") or "").strip()
            if not cid or not title:
                continue
            item = EpgProgram(channel_id=cid, title=title, start=start, stop=stop, description=desc)
            self._exact_map.setdefault(cid.lower(), []).append(item)
            n_cid = normalize_channel_key(cid)
            if n_cid:
                self._fuzzy_map.setdefault(n_cid, []).append(item)
            for dname in id_to_display_names.get(cid, []):
                n_name = normalize_channel_key(dname)
                if n_name:
                    self._fuzzy_map.setdefault(n_name, []).append(item)
            count += 1
        return count

    def lookup(self, tvg_id: Optional[str] = None, channel_name: Optional[str] = None) -> List[EpgProgram]:
        if tvg_id:
            exact = self._exact_map.get(tvg_id.strip().lower())
            if exact:
                return exact
            fuzzy = self._fuzzy_map.get(normalize_channel_key(tvg_id))
            if fuzzy:
                return fuzzy
        if channel_name:
            fuzzy = self._fuzzy_map.get(normalize_channel_key(channel_name))
            if fuzzy:
                return fuzzy
        return []
