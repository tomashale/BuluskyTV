from __future__ import annotations

import hashlib
import hmac
import re
import secrets
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

PBKDF2_ITERATIONS = 120_000
_SENSITIVE_QUERY_KEYS = {"password", "pass", "pwd", "token", "auth", "key", "sig", "signature", "username", "user"}


def hash_password(password: str, salt: str | None = None) -> str:
    """Hash a protection password using PBKDF2-HMAC-SHA256 with random salt."""
    if not password:
        raise ValueError("Password must not be empty.")
    salt_hex = salt if salt is not None else secrets.token_hex(16)
    digest = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt_hex.encode("utf-8"),
        PBKDF2_ITERATIONS,
    ).hex()
    return f"pbkdf2_sha256${PBKDF2_ITERATIONS}${salt_hex}${digest}"


def verify_password(password: str, stored_hash: str | None) -> bool:
    """Verify a password against a PBKDF2-HMAC-SHA256 hash using constant-time compare."""
    if not password or not stored_hash:
        return False
    parts = stored_hash.split("$")
    if len(parts) != 4 or parts[0] != "pbkdf2_sha256":
        return False
    try:
        iterations = int(parts[1])
    except ValueError:
        return False
    salt_hex, expected_hex = parts[2], parts[3]
    actual_hex = hashlib.pbkdf2_hmac(
        "sha256",
        password.encode("utf-8"),
        salt_hex.encode("utf-8"),
        iterations,
    ).hex()
    return hmac.compare_digest(actual_hex, expected_hex)


def redact_url(raw_url: str) -> str:
    """Mask userinfo and sensitive query parameters in URLs before logging or upload."""
    if not raw_url:
        return ""
    try:
        parts = urlsplit(raw_url)
    except ValueError:
        return "[INVALID_URL]"

    netloc = parts.netloc
    if "@" in netloc:
        _, host_part = netloc.rsplit("@", 1)
        netloc = f"***:***@{host_part}"

    redacted_query = []
    for k, v in parse_qsl(parts.query, keep_blank_values=True):
        if k.lower() in _SENSITIVE_QUERY_KEYS:
            redacted_query.append((k, "***"))
        else:
            redacted_query.append((k, v))

    # Redact common Xtream path pattern /live/<user>/<pass>/<id>
    path = parts.path
    path = re.sub(
        r"(/(?:live|movie|series)/)[^/]+/[^/]+/",
        r"\1***/***/",
        path,
        flags=re.IGNORECASE,
    )
    return urlunsplit((parts.scheme, netloc, path, urlencode(redacted_query), ""))


def redact_sensitive_text(text: str) -> str:
    """Redact credentials, tokens, and inline passwords from diagnostic log text."""
    if not text:
        return ""
    # Replace URLs with redacted form
    out = re.sub(r"https?://[^\s'\"<>]+", lambda m: redact_url(m.group(0)), text)
    # Replace key=value or key: value secrets
    out = re.sub(
        r"(?i)\b(password|passwd|pwd|token|authorization|cookie|secret)\s*([:=])\s*([^\s,;'\"]+)",
        r"\1\2***",
        out,
    )
    return out
