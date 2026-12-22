"""DIYP / TVBox / standard TXT live playlist parser ('分组,#genre#' & '频道名,地址1#地址2')."""
from dataclasses import dataclass
from typing import List


@dataclass(frozen=True)
class TxtLiveChannel:
    name: str
    url: str
    group: str = "默认分组"


def _is_playable_url(value: str) -> bool:
    s = value.strip().lower()
    return s.startswith(("http://", "https://", "rtsp://", "rtmp://", "udp://", "rtp://"))


def parse_txt_live_playlist(raw_text: str) -> List[TxtLiveChannel]:
    text = (raw_text or "").lstrip("\ufeff")
    current_group = "默认分组"
    channels: List[TxtLiveChannel] = []
    seen = set()

    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("//") or (line.startswith("#") and "#genre#" not in line.lower()):
            continue

        # Normalize fullwidth comma to ASCII comma for splitting
        norm = line.replace("，", ",")
        if "," not in norm:
            continue

        left, right = norm.split(",", 1)
        name = left.strip()
        value = right.strip()

        if value.lower() == "#genre#":
            current_group = name or "默认分组"
            continue

        # Support multiple backup URLs separated by '#'
        for candidate in value.split("#"):
            url = candidate.strip()
            if not _is_playable_url(url):
                continue
            key = (name, url)
            if key in seen:
                continue
            seen.add(key)
            channels.append(TxtLiveChannel(name=name or url, url=url, group=current_group))

    return channels
