#!/usr/bin/env python3
"""Lightweight signed & encrypted playlist proxy for GitHub-hosted M3U files (Mode 2: zero user login).

Features:
- Fetches M3U from GitHub (supports optional read-only GITHUB_TOKEN env var for private repos).
- In-memory TTL cache (default 600s) to avoid hammering GitHub.
- Per-IP sliding-window rate limiting (default 30 requests / 60s).
- HMAC-SHA256 request verification with timestamp window and nonce replay protection.
- AES-256-GCM encrypted JSON response matching ApiSecurityClient.kt.

Requires: pip install cryptography
All secrets and source URLs are configured via environment variables (never hardcoded).
"""
import base64
import hashlib
import hmac
import json
import os
import sys
import threading
import time
import urllib.request
from collections import defaultdict, deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Deque, Dict, List, Tuple

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAX_SKEW_SECONDS = 300
CACHE_TTL_SECONDS = int(os.environ.get("CACHE_TTL_SECONDS", "600"))
RATE_LIMIT_MAX = int(os.environ.get("RATE_LIMIT_MAX", "30"))
RATE_LIMIT_WINDOW = int(os.environ.get("RATE_LIMIT_WINDOW", "60"))
GITHUB_M3U_URL = os.environ.get(
    "GITHUB_M3U_URL",
    "https://raw.githubusercontent.com/tomashale/BuluskyTV/main/playlists/hk_mo_tw_jp_kr.m3u",
)
GITHUB_TOKEN = os.environ.get("GITHUB_TOKEN", "").strip()
PROXY_PORT = int(os.environ.get("PORT", "8787"))


class RateLimiter:
    def __init__(self, max_requests: int, window_seconds: int):
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self._hits: Dict[str, Deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def allow(self, client_ip: str) -> bool:
        now = time.monotonic()
        cutoff = now - self.window_seconds
        with self._lock:
            q = self._hits[client_ip]
            while q and q[0] < cutoff:
                q.popleft()
            if len(q) >= self.max_requests:
                return False
            q.append(now)
            return True


class PlaylistCache:
    def __init__(self, source_url: str, ttl_seconds: int, github_token: str = ""):
        self.source_url = source_url
        self.ttl_seconds = ttl_seconds
        self.github_token = github_token
        self._cached_payload: dict = {}
        self._expires_at: float = 0.0
        self._lock = threading.Lock()

    def _fetch_raw(self) -> str:
        headers = {"User-Agent": "bulusky-tv-proxy/1.0"}
        if self.github_token:
            headers["Authorization"] = f"Bearer {self.github_token}"
        req = urllib.request.Request(self.source_url, headers=headers)
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.read().decode("utf-8", errors="ignore")

    @staticmethod
    def parse_m3u(text: str) -> List[dict]:
        channels: List[dict] = []
        name = ""
        group = ""
        for raw in text.splitlines():
            line = raw.strip()
            if not line or line.upper().startswith("#EXTM3U"):
                continue
            if line.startswith("#EXTINF"):
                group = ""
                if 'group-title="' in line:
                    start = line.find('group-title="') + len('group-title="')
                    end = line.find('"', start)
                    if end > start:
                        group = line[start:end]
                name = line.split(",", 1)[1].strip() if "," in line else "Unknown"
            elif line.startswith("#"):
                continue
            elif line.startswith(("http://", "https://")):
                channels.append({"name": name or "Unknown", "group": group, "url": line})
                name = ""
                group = ""
        return channels

    def get_payload(self, fetcher=None) -> dict:
        now = time.monotonic()
        with self._lock:
            if self._cached_payload and now < self._expires_at:
                return self._cached_payload
            raw = fetcher() if fetcher is not None else self._fetch_raw()
            channels = self.parse_m3u(raw)
            self._cached_payload = {
                "updatedAt": int(time.time()),
                "count": len(channels),
                "channels": channels,
            }
            self._expires_at = now + self.ttl_seconds
            return self._cached_payload


class ProxySecurity:
    def __init__(self, hmac_secret: bytes, aes_key_32: bytes):
        if len(aes_key_32) != 32:
            raise ValueError("API_AES_KEY_B64 must decode to exactly 32 bytes")
        self.hmac_secret = hmac_secret
        self.aesgcm = AESGCM(aes_key_32)
        self._used_nonces: Dict[str, int] = {}
        self._lock = threading.Lock()

    def verify(self, method: str, path: str, ts_str: str, nonce: str, sig: str) -> Tuple[bool, str]:
        if not (ts_str and nonce and sig):
            return False, "missing auth headers"
        try:
            ts = int(ts_str)
        except ValueError:
            return False, "invalid timestamp"
        now = int(time.time())
        if abs(now - ts) > MAX_SKEW_SECONDS:
            return False, "timestamp expired"
        with self._lock:
            expired = [n for n, exp in self._used_nonces.items() if exp < now]
            for n in expired:
                del self._used_nonces[n]
            if nonce in self._used_nonces:
                return False, "nonce replayed"
            canonical = f"{method.upper()}\n{path}\n{ts_str}\n{nonce}".encode("utf-8")
            expected = hmac.new(self.hmac_secret, canonical, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(expected, sig.lower()):
                return False, "invalid signature"
            self._used_nonces[nonce] = now + MAX_SKEW_SECONDS
        return True, "ok"

    def encrypt_json(self, payload: dict) -> bytes:
        plaintext = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        iv = os.urandom(12)
        ct = self.aesgcm.encrypt(iv, plaintext, associated_data=None)
        envelope = {
            "iv": base64.b64encode(iv).decode("ascii"),
            "data": base64.b64encode(ct).decode("ascii"),
        }
        return json.dumps(envelope, ensure_ascii=False).encode("utf-8")


def make_handler(security: ProxySecurity, cache: PlaylistCache, limiter: RateLimiter):
    class Handler(BaseHTTPRequestHandler):
        def _send_json(self, code: int, body: bytes):
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            path = self.path.split("?", 1)[0]
            if path == "/healthz":
                self._send_json(200, b'{"status":"ok"}')
                return
            if path != "/api/channels":
                self._send_json(404, b'{"error":"not found"}')
                return

            client_ip = self.headers.get("X-Forwarded-For", "").split(",")[0].strip() or self.client_address[0]
            if not limiter.allow(client_ip):
                self._send_json(429, b'{"error":"rate limit exceeded"}')
                return

            ok, reason = security.verify(
                method="GET",
                path=path,
                ts_str=self.headers.get("X-Timestamp", ""),
                nonce=self.headers.get("X-Nonce", ""),
                sig=self.headers.get("X-Signature", ""),
            )
            if not ok:
                self._send_json(403, json.dumps({"error": reason}).encode("utf-8"))
                return

            try:
                payload = cache.get_payload()
                encrypted = security.encrypt_json(payload)
                self._send_json(200, encrypted)
            except Exception as exc:
                print(f"[ERROR] Failed to fetch/encrypt playlist: {exc}", file=sys.stderr)
                self._send_json(502, b'{"error":"upstream playlist unavailable"}')

        def log_message(self, fmt, *args):
            print(f"[HTTP] {self.client_address[0]} - {fmt % args}")

    return Handler


def main() -> int:
    hmac_env = os.environ.get("API_HMAC_KEY", "").strip()
    aes_b64 = os.environ.get("API_AES_KEY_B64", "").strip()
    if not hmac_env or not aes_b64:
        print(
            "[ERROR] Missing required env vars: API_HMAC_KEY and API_AES_KEY_B64",
            file=sys.stderr,
        )
        return 1
    aes_key = base64.b64decode(aes_b64)
    security = ProxySecurity(hmac_env.encode("utf-8"), aes_key)
    cache = PlaylistCache(GITHUB_M3U_URL, CACHE_TTL_SECONDS, GITHUB_TOKEN)
    limiter = RateLimiter(RATE_LIMIT_MAX, RATE_LIMIT_WINDOW)

    server = ThreadingHTTPServer(("0.0.0.0", PROXY_PORT), make_handler(security, cache, limiter))
    print(f"[START] bulusky playlist proxy listening on :{PROXY_PORT} (cache={CACHE_TTL_SECONDS}s, limit={RATE_LIMIT_MAX}/{RATE_LIMIT_WINDOW}s)")
    server.serve_forever()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
