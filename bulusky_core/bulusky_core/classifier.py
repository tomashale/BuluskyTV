from __future__ import annotations

import re
from typing import Optional

from .models import ChannelCategory

_CATEGORY_RULES: list[tuple[ChannelCategory, re.Pattern[str]]] = [
    (
        ChannelCategory.ADULT,
        re.compile(r"(adult|xxx|18\+|nsfw|porn|成人|情色|午夜|福利|av频道|成人台)", re.IGNORECASE),
    ),
    (
        ChannelCategory.HK_MO_TW,
        re.compile(
            r"(港澳台|香港|澳门|台湾|tvb|viu\s?tv|hoy\s?tv|rthk|now\s?tv|phoenix|凤凰|翡翠|明珠|本港|台视|中视|华视|民视|公视|三立|东森|中天|年代|八大|纬来|momo|hk\b|tw\b|mo\b)",
            re.IGNORECASE,
        ),
    ),
    (
        ChannelCategory.SPORTS,
        re.compile(r"(sport|espn|fox\s?sports|sky\s?sports|bein|nba|nfl|ufc|f1|体育|足球|篮球|英超|西甲|欧冠|五星体育|cctv-?5)", re.IGNORECASE),
    ),
    (
        ChannelCategory.NEWS,
        re.compile(r"(news|cnn|bbc\s?news|cnbc|bloomberg|nhk\s?world|al\s?jazeera|fox\s?news|新闻|资讯|财经|cctv-?13|cctv-?2\b)", re.IGNORECASE),
    ),
    (
        ChannelCategory.KIDS,
        re.compile(r"(kids|cartoon|disney|nick|boomerang|baby|少儿|儿童|动画|卡通|金鹰卡通|卡酷|cctv-?14)", re.IGNORECASE),
    ),
    (
        ChannelCategory.MUSIC,
        re.compile(r"(music|mtv|vh1|concert|音乐|歌曲|mv\b|cctv-?15)", re.IGNORECASE),
    ),
    (
        ChannelCategory.MOVIES,
        re.compile(r"(movie|cinema|hbo|cinemax|showtime|starz|amc|film|电影|影院|大片|cctv-?6)", re.IGNORECASE),
    ),
    (
        ChannelCategory.TV_SERIES,
        re.compile(r"(drama|series|电视剧|剧场|剧集|连续剧|cctv-?8)", re.IGNORECASE),
    ),
    (
        ChannelCategory.DOMESTIC,
        re.compile(r"(cctv|cgtn|卫视|央视|北京台|上海台|广东|湖南|浙江|江苏|东方|深圳|山东|安徽|河南|湖北|四川|天津|重庆|国内|内地|中国)", re.IGNORECASE),
    ),
    (
        ChannelCategory.OVERSEAS,
        re.compile(r"(usa|uk\b|japan|korea|france|germany|canada|australia|international|world|海外|国际|美国|英国|日本|韩国|法国|德国|澳洲|东南亚|kbs|sbs|mbc|nhk|ntv|tbs)", re.IGNORECASE),
    ),
]


def classify_channel(
    name: str,
    raw_group: Optional[str] = None,
    manual_category: Optional[ChannelCategory] = None,
) -> ChannelCategory:
    """Classify a channel into bulusky TV standard categories.

    Adult protection takes highest priority to prevent accidental exposure.
    A manual override always wins when explicitly provided.
    """
    if manual_category is not None:
        return manual_category

    combined = f"{raw_group or ''} {name or ''}".strip()
    if not combined:
        return ChannelCategory.OTHER

    for category, pattern in _CATEGORY_RULES:
        if pattern.search(combined):
            return category
    return ChannelCategory.OTHER


def is_category_protected(
    category: ChannelCategory,
    overseas_protection_enabled: bool = False,
    adult_protection_enabled: bool = True,
) -> bool:
    if category == ChannelCategory.ADULT:
        return adult_protection_enabled
    if category == ChannelCategory.OVERSEAS:
        return overseas_protection_enabled
    return False
