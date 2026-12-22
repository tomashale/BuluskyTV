"""Generic JSON & TVBox 'lives' live-source parser (safe: never executes spider JS/JAR)."""
from dataclasses import dataclass, field
import json
from typing import Any, List


@dataclass(frozen=True)
class JsonLiveChannel:
    name: str
    url: str
    group: str = "默认分组"
    logo: str = ""
    epg_url: str = ""
    user_agent: str = ""


@dataclass(frozen=True)
class JsonLivePlaylistRef:
    name: str
    url: str
    epg_url: str = ""
    user_agent: str = ""


@dataclass
class JsonLiveParseResult:
    channels: List[JsonLiveChannel] = field(default_factory=list)
    playlists: List[JsonLivePlaylistRef] = field(default_factory=list)
    ignored_spider: bool = False


def _is_playable_url(value: Any) -> bool:
    if not isinstance(value, str):
        return False
    s = value.strip().lower()
    return s.startswith(("http://", "https://", "rtsp://", "rtmp://", "udp://", "rtp://"))


def _pick_str(obj: dict, keys: tuple) -> str:
    for k in keys:
        v = obj.get(k)
        if isinstance(v, str) and v.strip():
            return v.strip()
    return ""


def parse_json_live_source(raw_text: str) -> JsonLiveParseResult:
    result = JsonLiveParseResult()
    data = json.loads(raw_text)

    if isinstance(data, dict) and data.get("spider"):
        result.ignored_spider = True

    seen_channels = set()
    seen_playlists = set()

    def add_channel(name: str, url: str, group: str = "默认分组", logo: str = "", epg_url: str = "", user_agent: str = ""):
        if not _is_playable_url(url):
            return
        u = url.strip()
        key = (name.strip(), u)
        if key in seen_channels:
            return
        seen_channels.add(key)
        result.channels.append(JsonLiveChannel(
            name=name.strip() or u,
            url=u,
            group=group.strip() or "默认分组",
            logo=logo.strip(),
            epg_url=epg_url.strip(),
            user_agent=user_agent.strip(),
        ))

    def add_playlist(name: str, url: str, epg_url: str = "", user_agent: str = ""):
        if not _is_playable_url(url):
            return
        u = url.strip()
        if u in seen_playlists:
            return
        seen_playlists.add(u)
        result.playlists.append(JsonLivePlaylistRef(
            name=name.strip() or "JSON 直播列表",
            url=u,
            epg_url=epg_url.strip(),
            user_agent=user_agent.strip(),
        ))

    def handle_channel_list(items: list, default_group: str = "默认分组"):
        for entry in items:
            if not isinstance(entry, dict):
                continue
            name = _pick_str(entry, ("name", "title", "channel_name"))
            group = _pick_str(entry, ("group", "category", "group_title", "group-title")) or default_group
            logo = _pick_str(entry, ("logo", "icon", "tvg_logo", "tvg-logo"))
            epg = _pick_str(entry, ("epg", "epg_url"))
            ua = _pick_str(entry, ("ua", "user_agent", "userAgent"))

            url = _pick_str(entry, ("url", "stream_url", "streamUrl", "link"))
            if url:
                add_channel(name, url, group, logo, epg, ua)

            # TVBox inline group format: { "name": "CCTV", "channels": [{ "name": "CCTV-1", "urls": ["http://..."] }] }
            urls = entry.get("urls")
            if isinstance(urls, list):
                for u in urls:
                    if isinstance(u, str):
                        add_channel(name, u, group, logo, epg, ua)

    if isinstance(data, list):
        handle_channel_list(data)
        return result

    if isinstance(data, dict):
        # TVBox "lives" array
        lives = data.get("lives")
        if isinstance(lives, list):
            for live in lives:
                if not isinstance(live, dict):
                    continue
                lname = _pick_str(live, ("name", "title"))
                lepg = _pick_str(live, ("epg", "epg_url"))
                lua = _pick_str(live, ("ua", "user_agent", "userAgent"))
                lurl = _pick_str(live, ("url",))
                if lurl:
                    add_playlist(lname, lurl, lepg, lua)
                inner_channels = live.get("channels")
                if isinstance(inner_channels, list):
                    for grp in inner_channels:
                        if isinstance(grp, dict) and isinstance(grp.get("channels"), list):
                            gname = _pick_str(grp, ("group", "name")) or lname or "默认分组"
                            handle_channel_list(grp["channels"], gname)
                        elif isinstance(grp, dict):
                            handle_channel_list([grp], lname or "默认分组")

        # Generic container keys
        for key in ("channels", "streams", "data"):
            val = data.get(key)
            if isinstance(val, list):
                handle_channel_list(val)

    return result
