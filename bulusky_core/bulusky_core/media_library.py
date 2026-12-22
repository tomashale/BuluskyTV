from __future__ import annotations
from dataclasses import dataclass
from typing import List, Optional
from urllib.parse import quote

TMDB_IMAGE_BASE = "https://image.tmdb.org/t/p/w500"

@dataclass
class LibraryItem:
    item_id: str
    title: str
    stream_url: str
    poster_url: Optional[str] = None
    year: Optional[int] = None
    rating: float = 0.0
    season: int = 1
    episode: int = 1
    last_watched_ts: int = 0
    category: str = "movie"

def build_tmdb_search_url(query: str, api_key: str, language: str = "zh-CN") -> str:
    return f"https://api.themoviedb.org/3/search/multi?api_key={quote(api_key)}&language={quote(language)}&query={quote(query)}"

def filter_and_sort_library(
    items: List[LibraryItem],
    query: str = "",
    sort_by: str = "name_asc",
) -> List[LibraryItem]:
    q = query.strip().lower()
    result = [i for i in items if not q or q in i.title.lower() or q in i.category.lower()]
    if sort_by == "name_desc":
        result.sort(key=lambda x: x.title.lower(), reverse=True)
    elif sort_by == "year_desc":
        result.sort(key=lambda x: (x.year or 0, x.title.lower()), reverse=True)
    elif sort_by == "rating_desc":
        result.sort(key=lambda x: (x.rating, x.title.lower()), reverse=True)
    elif sort_by == "recent_desc":
        result.sort(key=lambda x: (x.last_watched_ts, x.title.lower()), reverse=True)
    elif sort_by == "episode_asc":
        result.sort(key=lambda x: (x.season, x.episode, x.title.lower()))
    else:
        result.sort(key=lambda x: x.title.lower())
    return result
