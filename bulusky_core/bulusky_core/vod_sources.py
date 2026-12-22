from __future__ import annotations
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple
from urllib.parse import quote
import re

EPISODE_RE = re.compile(
    r"^(.*?)[ ._\-\[\(]*(?:S(\d{1,2})\s*E(\d{1,4})|EP?\s*(\d{1,4})|第\s*(\d{1,4})\s*[集话期])",
    re.IGNORECASE,
)

@dataclass
class VodItem:
    item_id: str
    title: str
    stream_url: str
    kind: str  # "movie" | "episode"
    series_title: Optional[str] = None
    season: int = 1
    episode: int = 1
    poster_url: Optional[str] = None

@dataclass
class SeriesGroup:
    title: str
    episodes: List[VodItem] = field(default_factory=list)

def xtream_vod_url(server: str, username: str, password: str, action: str, extra: str = "") -> str:
    base = server.rstrip("/")
    suffix = f"&{extra}" if extra else ""
    return f"{base}/player_api.php?username={quote(username)}&password={quote(password)}&action={action}{suffix}"

def xtream_movie_stream(server: str, username: str, password: str, stream_id: str, ext: str = "mp4") -> str:
    return f"{server.rstrip('/')}/movie/{quote(username)}/{quote(password)}/{stream_id}.{ext}"

def xtream_series_stream(server: str, username: str, password: str, episode_id: str, ext: str = "mp4") -> str:
    return f"{server.rstrip('/')}/series/{quote(username)}/{quote(password)}/{episode_id}.{ext}"

def jellyfin_stream_url(server: str, item_id: str, api_key: str) -> str:
    return f"{server.rstrip('/')}/Videos/{item_id}/stream?static=true&api_key={quote(api_key)}"

def aggregate_m3u_episodes(items: List[Tuple[str, str]]) -> Tuple[List[SeriesGroup], List[VodItem]]:
    series_map: Dict[str, SeriesGroup] = {}
    movies: List[VodItem] = []
    for idx, (title, url) in enumerate(items):
        m = EPISODE_RE.match(title.strip())
        if m:
            s_title = (m.group(1) or title).strip(" -_.[]()")
            season = int(m.group(2)) if m.group(2) else 1
            ep = int(m.group(3) or m.group(4) or m.group(5) or 1)
            item = VodItem(str(idx), title, url, "episode", s_title, season, ep)
            series_map.setdefault(s_title, SeriesGroup(s_title)).episodes.append(item)
        else:
            movies.append(VodItem(str(idx), title, url, "movie"))
    for grp in series_map.values():
        grp.episodes.sort(key=lambda e: (e.season, e.episode))
    return list(series_map.values()), movies

@dataclass
class SmbConfig:
    name: str = "我的 SMB"
    host: str = ""
    share: str = ""
    path: str = ""
    username: str = ""
    password: str = ""

    def build_smb_url(self) -> str:
        auth = f"{quote(self.username)}:{quote(self.password)}@" if self.username else ""
        clean_share = self.share.strip("/")
        clean_path = "/" + self.path.strip("/") if self.path.strip("/") else ""
        return f"smb://{auth}{self.host.strip()}/{clean_share}{clean_path}"
