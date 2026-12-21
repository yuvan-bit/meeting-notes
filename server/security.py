from __future__ import annotations

import hashlib
import hmac
import secrets
import threading
import time
from collections import defaultdict, deque

CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
SCRYPT_N = 2**14
SCRYPT_R = 8
# OWASP's lower-memory scrypt profile: N=2^14, r=8, p=5 (16 MiB).
SCRYPT_P = 5
_PASSWORD_SLOTS = threading.BoundedSemaphore(2)


class PasswordHashBusy(Exception):
    pass


def _derive_password(password: str, salt: bytes) -> bytes:
    if not _PASSWORD_SLOTS.acquire(blocking=False):
        raise PasswordHashBusy("密码验证繁忙，请稍后重试")
    try:
        return hashlib.scrypt(
            password.encode("utf-8"), salt=salt, n=SCRYPT_N, r=SCRYPT_R,
            p=SCRYPT_P, maxmem=64 * 1024 * 1024, dklen=32,
        )
    finally:
        _PASSWORD_SLOTS.release()


def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    derived = _derive_password(password, salt)
    return f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${salt.hex()}${derived.hex()}"


def verify_password(password: str, encoded: str | None) -> bool:
    # Always do a KDF, including for unknown usernames. Stored parameters are
    # deliberately fixed so a malformed hash cannot request unbounded memory.
    valid = False
    salt, expected = b"lingxu-dummy-key", bytes(32)
    try:
        scheme, n, r, p, salt_hex, digest_hex = (encoded or "").split("$")
        if (scheme, n, r, p) == ("scrypt", str(SCRYPT_N), str(SCRYPT_R), str(SCRYPT_P)):
            parsed_salt, parsed_digest = bytes.fromhex(salt_hex), bytes.fromhex(digest_hex)
            if len(parsed_salt) == 16 and len(parsed_digest) == 32:
                salt, expected, valid = parsed_salt, parsed_digest, True
    except (ValueError, TypeError):
        pass
    actual = _derive_password(password, salt)
    return hmac.compare_digest(actual, expected) and valid


def new_token() -> str:
    return "mn_" + secrets.token_urlsafe(32)


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def new_pairing_code() -> str:
    return "".join(secrets.choice(CODE_ALPHABET) for _ in range(8))


def hash_pairing_code(code: str, pepper: str) -> str:
    normalized = code.strip().upper().encode("utf-8")
    return hmac.new(pepper.encode("utf-8"), normalized, hashlib.sha256).hexdigest()


def extract_bearer(header: str | None) -> str | None:
    if not header:
        return None
    scheme, _, value = header.partition(" ")
    if scheme.lower() != "bearer":
        return None
    value = value.strip()
    return value or None


class AttemptLimiter:
    """Small in-memory limiter for the pairing endpoint."""

    def __init__(self, limit: int = 10, window_seconds: float = 300) -> None:
        self.limit = limit
        self.window = window_seconds
        self._attempts: dict[str, deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def allow(self, key: str) -> bool:
        now = time.monotonic()
        with self._lock:
            bucket = self._attempts[key]
            while bucket and now - bucket[0] > self.window:
                bucket.popleft()
            if len(bucket) >= self.limit:
                return False
            bucket.append(now)
            return True

    def clear(self, key: str) -> None:
        with self._lock:
            self._attempts.pop(key, None)
