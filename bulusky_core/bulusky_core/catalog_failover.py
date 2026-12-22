#!/usr/bin/env python3
"""Item 1: Configurable GitHub mirror fallback fetcher & tvgId multi-source failover."""
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Tuple
import urllib.request

GITHUB_HOSTS = ("https://raw.githubusercontent.com/", "https://github.com/")


def build_candidate_urls(url: str, mirror_prefixes: List[str]) -> List[str]:
    """Always tries the direct URL first, then any user-configured mirror prefixes."""
    candidates = [url]
    if url.startswith(GITHUB_HOSTS):
        for prefix in mirror_prefixes:
            p = prefix.strip()
            if not p:
                continue
            if not p.endswith("/"):
                p += "/"
            candidate = p + url
            if candidate not in candidates:
                candidates.append(candidate)
    return candidates


def fetch_with_mirrors(
    url: str,
    mirror_prefixes: Optional[List[str]] = None,
    timeout: int = 15,
    fetcher: Optional[Callable[[str, int], str]] = None,
) -> Tuple[str, str]:
    """Returns (content, used_url). Raises RuntimeError if all candidates fail."""
    def _default_fetch(target: str, t: int) -> str:
        req = urllib.request.Request(target, headers={"User-Agent": "bulusky-tv/1.0"})
        with urllib.request.urlopen(req, timeout=t) as resp:
            return resp.read().decode("utf-8", errors="ignore")

    fn = fetcher or _default_fetch
    errors: List[str] = []
    for candidate in build_candidate_urls(url, mirror_prefixes or []):
        try:
            return fn(candidate, timeout), candidate
        except Exception as exc:
            errors.append(f"{candidate}: {exc}")
    raise RuntimeError("All subscription URLs failed: " + "; ".join(errors))


@dataclass
class ChannelSource:
    url: str
    headers: Dict[str, str] = field(default_factory=dict)
    priority: int = 100
    latency_ms: Optional[int] = None
    failed_recently: bool = False


@dataclass
class AggregatedChannel:
    key: str
    name: str
    group: str
    tvg_id: str
    sources: List[ChannelSource] = field(default_factory=list)

    def ordered_sources(self) -> List[ChannelSource]:
        return sorted(
            self.sources,
            key=lambda s: (
                1 if s.failed_recently else 0,
                s.priority,
                s.latency_ms if s.latency_ms is not None else 999999,
            ),
        )

    def next_backup(self, current_url: str) -> Optional[ChannelSource]:
        for src in self.ordered_sources():
            if src.url != current_url and not src.failed_recently:
                return src
        return None


def aggregate_channels(items: List[dict]) -> List[AggregatedChannel]:
    """Groups raw channel dicts by tvg_id (or normalized name fallback)."""
    grouped: Dict[str, AggregatedChannel] = {}
    for idx, item in enumerate(items):
        tvg_id = (item.get("tvg_id") or item.get("tvgId") or "").strip()
        name = (item.get("name") or "Unknown").strip()
        group = (item.get("group") or item.get("groupTitle") or "").strip()
        url = (item.get("url") or "").strip()
        if not url:
            continue
        key = tvg_id.lower() if tvg_id else re_key(name)
        if key not in grouped:
            grouped[key] = AggregatedChannel(key=key, name=name, group=group, tvg_id=tvg_id)
        existing_urls = {s.url for s in grouped[key].sources}
        if url not in existing_urls:
            grouped[key].sources.append(
                ChannelSource(
                    url=url,
                    headers=dict(item.get("headers") or {}),
                    priority=int(item.get("priority", 100 + idx)),
                    latency_ms=item.get("latency_ms"),
                )
            )
    return list(grouped.values())


def re_key(name: str) -> str:
    import re
    return re.sub(r"[^a-z0-9\u4e00-\u9fff]+", "", name.lower())
