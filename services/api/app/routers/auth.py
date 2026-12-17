from __future__ import annotations

import asyncio
import logging
import smtplib
import time
from datetime import timedelta
from typing import Literal

import httpx
import jwt
from urllib.parse import quote

from fastapi import APIRouter, BackgroundTasks, Depends, Header, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, EmailStr, Field
from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import get_db
from app.models import AuditLog, LoginThrottle, OtpChallenge, User, _now as utcnow
from app.security import accounts, passwords, sessions
from app.security.auth import decode_claims, hash_otp, new_otp
from app.security.crypto import Cipher, lookup_hash, new_wrapped_dek
from app.security.otp_mail import code_email

router = APIRouter(prefix="/auth", tags=["auth"])
log = logging.getLogger("sushrut.auth")


class EmailOtpRequest(BaseModel):
    email: EmailStr
    lang: str = "en"
    purpose: Literal["signup", "reset"] = "signup"  # only shapes the link in the email; the code works for both


GuestChoice = Literal["merge", "leave"] | None


class OtpVerify(BaseModel):
    """Sign up, or reset a forgotten password: the emailed code proves the email, then `new_password` is set."""
    email: EmailStr
    code: str = Field(pattern=r"^\d{6}$")
    new_password: str = Field(max_length=passwords.MAX_LEN)
    # Signing in to an email that already has an account while holding guest records: bring them into the account
    # ("merge") or leave them on the guest ("leave"). Unset: the server asks (409) when there is something to move.
    guest_records: GuestChoice = None


class PasswordLogin(BaseModel):
    email: EmailStr
    password: str = Field(max_length=passwords.MAX_LEN)
    guest_records: GuestChoice = None


class FirebaseLogin(BaseModel):
    id_token: str


class GoogleLogin(BaseModel):
    credential: str = Field(max_length=4096)   # the ID token Google Identity Services hands the page
    guest_records: GuestChoice = None


class Refresh(BaseModel):
    refresh_token: str


def _new_user(**kw) -> User:
    return User(dek_wrapped=new_wrapped_dek(), **kw)


_bearer = HTTPBearer(auto_error=False)


def _access_claims(creds: HTTPAuthorizationCredentials | None = Depends(_bearer)) -> dict | None:
    """The caller's access-token claims, if they sent one. A token that is sent but invalid is an error (the client
    renews and retries), so a guest's records are never silently left behind."""
    return decode_claims(creds.credentials, "access") if creds else None


def _required(claims: dict | None) -> dict:
    if claims is None:
        raise HTTPException(401, "Not authenticated")
    return claims


@router.post("/guest")
async def guest(db: AsyncSession = Depends(get_db), user_agent: str | None = Header(None)):
    u = _new_user(is_guest=True)
    db.add(u)
    await db.flush()
    tokens = await sessions.start_session(db, u, user_agent)
    await db.commit()
    return {"user_id": u.id, "is_guest": True, **tokens}


def _send_email(to: str, code: str, lang: str, link: str | None = None) -> None:
    s = get_settings()
    msg = code_email(to, s.smtp_from or s.smtp_user, code, lang, max(1, s.otp_ttl_s // 60), link)
    if "resend.com" in s.smtp_host:
        # Resend over HTTPS (the SMTP password is the API key): hosts such as Render's free tier block SMTP ports
        part = lambda kind: (msg.get_body((kind,)) or None) and msg.get_body((kind,)).get_content()  # noqa: E731
        payload = {"from": msg["From"], "to": [to], "subject": msg["Subject"], "text": part("plain")}
        if html := part("html"):
            payload["html"] = html
        r = httpx.post("https://api.resend.com/emails", json=payload, timeout=15,
                       headers={"Authorization": f"Bearer {s.smtp_password}"})
        if r.status_code >= 400:
            raise OSError(f"Resend {r.status_code}: {r.text[:200]}")
        return
    with smtplib.SMTP(s.smtp_host, s.smtp_port, timeout=15) as smtp:
        smtp.starttls()
        if s.smtp_user:
            smtp.login(s.smtp_user, s.smtp_password)
        smtp.send_message(msg)


async def deliver_code(email: str, code: str, lang: str, link: str | None = None) -> None:
    """Email the code. Never returned in a response: the code is the proof that the person reads this inbox. A local
    server with no SMTP writes it to its own log (SUSHRUT_ENV=dev only). Runs after the response has gone, so a
    failure is only logged; the person can ask for a new code."""
    s = get_settings()
    if s.smtp_host:
        try:
            await asyncio.to_thread(_send_email, email, code, lang, link)
        except (OSError, smtplib.SMTPException) as e:
            log.error("Code email failed: %s", e)
        return
    log.warning("SMTP not configured; local server only. Code for %s: %s  link: %s", email, code, link)


def _web_base(origin: str | None) -> str:
    """Where the link in the email opens: the site the request came from when it is one of ours, else WEB_URL."""
    s = get_settings()
    allowed = [o.strip().rstrip("/") for o in s.cors_origins.split(",") if o.strip()]
    if origin and origin.rstrip("/") in allowed:
        return origin.rstrip("/")
    return (s.web_url or (allowed[0] if allowed else "")).rstrip("/")


def code_link(base: str, purpose: str, email: str, code: str) -> str | None:
    # everything after # stays in the browser: the code is never in a server log or a link scanner's request
    return f"{base}/welcome#acct={purpose}&email={quote(email)}&code={code}" if base else None


@router.post("/otp/request")
async def otp_request(body: EmailOtpRequest, background: BackgroundTasks, db: AsyncSession = Depends(get_db),
                      origin: str | None = Header(None)):
    """Email a 6-digit code, for sign-up or for resetting a forgotten password. The answer is the same whether or not
    the email has an account."""
    s = get_settings()
    if not s.smtp_host and not s.is_dev:
        raise HTTPException(503, "Email delivery is not configured")
    ident = lookup_hash(body.email)
    recent = await db.scalars(select(OtpChallenge).where(
        OtpChallenge.identifier_hash == ident,
        OtpChallenge.expires_at > utcnow() + timedelta(seconds=s.otp_ttl_s - 30)))
    if recent.first():
        raise HTTPException(429, "Please wait 30 seconds before requesting another code")
    # challenges made in the last hour (each one expires otp_ttl_s after it was made)
    hour = await db.scalar(select(func.count()).select_from(OtpChallenge).where(
        OtpChallenge.identifier_hash == ident,
        OtpChallenge.expires_at > utcnow() + timedelta(seconds=s.otp_ttl_s) - timedelta(hours=1)))
    if (hour or 0) >= s.otp_per_hour:
        raise HTTPException(429, "Too many codes for this email — please try again in an hour")
    code = new_otp()
    db.add(OtpChallenge(identifier_hash=ident, channel="email", code_hash=hash_otp(code, ident),
                        expires_at=utcnow() + timedelta(seconds=s.otp_ttl_s)))
    await db.commit()
    # sent after the answer, so "Send code" returns at once instead of waiting on the mail server
    background.add_task(deliver_code, body.email, code, body.lang,
                        code_link(_web_base(origin), body.purpose, body.email, code))
    return {"sent": True, "channel": "email"}


async def _finish_login(db: AsyncSession, *, ident: str, email: str, user: User | None, claims: dict | None,
                        choice: GuestChoice, user_agent: str | None, method: str,
                        new_password: str | None = None, on_done=None, email_verified: bool = False) -> dict:
    """Shared end of every email sign-in. A guest's records come along: a new email turns the guest into the account;
    an email that already has an account asks first (409 guest_records) when the guest has anything to move."""
    now = utcnow()
    caller = await db.get(User, claims["sub"]) if claims else None
    guest = caller if caller is not None and caller.is_guest and caller.email_hash is None else None
    existed = user is not None
    outcome, moved, merge = "signed_in", 0, None
    if user is None and guest is not None:
        accounts.claim_guest(guest, ident, email)
        user, outcome = guest, "claimed"
    elif user is None:
        user = _new_user(email_hash=ident)
        db.add(user)
        await db.flush()
        user.email_enc = Cipher(user.dek_wrapped, user.id).enc(email)
        outcome = "created"
    elif guest is not None and guest.id != user.id:
        n = await accounts.records_count(db, guest)
        choice = choice or ("merge" if n == 0 else None)
        if choice is None:
            # nothing is used up: the app asks the person, then sends the same request again with their choice
            await db.rollback()
            raise HTTPException(409, {"code": "guest_records", "records": n,
                                      "message": "This email already has an account. Bring this device's records into it?"})
        if choice == "merge":
            merge = await accounts.merge_guest_into(db, guest, user)
            moved, outcome = merge.total, "merged"
    if on_done:
        on_done()
    password_changed = False
    if new_password is not None:
        user.password_hash = await asyncio.to_thread(passwords.hash_password, new_password)
        user.password_set_at = now
        user.email_verified_at = now
        password_changed = existed
    if email_verified and user.email_verified_at is None:
        user.email_verified_at = now  # Google vouched for the email
    user.last_login_at = now
    if password_changed:
        await sessions.end_all_sessions(db, user.id)  # a reset signs out every other device
    elif claims and claims.get("sid") and outcome == "claimed":
        await sessions.end_session(db, user.id, claims["sid"])  # the guest session's tokens are replaced below
    await db.execute(delete(LoginThrottle).where(LoginThrottle.identifier_hash == ident))
    tokens = await sessions.start_session(db, user, user_agent)
    db.add(AuditLog(actor=user.id, action=f"login_{outcome}", resource="user", resource_id=user.id,
                    detail={"method": method, "password_changed": password_changed}))
    try:
        await db.commit()
    except Exception:
        await db.rollback()
        raise
    if merge is not None:
        merge.remove_old_files()
    return {"user_id": user.id, "is_guest": False, "account": outcome, "records_moved": moved,
            "password_changed": password_changed, **tokens}


@router.post("/otp/verify")
async def otp_verify(body: OtpVerify, db: AsyncSession = Depends(get_db),
                     claims: dict | None = Depends(_access_claims), user_agent: str | None = Header(None)):
    """Sign up, or reset a forgotten password: the emailed code proves the email, and `new_password` becomes the
    account's password. For an email that already has an account this is a password reset: every other device is
    signed out. Sent with a guest's token, the guest's records come along (see _finish_login)."""
    s = get_settings()
    if why := passwords.problem(body.new_password):
        raise HTTPException(422, why)
    ident = lookup_hash(body.email)
    ch = (await db.scalars(select(OtpChallenge).where(
        OtpChallenge.identifier_hash == ident, OtpChallenge.consumed.is_(False)
    ).order_by(OtpChallenge.expires_at.desc()))).first()
    if ch is None or ch.expires_at < utcnow():
        raise HTTPException(400, "Code expired — request a new one")
    if ch.attempts >= s.otp_max_attempts:
        raise HTTPException(429, "Too many attempts — request a new code")
    if ch.code_hash != hash_otp(body.code, ident):
        ch.attempts += 1
        await db.commit()
        raise HTTPException(400, "Incorrect code")
    user = (await db.scalars(select(User).where(User.email_hash == ident))).first()

    def consume():
        ch.consumed = True

    return await _finish_login(db, ident=ident, email=body.email, user=user, claims=claims,
                               choice=body.guest_records, user_agent=user_agent, method="email_code",
                               new_password=body.new_password, on_done=consume)


@router.post("/login")
async def password_login(body: PasswordLogin, db: AsyncSession = Depends(get_db),
                         claims: dict | None = Depends(_access_claims), user_agent: str | None = Header(None)):
    """Sign in with email and password. Wrong email and wrong password get the same answer. After
    login_max_failures wrong tries an email is locked for login_lock_s (or until its password is reset)."""
    s = get_settings()
    ident = lookup_hash(body.email)
    now = utcnow()
    th = await db.get(LoginThrottle, ident)
    if th is not None and th.locked_until and th.locked_until > now:
        raise HTTPException(429, "Too many wrong passwords. Try again in 15 minutes, or reset your password.")
    user = (await db.scalars(select(User).where(User.email_hash == ident))).first()
    ok = await asyncio.to_thread(passwords.check_password, body.password, user.password_hash if user else None)
    if not ok or user is None:
        if th is None:
            th = LoginThrottle(identifier_hash=ident, failures=0, first_failure_at=now)
            db.add(th)
        elif now - th.first_failure_at > timedelta(seconds=s.login_lock_s):
            th.failures, th.first_failure_at = 0, now
        th.failures += 1
        if th.failures >= s.login_max_failures:
            th.locked_until, th.failures = now + timedelta(seconds=s.login_lock_s), 0
        await db.commit()
        raise HTTPException(401, "Wrong email or password")
    new_hash = None
    if passwords.needs_rehash(user.password_hash):
        new_hash = await asyncio.to_thread(passwords.hash_password, body.password)

    def rehash():
        if new_hash:
            user.password_hash = new_hash

    return await _finish_login(db, ident=ident, email=body.email, user=user, claims=claims,
                               choice=body.guest_records, user_agent=user_agent, method="password", on_done=rehash)


# --- Phone OTP via Firebase Authentication (free Spark-plan quota; Firebase handles Indian DLT SMS) ---
_GOOGLE_CERTS = "https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com"
_cert_cache: dict = {"at": 0.0, "certs": {}}


async def _firebase_certs() -> dict:
    if time.time() - _cert_cache["at"] > 3600:
        async with httpx.AsyncClient(timeout=10) as c:
            r = await c.get(_GOOGLE_CERTS)
            r.raise_for_status()
            _cert_cache.update(at=time.time(), certs=r.json())
    return _cert_cache["certs"]


@router.post("/firebase")
async def firebase_login(body: FirebaseLogin, db: AsyncSession = Depends(get_db),
                         user_agent: str | None = Header(None)):
    s = get_settings()
    if not s.firebase_project_id:
        raise HTTPException(503, "Phone login is not configured (FIREBASE_PROJECT_ID)")
    from cryptography.x509 import load_pem_x509_certificate

    kid = jwt.get_unverified_header(body.id_token).get("kid")
    pem = (await _firebase_certs()).get(kid)
    if not pem:
        raise HTTPException(401, "Unknown signing key")
    key = load_pem_x509_certificate(pem.encode()).public_key()
    try:
        claims = jwt.decode(body.id_token, key, algorithms=["RS256"], audience=s.firebase_project_id,
                            issuer=f"https://securetoken.google.com/{s.firebase_project_id}")
    except jwt.PyJWTError as e:
        raise HTTPException(401, f"Invalid Firebase token: {e}") from e
    phone = claims.get("phone_number")
    if not phone:
        raise HTTPException(400, "Token has no verified phone number")
    ident = lookup_hash(phone)
    user = (await db.scalars(select(User).where(User.phone_hash == ident))).first()
    if user is None:
        user = _new_user(phone_hash=ident)
        db.add(user)
        await db.flush()
        user.phone_enc = Cipher(user.dek_wrapped, user.id).enc(phone)
    user.last_login_at = utcnow()
    tokens = await sessions.start_session(db, user, user_agent)
    await db.commit()
    return {"user_id": user.id, "is_guest": False, **tokens}


_GOOGLE_JWKS = "https://www.googleapis.com/oauth2/v3/certs"
_google_keys: jwt.PyJWKClient | None = None


@router.get("/providers")
async def providers():
    """Which sign-in buttons the website shows; the Google client ID is public by design."""
    return {"google_client_id": get_settings().google_client_id or None}


@router.post("/google")
async def google_login(body: GoogleLogin, db: AsyncSession = Depends(get_db),
                       claims: dict | None = Depends(_access_claims), user_agent: str | None = Header(None)):
    """Sign in with Google: the verified Google email is the account, exactly as if its code had been typed in.
    The same email signed up with a password is the same account; a guest's records come along as for email."""
    global _google_keys
    s = get_settings()
    if not s.google_client_id:
        raise HTTPException(503, "Google sign-in is not configured (GOOGLE_CLIENT_ID)")
    _google_keys = _google_keys or jwt.PyJWKClient(_GOOGLE_JWKS, cache_keys=True)
    try:
        key = (await asyncio.to_thread(_google_keys.get_signing_key_from_jwt, body.credential)).key
        g = jwt.decode(body.credential, key, algorithms=["RS256"], audience=s.google_client_id,
                       issuer=["https://accounts.google.com", "accounts.google.com"])
    except jwt.PyJWTError as e:
        raise HTTPException(401, f"Invalid Google sign-in: {e}") from e
    email = str(g.get("email") or "").strip().lower()
    if not email or g.get("email_verified") not in (True, "true"):
        raise HTTPException(400, "This Google account has no verified email")
    ident = lookup_hash(email)
    user = (await db.scalars(select(User).where(User.email_hash == ident))).first()
    out = await _finish_login(db, ident=ident, email=email, user=user, claims=claims, choice=body.guest_records,
                              user_agent=user_agent, method="google", email_verified=True)
    return {**out, "email": email}


@router.post("/refresh")
async def refresh(body: Refresh, db: AsyncSession = Depends(get_db), user_agent: str | None = Header(None)):
    tokens = await sessions.renew(db, body.refresh_token, user_agent)
    await db.commit()
    return tokens


@router.post("/logout", status_code=204)
async def logout(claims: dict | None = Depends(_access_claims), db: AsyncSession = Depends(get_db)):
    """Sign this device out. Its refresh token stops working; the short-lived access token runs out by itself."""
    c = _required(claims)
    await sessions.end_session(db, c["sub"], c.get("sid"))
    await db.commit()


@router.post("/logout-all")
async def logout_all(keep_this_device: bool = False, claims: dict | None = Depends(_access_claims),
                     db: AsyncSession = Depends(get_db)):
    """Sign out every device (or every other device). Each one can keep working for at most the access token's
    lifetime (15 minutes), then has to sign in again."""
    c = _required(claims)
    n = await sessions.end_all_sessions(db, c["sub"], keep=c.get("sid") if keep_this_device else None)
    db.add(AuditLog(actor=c["sub"], action="logout_all", resource="user", resource_id=c["sub"]))
    await db.commit()
    return {"ended": n}


@router.get("/sessions")
async def list_sessions(claims: dict | None = Depends(_access_claims), db: AsyncSession = Depends(get_db)):
    c = _required(claims)
    return [{"id": x.id, "device": x.device, "created_at": x.created_at, "last_used_at": x.last_used_at,
             "current": x.id == c.get("sid")} for x in await sessions.live_sessions(db, c["sub"])]


@router.delete("/sessions/{sid}", status_code=204)
async def end_session(sid: str, claims: dict | None = Depends(_access_claims), db: AsyncSession = Depends(get_db)):
    c = _required(claims)
    if not await sessions.end_session(db, c["sub"], sid):
        raise HTTPException(404, "No such signed-in device")
    await db.commit()


@router.get("/account")
async def account(claims: dict | None = Depends(_access_claims), db: AsyncSession = Depends(get_db)):
    """Who is signed in: guest or email account (the email itself, for the account screen)."""
    c = _required(claims)
    u = await db.get(User, c["sub"])
    if u is None:
        raise HTTPException(401, "User not found")
    cipher = Cipher(u.dek_wrapped, u.id)
    return {"user_id": u.id, "is_guest": u.is_guest, "email": cipher.dec(u.email_enc) if u.email_enc else None,
            "email_verified_at": u.email_verified_at, "has_password": u.password_hash is not None,
            "phone_linked": u.phone_hash is not None,
            "created_at": u.created_at, "last_login_at": u.last_login_at}
