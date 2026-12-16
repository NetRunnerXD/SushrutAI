"""Login sessions: one row per signed-in device, so a device can be signed out and "sign out everywhere" works.

Access tokens stay short (15 minutes) and are not checked against this table on every request; a cancelled
session simply cannot renew. Refresh tokens rotate on each renewal. Presenting a refresh token whose id is neither
the session's current one nor, for a few seconds, the one just replaced means the token was copied: the session is
cancelled and the device has to sign in again.
"""
from __future__ import annotations

import secrets
from datetime import timedelta

from fastapi import HTTPException, status
from sqlalchemy import select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.models import LoginSession, User, _now as utcnow
from app.security.auth import decode_claims, issue_tokens


def device_label(user_agent: str | None) -> str | None:
    """A short, non-identifying name for the device list ("Android app", "Chrome on Windows")."""
    ua = (user_agent or "").lower()
    if not ua:
        return None
    if "okhttp" in ua or "ktor" in ua or "sushrutai-android" in ua:
        return "Android app"
    browser = next((name for key, name in (("edg/", "Edge"), ("opr/", "Opera"), ("samsungbrowser", "Samsung Internet"),
                                           ("firefox", "Firefox"), ("chrome", "Chrome"), ("safari", "Safari"))
                    if key in ua), "Browser")
    system = next((name for key, name in (("android", "Android"), ("iphone", "iPhone"), ("ipad", "iPad"),
                                          ("windows", "Windows"), ("mac os", "Mac"), ("linux", "Linux")) if key in ua), None)
    return f"{browser} on {system}" if system else browser


async def start_session(db: AsyncSession, user: User, user_agent: str | None = None) -> dict:
    """New login session for `user` and its first tokens. The caller commits."""
    s = get_settings()
    now = utcnow()
    jti = secrets.token_hex(16)
    sess = LoginSession(user_id=user.id, refresh_jti=jti, device=device_label(user_agent), created_at=now,
                        last_used_at=now, expires_at=now + timedelta(days=s.jwt_refresh_days))
    db.add(sess)
    user.last_seen_at = now
    return issue_tokens(user.id, sess.id, jti)


async def renew(db: AsyncSession, refresh_token: str, user_agent: str | None = None) -> dict:
    """Swap a refresh token for new tokens (rotation + reuse detection). The caller commits."""
    claims = decode_claims(refresh_token, "refresh")
    user = await db.get(User, claims["sub"])
    if user is None:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "User not found")
    sid = claims.get("sid")
    if not sid:
        # a token from before login sessions existed: give the device a session instead of signing it out
        return await start_session(db, user, user_agent)
    sess = await db.get(LoginSession, sid)
    now = utcnow()
    if sess is None or sess.user_id != user.id or sess.revoked_at is not None or sess.expires_at < now:
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Signed out — please sign in again")
    jti = claims.get("jti")
    if jti != sess.refresh_jti:
        grace = timedelta(seconds=get_settings().session_grace_s)
        if jti and jti == sess.prev_jti and sess.rotated_at and now - sess.rotated_at <= grace:
            # two renewals raced (two tabs, a retry): hand out the session's current tokens again
            return issue_tokens(user.id, sess.id, sess.refresh_jti)
        sess.revoked_at = now  # an old token came back: assume it was copied and end the session
        await db.commit()
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "Signed out — please sign in again")
    sess.prev_jti, sess.refresh_jti, sess.rotated_at = sess.refresh_jti, secrets.token_hex(16), now
    sess.last_used_at = now
    user.last_seen_at = now
    return issue_tokens(user.id, sess.id, sess.refresh_jti)


async def end_session(db: AsyncSession, user_id: str, sid: str | None) -> bool:
    """Cancel one session of `user_id`. False when there is no such live session. The caller commits."""
    if not sid:
        return False
    sess = await db.get(LoginSession, sid)
    if sess is None or sess.user_id != user_id or sess.revoked_at is not None:
        return False
    sess.revoked_at = utcnow()
    return True


async def end_all_sessions(db: AsyncSession, user_id: str, keep: str | None = None) -> int:
    """Cancel every live session of `user_id` except `keep`. Returns how many. The caller commits."""
    q = update(LoginSession).where(LoginSession.user_id == user_id, LoginSession.revoked_at.is_(None))
    if keep:
        q = q.where(LoginSession.id != keep)
    res = await db.execute(q.values(revoked_at=utcnow()))
    return res.rowcount or 0


async def live_sessions(db: AsyncSession, user_id: str) -> list[LoginSession]:
    now = utcnow()
    return list(await db.scalars(select(LoginSession).where(
        LoginSession.user_id == user_id, LoginSession.revoked_at.is_(None), LoginSession.expires_at > now,
    ).order_by(LoginSession.last_used_at.desc())))
