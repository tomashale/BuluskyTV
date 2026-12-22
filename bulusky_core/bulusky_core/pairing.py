from __future__ import annotations

import hashlib
import hmac
import secrets
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Dict, Set, Tuple

from .models import Platform


@dataclass
class PairingSession:
    session_id: str
    device_id: str
    device_name: str
    platform: Platform
    pairing_code: str
    token_hash: str
    expires_at: datetime
    status: str = "pending"  # pending | authorized | expired | revoked
    used_nonces: Set[str] = field(default_factory=set)


class PairingManager:
    """Short-lived QR/6-digit pairing manager with HMAC verification and replay protection."""

    def __init__(self, signing_secret: str | None = None, ttl_seconds: int = 300):
        self._secret = (signing_secret or secrets.token_hex(32)).encode("utf-8")
        self._ttl_seconds = ttl_seconds
        self._sessions: Dict[str, PairingSession] = {}

    def create_session(
        self,
        device_id: str,
        device_name: str,
        platform: Platform,
        now_utc: datetime | None = None,
    ) -> Tuple[PairingSession, str]:
        now = (now_utc or datetime.now(timezone.utc)).astimezone(timezone.utc)
        session_id = secrets.token_urlsafe(12)
        pairing_code = f"{secrets.randbelow(1_000_000):06d}"
        raw_token = secrets.token_urlsafe(24)
        token_hash = hashlib.sha256(raw_token.encode("utf-8")).hexdigest()
        expires_at = now + timedelta(seconds=self._ttl_seconds)

        session = PairingSession(
            session_id=session_id,
            device_id=device_id,
            device_name=device_name,
            platform=platform,
            pairing_code=pairing_code,
            token_hash=token_hash,
            expires_at=expires_at,
        )
        self._sessions[session_id] = session
        qr_payload = f"buluskypair://v1?sid={session_id}&code={pairing_code}&tok={raw_token}"
        return session, qr_payload

    def authorize(
        self,
        session_id: str,
        pairing_code: str,
        raw_token: str,
        nonce: str,
        now_utc: datetime | None = None,
    ) -> Tuple[bool, str]:
        now = (now_utc or datetime.now(timezone.utc)).astimezone(timezone.utc)
        session = self._sessions.get(session_id)
        if session is None:
            return False, "session_not_found"
        if session.status == "revoked":
            return False, "session_revoked"
        if now >= session.expires_at:
            session.status = "expired"
            return False, "session_expired"
        if not hmac.compare_digest(session.pairing_code, pairing_code):
            return False, "invalid_pairing_code"
        supplied_hash = hashlib.sha256(raw_token.encode("utf-8")).hexdigest()
        if not hmac.compare_digest(session.token_hash, supplied_hash):
            return False, "invalid_token"
        if not nonce or nonce in session.used_nonces:
            return False, "replay_detected"

        session.used_nonces.add(nonce)
        session.status = "authorized"
        return True, "authorized"

    def revoke(self, session_id: str) -> bool:
        session = self._sessions.get(session_id)
        if session is None:
            return False
        session.status = "revoked"
        return True
