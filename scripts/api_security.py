#!/usr/bin/env python3
"""Server-side HMAC-SHA256 request verification and AES-256-GCM JSON encryption helper.

Requires: pip install cryptography
Secrets must come from environment variables or a secret manager (never hardcoded).
"""
import base64
import hashlib
import hmac
import json
import os
import time
from typing import Dict, Tuple

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAX_SKEW_SECONDS = 300


class ApiSecurityServer:
    def __init__(self, hmac_secret: bytes, aes_key_32: bytes):
        if len(aes_key_32) != 32:
            raise ValueError("AES-256 key must be exactly 32 bytes")
        self.hmac_secret = hmac_secret
        self.aesgcm = AESGCM(aes_key_32)
        # Replace with Redis (SETNX + EX 300) in multi-instance production deployments.
        self._used_nonces: Dict[str, int] = {}

    def _canonical_string(self, method: str, path: str, timestamp: str, nonce: str) -> bytes:
        return f"{method.upper()}\n{path}\n{timestamp}\n{nonce}".encode("utf-8")

    def verify_request(
        self, method: str, path: str, timestamp: str, nonce: str, signature: str
    ) -> Tuple[bool, str]:
        if not (timestamp and nonce and signature):
            return False, "missing auth headers"

        try:
            ts = int(timestamp)
        except ValueError:
            return False, "invalid timestamp"

        now = int(time.time())
        if abs(now - ts) > MAX_SKEW_SECONDS:
            return False, "timestamp expired"

        expired = [n for n, exp in self._used_nonces.items() if exp < now]
        for n in expired:
            del self._used_nonces[n]
        if nonce in self._used_nonces:
            return False, "nonce replayed"

        expected = hmac.new(
            self.hmac_secret,
            self._canonical_string(method, path, timestamp, nonce),
            hashlib.sha256,
        ).hexdigest()

        if not hmac.compare_digest(expected, signature.lower()):
            return False, "invalid signature"

        self._used_nonces[nonce] = now + MAX_SKEW_SECONDS
        return True, "ok"

    def encrypt_json(self, payload: dict) -> dict:
        plaintext = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        iv = os.urandom(12)
        ciphertext_with_tag = self.aesgcm.encrypt(iv, plaintext, associated_data=None)
        return {
            "iv": base64.b64encode(iv).decode("ascii"),
            "data": base64.b64encode(ciphertext_with_tag).decode("ascii"),
        }


if __name__ == "__main__":
    hmac_key = os.environ.get("API_HMAC_KEY", os.urandom(32).hex()).encode("utf-8")
    aes_key = (
        base64.b64decode(os.environ["API_AES_KEY_B64"])
        if "API_AES_KEY_B64" in os.environ
        else os.urandom(32)
    )
    server = ApiSecurityServer(hmac_key, aes_key)

    ts = str(int(time.time()))
    nonce = os.urandom(8).hex()
    sig = hmac.new(
        hmac_key, f"GET\n/api/channels\n{ts}\n{nonce}".encode("utf-8"), hashlib.sha256
    ).hexdigest()

    ok, reason = server.verify_request("GET", "/api/channels", ts, nonce, sig)
    print("verify:", ok, reason)
    print("encrypted:", server.encrypt_json({"channels": [{"name": "Demo", "url": "https://example.com/a.m3u8"}]}))
