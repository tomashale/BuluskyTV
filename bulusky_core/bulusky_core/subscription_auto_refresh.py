from __future__ import annotations
from dataclasses import dataclass
from typing import Optional, Tuple
import re
import time

GITHUB_BLOB_RE = re.compile(r"^https?://github\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.*)$")

def normalize_github_raw_url(url: str, mirror_prefix: str = "") -> str:
    clean = url.strip()
    m = GITHUB_BLOB_RE.match(clean)
    if m:
        owner, repo, branch, path = m.groups()
        clean = f"https://raw.githubusercontent.com/{owner}/{repo}/{branch}/{path}"
    if mirror_prefix.strip():
        mp = mirror_prefix.strip().rstrip("/")
        return f"{mp}/{clean}"
    return clean

@dataclass
class SubscriptionRefreshState:
    source_id: str
    name: str
    url: str
    refresh_interval_hours: int = 12  # 0 = manual only
    last_updated_ts: int = 0
    etag: Optional[str] = None
    last_modified: Optional[str] = None
    mirror_prefix: str = ""

    def effective_url(self) -> str:
        return normalize_github_raw_url(self.url, self.mirror_prefix)

    def needs_refresh(self, now_ts: Optional[int] = None) -> bool:
        if self.refresh_interval_hours <= 0:
            return False
        now = int(time.time()) if now_ts is None else now_ts
        return (now - self.last_updated_ts) >= self.refresh_interval_hours * 3600

def apply_refresh_result(
    state: SubscriptionRefreshState,
    http_status: int,
    new_etag: Optional[str] = None,
    new_last_modified: Optional[str] = None,
    now_ts: Optional[int] = None,
) -> Tuple[str, SubscriptionRefreshState]:
    now = int(time.time()) if now_ts is None else now_ts
    if http_status == 304:
        state.last_updated_ts = now
        return ("unchanged_keep_existing", state)
    if 200 <= http_status < 300:
        state.last_updated_ts = now
        if new_etag:
            state.etag = new_etag
        if new_last_modified:
            state.last_modified = new_last_modified
        return ("updated_replace_safely", state)
    return ("failed_keep_existing", state)
