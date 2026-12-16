"""Optional email accounts: guest -> account (claim and merge), login sessions, code limits, idle-guest clean-up."""
from __future__ import annotations

import io
import uuid
from datetime import timedelta

import pytest
from PIL import Image
from sqlalchemy import select

from app.config import get_settings
from app.db import SessionLocal, scope_to
from app.langs import LANG_CODES
from app.models import ChatSession, LoginSession, Message, OtpChallenge, User, _now as utcnow
from app.security.crypto import Cipher, lookup_hash
from tests.conftest import LINKS, OUTBOX


def _h(tok: dict) -> dict:
    return {"Authorization": f"Bearer {tok['access_token']}"}


def _email() -> str:
    return f"p{uuid.uuid4().hex[:10]}@example.org"


async def _guest(client) -> dict:
    g = (await client.post("/auth/guest")).json()
    await client.post("/consents", json={"purposes": ["core_service", "history_storage"]}, headers=_h(g))
    return g


async def _code(client, email: str) -> str:
    async with SessionLocal() as db:  # step past the 30-second gap between codes (tests sign in many times)
        for ch in await db.scalars(select(OtpChallenge).where(OtpChallenge.identifier_hash == lookup_hash(email))):
            ch.expires_at -= timedelta(seconds=40)
        await db.commit()
    r = await client.post("/auth/otp/request", json={"email": email})
    assert r.status_code == 200, r.text
    assert "dev_code" not in r.json()  # the code only ever goes by email
    return OUTBOX[email]


PW = "correct horse battery"
_signed_up: set[str] = set()


async def _account(client, email: str) -> dict:
    """Sign up the first time, then sign in with the password (another device)."""
    if email in _signed_up:
        r = await client.post("/auth/login", json={"email": email, "password": PW})
    else:
        r = await client.post("/auth/otp/verify", json={"email": email, "code": await _code(client, email),
                                                        "new_password": PW})
        _signed_up.add(email)
    assert r.status_code == 200, r.text
    return r.json()


def _png() -> bytes:
    b = io.BytesIO()
    Image.new("RGB", (40, 30), (200, 30, 30)).save(b, format="PNG")
    return b.getvalue()


# ---------------------------------------------------------------- sessions
async def test_refresh_rotates_and_a_reused_token_ends_the_session(client):
    g = await _guest(client)
    r1 = (await client.post("/auth/refresh", json={"refresh_token": g["refresh_token"]})).json()
    assert r1["refresh_token"] != g["refresh_token"]
    # a race (two tabs) within the grace period gets the current tokens again, not an error
    again = await client.post("/auth/refresh", json={"refresh_token": g["refresh_token"]})
    assert again.status_code == 200 and again.json()["refresh_token"] == r1["refresh_token"]
    # after the grace period the old token is treated as copied: the whole session ends
    async with SessionLocal() as db:
        sess = (await db.scalars(select(LoginSession).where(LoginSession.user_id == g["user_id"]))).one()
        sess.rotated_at = utcnow() - timedelta(minutes=5)
        await db.commit()
    assert (await client.post("/auth/refresh", json={"refresh_token": g["refresh_token"]})).status_code == 401
    assert (await client.post("/auth/refresh", json={"refresh_token": r1["refresh_token"]})).status_code == 401


async def test_old_session_less_refresh_tokens_still_work(client):
    from app.security.auth import decode_claims, issue_tokens

    g = await _guest(client)
    legacy = issue_tokens(g["user_id"])  # what every device holds before this change
    assert "sid" not in decode_claims(legacy["refresh_token"], "refresh")
    r = await client.post("/auth/refresh", json={"refresh_token": legacy["refresh_token"]})
    assert r.status_code == 200 and decode_claims(r.json()["refresh_token"], "refresh").get("sid")


async def test_logout_and_logout_everywhere(client):
    email = _email()
    a = await _account(client, email)
    b = await _account(client, email)  # a second device
    sess = (await client.get("/auth/sessions", headers=_h(a))).json()
    assert len(sess) == 2 and sum(s["current"] for s in sess) == 1

    assert (await client.post("/auth/logout", headers=_h(a))).status_code == 204
    assert (await client.post("/auth/refresh", json={"refresh_token": a["refresh_token"]})).status_code == 401
    assert (await client.post("/auth/refresh", json={"refresh_token": b["refresh_token"]})).status_code == 200

    c = await _account(client, email)
    r = (await client.post("/auth/logout-all?keep_this_device=true", headers=_h(c))).json()
    assert r["ended"] >= 1
    assert (await client.get("/auth/sessions", headers=_h(c))).json()[0]["current"] is True
    r = (await client.post("/auth/logout-all", headers=_h(c))).json()
    assert r["ended"] == 1
    assert (await client.post("/auth/refresh", json={"refresh_token": c["refresh_token"]})).status_code == 401


async def test_end_one_device_and_not_someone_elses(client):
    email = _email()
    a, b = await _account(client, email), await _account(client, email)
    other = await _guest(client)
    sid_b = next(s["id"] for s in (await client.get("/auth/sessions", headers=_h(a))).json() if not s["current"])
    assert (await client.delete(f"/auth/sessions/{sid_b}", headers=_h(other))).status_code == 404
    assert (await client.delete(f"/auth/sessions/{sid_b}", headers=_h(a))).status_code == 204
    assert (await client.post("/auth/refresh", json={"refresh_token": b["refresh_token"]})).status_code == 401


# ---------------------------------------------------------------- guest -> account
async def test_new_email_turns_the_guest_into_the_account(client):
    g = await _guest(client)
    await client.put("/me/profile", json={"name": "Asha", "emergency_contact": "Ravi 9876543210"}, headers=_h(g))
    await client.post("/me/medications", json={"name": "Metformin 500 mg"}, headers=_h(g))
    email = _email()
    r = await client.post("/auth/otp/verify", json={"email": email, "code": await _code(client, email),
                                                    "new_password": PW}, headers=_h(g))
    _signed_up.add(email)
    j = r.json()
    assert r.status_code == 200 and j["account"] == "claimed" and j["user_id"] == g["user_id"]
    acct = (await client.get("/auth/account", headers=_h(j))).json()
    assert acct["is_guest"] is False and acct["email"] == email and acct["email_verified_at"]
    meds = (await client.get("/me/medications", headers=_h(j))).json()
    assert [m["name"] for m in meds] == ["Metformin 500 mg"]
    assert (await client.get("/me/profile", headers=_h(j))).json()["name"] == "Asha"
    # the guest session was replaced by the account's
    assert (await client.post("/auth/refresh", json={"refresh_token": g["refresh_token"]})).status_code == 401
    # signing in again later from a fresh device finds the same account
    again = await _account(client, email)
    assert again["user_id"] == g["user_id"] and again["account"] == "signed_in"


async def test_existing_email_asks_then_merges_everything(client, tmpdir_path):
    email = _email()
    acct = await _account(client, email)
    await client.post("/consents", json={"purposes": ["core_service", "history_storage"]}, headers=_h(acct))
    await client.put("/me/profile", json={"blood_group": "B+"}, headers=_h(acct))
    await client.post("/me/medications", json={"name": "Amlodipine 5 mg"}, headers=_h(acct))

    g = await _guest(client)
    await client.put("/me/profile", json={"name": "Asha", "blood_group": "O+"}, headers=_h(g))
    await client.post("/me/medications", json={"name": "Metformin 500 mg"}, headers=_h(g))
    doc = (await client.post("/documents", files={"file": ("rx.png", _png(), "image/png")},
                             data={"kind": "prescription"}, headers=_h(g))).json()
    fam = (await client.post("/family", json={"name": "Maa", "relation": "parent"}, headers=_h(g))).json()
    async with SessionLocal() as db:  # a chat with a message, as the chat route stores it
        guser = await db.get(User, g["user_id"])
        await scope_to(db, guser.id)
        cs = ChatSession(user_id=guser.id)
        db.add(cs)
        await db.flush()
        db.add(Message(session_id=cs.id, role="user", lang="hi",
                       content_enc=Cipher(guser.dek_wrapped, guser.id).enc("pet dard")))
        # a message in the family member's chat written with the guest's own key (see services/patient_summary)
        await scope_to(db, fam["id"], guser.id)
        ms = ChatSession(user_id=fam["id"])
        db.add(ms)
        await db.flush()
        db.add(Message(session_id=ms.id, role="user", lang="hi",
                       content_enc=Cipher(guser.dek_wrapped, guser.id).enc("Maa ko bukhar")))
        await db.commit()

    ask = await client.post("/auth/login", json={"email": email, "password": PW}, headers=_h(g))
    assert ask.status_code == 409
    assert ask.json()["detail"]["code"] == "guest_records" and ask.json()["detail"]["records"] >= 3

    r = await client.post("/auth/login", json={"email": email, "password": PW, "guest_records": "merge"},
                          headers=_h(g))
    j = r.json()
    assert r.status_code == 200, r.text
    assert j["account"] == "merged" and j["user_id"] == acct["user_id"] and j["records_moved"] >= 4

    meds = sorted(m["name"] for m in (await client.get("/me/medications", headers=_h(j))).json())
    assert meds == ["Amlodipine 5 mg", "Metformin 500 mg"]
    prof = (await client.get("/me/profile", headers=_h(j))).json()
    assert prof["blood_group"] == "B+" and prof["name"] == "Asha"  # account's value kept, its empty name filled
    assert (await client.get(f"/documents/{doc['id']}/content", headers=_h(j))).status_code == 200
    assert not (tmpdir_path / "storage" / g["user_id"]).exists()
    family = (await client.get("/family", headers=_h(j))).json()
    assert any(m["id"] == fam["id"] and m["name"] == "Maa" for m in family)
    async with SessionLocal() as db:
        assert await db.get(User, g["user_id"]) is None
        auser = await db.get(User, acct["user_id"])
        await scope_to(db, auser.id)
        cs = (await db.scalars(select(ChatSession).where(ChatSession.user_id == auser.id))).one()
        m = (await db.scalars(select(Message).where(Message.session_id == cs.id))).one()
        assert Cipher(auser.dek_wrapped, auser.id).dec(m.content_enc) == "pet dard"
        await scope_to(db, fam["id"], auser.id)
        ms = (await db.scalars(select(ChatSession).where(ChatSession.user_id == fam["id"]))).one()
        mm = (await db.scalars(select(Message).where(Message.session_id == ms.id))).one()
        assert Cipher(auser.dek_wrapped, auser.id).dec(mm.content_enc) == "Maa ko bukhar"
    assert (await client.post("/auth/refresh", json={"refresh_token": g["refresh_token"]})).status_code == 401


async def test_leave_keeps_the_guest_apart(client):
    email = _email()
    acct = await _account(client, email)
    g = await _guest(client)
    await client.post("/me/medications", json={"name": "Metformin 500 mg"}, headers=_h(g))
    r = await client.post("/auth/login", json={"email": email, "password": PW, "guest_records": "leave"},
                          headers=_h(g))
    assert r.status_code == 200 and r.json()["user_id"] == acct["user_id"] and r.json()["records_moved"] == 0
    assert (await client.get("/me/medications", headers=_h(r.json()))).json() == []
    assert [m["name"] for m in (await client.get("/me/medications", headers=_h(g))).json()] == ["Metformin 500 mg"]


async def test_an_empty_guest_is_merged_without_asking(client):
    email = _email()
    acct = await _account(client, email)
    g = await _guest(client)
    r = await client.post("/auth/otp/verify", json={"email": email, "code": await _code(client, email),
                                                    "new_password": PW}, headers=_h(g))
    assert r.status_code == 200 and r.json()["user_id"] == acct["user_id"]
    async with SessionLocal() as db:
        assert await db.get(User, g["user_id"]) is None


async def test_wrong_code_does_not_merge_and_a_bad_token_is_refused(client):
    email = _email()
    await _account(client, email)
    g = await _guest(client)
    await _code(client, email)
    bad = await client.post("/auth/otp/verify", json={"email": email, "code": "000000", "guest_records": "merge",
                                                      "new_password": PW}, headers=_h(g))
    assert bad.status_code == 400
    async with SessionLocal() as db:
        assert (await db.get(User, g["user_id"])).is_guest
    assert (await client.post("/auth/otp/verify", json={"email": email, "code": "123456", "new_password": PW},
                              headers={"Authorization": "Bearer nonsense"})).status_code == 401


# ---------------------------------------------------------------- code emails and limits
async def test_hourly_cap_on_codes_per_email(client):
    email = _email()
    ident = lookup_hash(email)
    ttl = get_settings().otp_ttl_s
    async with SessionLocal() as db:  # five codes sent over the last hour, none in the last 30 seconds
        for i in range(get_settings().otp_per_hour):
            db.add(OtpChallenge(identifier_hash=ident, channel="email", code_hash="x",
                                expires_at=utcnow() + timedelta(seconds=ttl) - timedelta(minutes=10 * (i + 1))))
        await db.commit()
    r = await client.post("/auth/otp/request", json={"email": email})
    assert r.status_code == 429 and "hour" in r.json()["detail"]


def test_code_email_in_every_language():
    from app.security.otp_mail import TEMPLATES, code_email

    assert set(LANG_CODES) <= set(TEMPLATES)
    for lang in LANG_CODES:
        msg = code_email("a@example.org", "no-reply@example.org", "482913", lang, 5)
        body = msg.get_content()
        assert "482913" in body and "5" in body and msg["Subject"] and "482913" not in msg["Subject"]
        if lang != "en":
            assert "Your SushrutAI sign-in code is 482913" in body  # English line underneath
    assert code_email("a@example.org", "x@example.org", "1", "xx", 5)["Subject"] == TEMPLATES["en"][0]


def test_code_email_with_link_has_html_button():
    from app.security.otp_mail import code_email

    link = "https://sushrutai.xyz/welcome#acct=signup&email=a%40example.org&code=482913"
    msg = code_email("a@example.org", "no-reply@example.org", "482913", "hi", 5, link)
    plain = msg.get_body(("plain",)).get_content()
    html = msg.get_body(("html",)).get_content()
    assert "482913" in plain and link in plain
    assert "482913" in html and 'href="https://sushrutai.xyz/welcome#acct=signup&amp;email=a%40example.org' in html


async def test_code_link_uses_our_origin_only(client):
    email = f"link-{uuid.uuid4().hex[:8]}@example.org"
    allowed = get_settings().cors_origins.split(",")[0].strip()
    r = await client.post("/auth/otp/request", json={"email": email, "purpose": "reset"}, headers={"Origin": allowed})
    assert r.status_code == 200
    link = LINKS[email]
    assert link.startswith(f"{allowed}/welcome#acct=reset&email=") and link.endswith(f"&code={OUTBOX[email]}")
    other = f"evil-{uuid.uuid4().hex[:8]}@example.org"
    await client.post("/auth/otp/request", json={"email": other}, headers={"Origin": "https://evil.example"})
    assert "evil.example" not in (LINKS[other] or "")


def test_device_labels():
    from app.security.sessions import device_label

    assert device_label(None) is None
    assert device_label("okhttp/4.12.0") == "Android app"
    assert device_label("Mozilla/5.0 (Windows NT 10.0) AppleWebKit Chrome/131 Safari/537") == "Chrome on Windows"
    assert device_label("Mozilla/5.0 (Linux; Android 14) Chrome/131 Mobile Safari") == "Chrome on Android"


# ---------------------------------------------------------------- idle guests
async def test_prune_idle_guests_keeps_accounts_and_recent_guests(client):
    from app.security.accounts import prune_idle_guests

    old_guest, new_guest = await _guest(client), await _guest(client)
    fam = (await client.post("/family", json={"name": "Maa", "relation": "parent"}, headers=_h(old_guest))).json()
    acct = await _account(client, _email())
    async with SessionLocal() as db:
        for uid in (old_guest["user_id"], acct["user_id"]):
            u = await db.get(User, uid)
            u.last_seen_at = u.created_at = utcnow() - timedelta(days=120)
            u.last_login_at = None
        await db.commit()
        n = await prune_idle_guests(db, 90)
    assert n >= 1
    async with SessionLocal() as db:
        assert await db.get(User, old_guest["user_id"]) is None
        assert await db.get(User, fam["id"]) is None  # the family profile the guest made goes too
        assert await db.get(User, new_guest["user_id"]) is not None
        assert await db.get(User, acct["user_id"]) is not None


async def test_prune_is_off_by_default(client):
    from app.security.accounts import prune_idle_guests

    assert get_settings().guest_retention_days == 0
    async with SessionLocal() as db:
        assert await prune_idle_guests(db, 0) == 0


@pytest.mark.parametrize("lang", ["hi", "bn"])
async def test_code_request_accepts_the_app_language(client, lang):
    r = await client.post("/auth/otp/request", json={"email": _email(), "lang": lang})
    assert r.status_code == 200 and "dev_code" not in r.json()


# ---------------------------------------------------------------- passwords
async def test_wrong_password_and_unknown_email_get_the_same_answer(client):
    email = _email()
    await _account(client, email)
    wrong = await client.post("/auth/login", json={"email": email, "password": "not the password"})
    nobody = await client.post("/auth/login", json={"email": _email(), "password": "not the password"})
    assert wrong.status_code == nobody.status_code == 401
    assert wrong.json() == nobody.json() == {"detail": "Wrong email or password"}


async def test_sign_up_needs_a_usable_password(client):
    email = _email()
    code = await _code(client, email)
    short = await client.post("/auth/otp/verify", json={"email": email, "code": code, "new_password": "short"})
    assert short.status_code == 422
    missing = await client.post("/auth/otp/verify", json={"email": email, "code": code})
    assert missing.status_code == 422
    ok = await client.post("/auth/otp/verify", json={"email": email, "code": code, "new_password": PW})
    assert ok.status_code == 200 and ok.json()["account"] == "created" and ok.json()["password_changed"] is False
    acct = (await client.get("/auth/account", headers=_h(ok.json()))).json()
    assert acct["has_password"] is True


async def test_password_is_stored_hashed(client):
    email = _email()
    a = await _account(client, email)
    async with SessionLocal() as db:
        h = (await db.get(User, a["user_id"])).password_hash
    assert h.startswith("scrypt$") and PW not in h


async def test_reset_changes_the_password_and_signs_out_other_devices(client):
    email = _email()
    a = await _account(client, email)
    b = await _account(client, email)
    r = await client.post("/auth/otp/verify", json={"email": email, "code": await _code(client, email),
                                                    "new_password": "a brand new password"})
    j = r.json()
    assert r.status_code == 200 and j["user_id"] == a["user_id"] and j["password_changed"] is True
    for old in (a, b):
        assert (await client.post("/auth/refresh", json={"refresh_token": old["refresh_token"]})).status_code == 401
    assert (await client.post("/auth/login", json={"email": email, "password": PW})).status_code == 401
    ok = await client.post("/auth/login", json={"email": email, "password": "a brand new password"})
    assert ok.status_code == 200 and ok.json()["user_id"] == a["user_id"]


async def test_too_many_wrong_passwords_lock_the_email_until_a_reset(client):
    email = _email()
    await _account(client, email)
    for _ in range(get_settings().login_max_failures):
        assert (await client.post("/auth/login", json={"email": email, "password": "guess guess"})).status_code == 401
    locked = await client.post("/auth/login", json={"email": email, "password": PW})
    assert locked.status_code == 429
    # an email with no account locks the same way, so the lock shows nothing about who is registered
    nobody = _email()
    for _ in range(get_settings().login_max_failures):
        await client.post("/auth/login", json={"email": nobody, "password": "guess guess"})
    assert (await client.post("/auth/login", json={"email": nobody, "password": "guess guess"})).status_code == 429
    # resetting the password by email lifts the lock
    r = await client.post("/auth/otp/verify", json={"email": email, "code": await _code(client, email),
                                                    "new_password": PW})
    assert r.status_code == 200
    assert (await client.post("/auth/login", json={"email": email, "password": PW})).status_code == 200


async def test_code_is_not_sent_without_email_delivery_outside_dev(client, monkeypatch):
    from app.routers import auth

    class S:
        smtp_host = ""
        is_dev = False

    monkeypatch.setattr(auth, "get_settings", lambda: S())
    r = await client.post("/auth/otp/request", json={"email": _email()})
    assert r.status_code == 503


def test_password_hash_round_trip():
    from app.security import passwords

    h = passwords.hash_password("päss wörd 123")
    assert passwords.check_password("päss wörd 123", h)
    assert not passwords.check_password("päss wörd 124", h)
    assert not passwords.check_password("anything", None)
    assert not passwords.check_password("anything", "garbage")
    assert not passwords.needs_rehash(h)
    assert passwords.problem("1234567") and passwords.problem(" " * 9) and passwords.problem("x" * 129)
    assert passwords.problem("eight ch") is None
