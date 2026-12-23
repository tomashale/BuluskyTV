"""多源聚合模块：同一频道多源合并、线路去重、分组筛选与搜索（零依赖）"""
from typing import Dict, List, Optional, Tuple


def _norm_key(name: str, tvg_id: Optional[str] = None) -> str:
    base = (tvg_id or name or "").strip().lower()
    return "".join(ch for ch in base if ch.isalnum())


def aggregate_channels(channels: List[object]) -> List[Dict[str, object]]:
    """
    将来自多个订阅源的 Channel 列表按 tvg_id/频道名聚合，
    自动合并同名频道的播放线路并按 URL 去重。
    """
    merged: Dict[str, Dict[str, object]] = {}
    seen_urls: Dict[str, set] = {}

    for ch in channels:
        name = getattr(ch, "name", "") or ""
        tvg_id = getattr(ch, "tvg_id", None)
        group = getattr(ch, "group", "") or getattr(ch, "group_title", "") or "默认分组"
        logo = getattr(ch, "logo", "") or getattr(ch, "tvg_logo", "") or ""
        url = (
            getattr(ch, "stream_url", None)
            or getattr(ch, "url", None)
            or ""
        ).strip()

        key = _norm_key(name, tvg_id) or url
        if not key:
            continue

        if key not in merged:
            merged[key] = {
                "key": key,
                "name": name,
                "tvg_id": tvg_id or "",
                "group": group,
                "logo": logo,
                "urls": [],
            }
            seen_urls[key] = set()

        if url and url not in seen_urls[key]:
            seen_urls[key].add(url)
            merged[key]["urls"].append(url)

    return list(merged.values())


def filter_and_search(
    aggregated: List[Dict[str, object]],
    group: Optional[str] = None,
    keyword: Optional[str] = None,
) -> List[Dict[str, object]]:
    """按分组筛选并按关键词搜索聚合后的频道列表"""
    kw = (keyword or "").strip().lower()
    grp = (group or "").strip().lower()

    results = []
    for item in aggregated:
        item_group = str(item.get("group", "")).lower()
        item_name = str(item.get("name", "")).lower()
        if grp and item_group != grp:
            continue
        if kw and kw not in item_name and kw not in item_group:
            continue
        results.append(item)
    return results
