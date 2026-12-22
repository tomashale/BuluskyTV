from __future__ import annotations
from dataclasses import dataclass
from typing import List, Tuple
from urllib.parse import urlparse, unquote
import xml.etree.ElementTree as ET

VIDEO_EXTS = (".mp4", ".mkv", ".ts", ".m3u8", ".mov", ".avi", ".flv", ".wmv", ".webm")

@dataclass
class WebDavConfig:
    name: str = "我的 WebDAV"
    scheme: str = "http"
    host: str = ""
    port: int = 50005
    username: str = ""
    password: str = ""
    path: str = "/dav"

    def base_url(self) -> str:
        clean_path = "/" + self.path.strip("/") if self.path.strip("/") else ""
        port_part = f":{self.port}" if self.port else ""
        return f"{self.scheme.lower()}://{self.host.strip()}{port_part}{clean_path}"

@dataclass
class WebDavEntry:
    name: str
    url: str
    is_directory: bool
    is_video: bool
    size_bytes: int = 0

def parse_smart_paste(raw: str) -> WebDavConfig:
    text = raw.strip()
    if "://" not in text:
        text = "http://" + text
    u = urlparse(text)
    scheme = (u.scheme or "http").lower()
    default_port = 443 if scheme == "https" else 80
    return WebDavConfig(
        name="我的 WebDAV",
        scheme=scheme,
        host=u.hostname or "",
        port=u.port or default_port,
        username=unquote(u.username or ""),
        password=unquote(u.password or ""),
        path=u.path or "/dav",
    )

def parse_propfind_xml(xml_text: str, origin_url: str) -> List[WebDavEntry]:
    root = ET.fromstring(xml_text)
    origin = urlparse(origin_url)
    prefix = f"{origin.scheme}://{origin.netloc}"
    entries: List[WebDavEntry] = []
    for resp in root.iter():
        if not resp.tag.lower().endswith("response"):
            continue
        href = ""
        is_dir = False
        size_bytes = 0
        for el in resp.iter():
            tag = el.tag.lower().split("}")[-1]
            if tag == "href" and el.text:
                href = el.text.strip()
            elif tag == "collection":
                is_dir = True
            elif tag == "getcontentlength" and el.text and el.text.strip().isdigit():
                size_bytes = int(el.text.strip())
        if not href:
            continue
        full_url = href if href.startswith("http") else prefix + href
        decoded = unquote(href.rstrip("/"))
        name = decoded.split("/")[-1] or "/"
        is_video = (not is_dir) and name.lower().endswith(VIDEO_EXTS)
        entries.append(WebDavEntry(name=name, url=full_url, is_directory=is_dir, is_video=is_video, size_bytes=size_bytes))
    return entries
