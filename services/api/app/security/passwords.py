"""Password hashing with scrypt from Python's standard library (no extra dependency).

Stored as "scrypt$<log2 n>$<r>$<p>$<salt b64>$<hash b64>", so the cost can be raised later: a hash made with older
settings still checks, and `needs_rehash` says when to store a stronger one at the next sign-in.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import secrets

_LOG_N, _R, _P = 15, 8, 1  # 32 MiB and roughly 0.1 s per check on a small server
_MAXMEM = 64 * 1024 * 1024
MIN_LEN, MAX_LEN = 8, 128


def _scrypt(password: str, salt: bytes, log_n: int, r: int, p: int) -> bytes:
    return hashlib.scrypt(password.encode(), salt=salt, n=1 << log_n, r=r, p=p, maxmem=_MAXMEM, dklen=32)


def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    digest = _scrypt(password, salt, _LOG_N, _R, _P)
    b64 = lambda b: base64.b64encode(b).decode()  # noqa: E731
    return f"scrypt${_LOG_N}${_R}${_P}${b64(salt)}${b64(digest)}"


def check_password(password: str, stored: str | None) -> bool:
    """True when `password` matches `stored`. With no stored hash it still does the work, so the time taken does not
    show whether the email has an account."""
    if not stored:
        _scrypt(password, b"\0" * 16, _LOG_N, _R, _P)
        return False
    try:
        kind, log_n, r, p, salt, digest = stored.split("$")
        if kind != "scrypt":
            return False
        got = _scrypt(password, base64.b64decode(salt), int(log_n), int(r), int(p))
    except (ValueError, TypeError):
        return False
    return hmac.compare_digest(got, base64.b64decode(digest))


def needs_rehash(stored: str) -> bool:
    return not stored.startswith(f"scrypt${_LOG_N}${_R}${_P}$")


def problem(password: str) -> str | None:
    """Why a new password can't be used, or None."""
    if len(password) < MIN_LEN:
        return f"Use at least {MIN_LEN} characters"
    if len(password) > MAX_LEN:
        return f"Use at most {MAX_LEN} characters"
    if not password.strip():
        return "The password can't be only spaces"
    return None
