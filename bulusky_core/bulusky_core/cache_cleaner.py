"""跨平台统一自动清理缓存策略与核心清理器（零依赖）"""
import os
import time
from pathlib import Path
from typing import Dict, List, Tuple

DEFAULT_MAX_BYTES_MOBILE = 150 * 1024 * 1024   # 150 MB
DEFAULT_MAX_BYTES_TV = 100 * 1024 * 1024       # 100 MB
DEFAULT_MAX_BYTES_DESKTOP = 300 * 1024 * 1024  # 300 MB
DEFAULT_TTL_SECONDS = 48 * 3600                # 48 小时


def _collect_files(cache_dir: Path) -> List[Tuple[Path, int, float]]:
    items: List[Tuple[Path, int, float]] = []
    if not cache_dir.exists():
        return items
    for root, _, files in os.walk(cache_dir):
        for name in files:
            fp = Path(root) / name
            try:
                st = fp.stat()
                items.append((fp, st.st_size, st.st_mtime))
            except OSError:
                continue
    return items


def get_cache_size(cache_dir: str) -> int:
    return sum(size for _, size, _ in _collect_files(Path(cache_dir)))


def auto_clean_cache(
    cache_dir: str,
    max_bytes: int = DEFAULT_MAX_BYTES_MOBILE,
    ttl_seconds: int = DEFAULT_TTL_SECONDS,
) -> Dict[str, int]:
    """
    先按 TTL 清理过期文件；若总大小仍超过 max_bytes，
    则按最后修改时间从旧到新淘汰（LRU 风格），直到低于上限的 85%。
    """
    root = Path(cache_dir)
    now = time.time()
    removed_files = 0
    freed_bytes = 0

    files = _collect_files(root)
    remaining: List[Tuple[Path, int, float]] = []

    # 1) 清理过期文件
    for fp, size, mtime in files:
        if ttl_seconds > 0 and (now - mtime) > ttl_seconds:
            try:
                fp.unlink(missing_ok=True)
                removed_files += 1
                freed_bytes += size
                continue
            except OSError:
                pass
        remaining.append((fp, size, mtime))

    # 2) 超过上限则按最旧时间淘汰
    total_size = sum(size for _, size, _ in remaining)
    target_size = int(max_bytes * 0.85)
    if total_size > max_bytes:
        remaining.sort(key=lambda x: x[2])
        for fp, size, _ in remaining:
            if total_size <= target_size:
                break
            try:
                fp.unlink(missing_ok=True)
                total_size -= size
                removed_files += 1
                freed_bytes += size
            except OSError:
                continue

    return {
        "removed_files": removed_files,
        "freed_bytes": freed_bytes,
        "remaining_bytes": max(0, total_size),
    }


def clear_all_cache(cache_dir: str) -> Dict[str, int]:
    """手动一键清空缓存目录中的所有文件（不删除根目录本身）"""
    return auto_clean_cache(cache_dir, max_bytes=0, ttl_seconds=0)
