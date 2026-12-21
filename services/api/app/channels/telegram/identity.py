"""Who a Telegram chat is: guest accounts, linking to an app account, /who, and the CurrentUser for a chat.

The Telegram user id is stored only as a keyed hash (HMAC with the master key). The chat id and the chat's small
state are encrypted with a channel key derived from the master key, so the worker can send reminders without
unwrapping every person's key."""
from __future__ import annotations

import hashlib
import hmac
import json
import secrets
from datetime import datetime, timedelta

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.channels.models import ChannelIdentity, ChannelLinkToken
from app.db import scope_to
from app.models import Consent, ConsentEvent, HouseholdMember, User
from app.models import _now as utcnow
from app.security.auth import CurrentUser, resolve_current_user
from app.security.consent import NOTICE_VERSION, active_purposes
from app.security.crypto import Cipher, _open, _seal, master_key, new_wrapped_dek

LINK_TTL = timedelta(minutes=10)


# ------------------------------------------------------------------ channel key
def _channel_key() -> bytes:
    return hmac.new(master_key(), b"sushrutai/channel/telegram/v1", hashlib.sha256).digest()


def seal(data: bytes, aad: str) -> bytes:
    return _seal(_channel_key(), data, aad.encode())


def unseal(blob: bytes, aad: str) -> bytes:
    return _open(_channel_key(), blob, aad.encode())


def seal_json(obj, aad: str) -> bytes:
    return seal(json.dumps(obj, ensure_ascii=False, default=str).encode(), aad)


def unseal_json(blob: bytes | None, aad: str, default=None):
    if not blob:
        return default
    return json.loads(unseal(blob, aad).decode())


def external_hash(tg_user_id: int | str) -> str:
    return hmac.new(master_key(), f"telegram:{tg_user_id}".encode(), hashlib.sha256).hexdigest()


def chat_id(ident: ChannelIdentity) -> int:
    return int(unseal(ident.chat_id_enc, f"chat:{ident.id}").decode())


def get_state(ident: ChannelIdentity) -> dict:
    try:
        return unseal_json(ident.state_enc, f"state:{ident.id}", {}) or {}
    except Exception:  # noqa: BLE001  (a key change or a corrupt row: start clean rather than fail the chat)
        return {}


def set_state(ident: ChannelIdentity, state: dict) -> None:
    ident.state_enc = seal_json(state, f"state:{ident.id}") if state else None


def update_state(ident: ChannelIdentity, **kw) -> dict:
    st = get_state(ident)
    for k, v in kw.items():
        if v is None:
            st.pop(k, None)
        else:
            st[k] = v
    set_state(ident, st)
    return st


# ------------------------------------------------------------------ identity
async def find(db: AsyncSession, tg_user_id: int | str) -> ChannelIdentity | None:
    return (await db.scalars(select(ChannelIdentity).where(
        ChannelIdentity.external_id_hash == external_hash(tg_user_id)))).first()


async def new_guest(db: AsyncSession, lang: str = "en") -> User:
    u = User(dek_wrapped=new_wrapped_dek(), is_guest=True, preferred_lang=lang)
    db.add(u)
    await db.flush()
    return u


async def get_or_create(db: AsyncSession, tg_user_id: int | str, tg_chat_id: int | str,
                        lang_hint: str | None = None) -> tuple[ChannelIdentity, bool]:
    """The chat's identity row, made on first contact with a guest account of its own (as /auth/guest makes)."""
    ident = await find(db, tg_user_id)
    if ident is not None:
        ident.last_seen_at = utcnow()
        return ident, False
    guest = await new_guest(db, lang_hint or "en")
    ident = ChannelIdentity(channel="telegram", external_id_hash=external_hash(tg_user_id), user_id=guest.id,
                            chat_id_enc=b"")
    db.add(ident)
    await db.flush()
    ident.chat_id_enc = seal(str(tg_chat_id).encode(), f"chat:{ident.id}")
    return ident, True


async def current(db: AsyncSession, ident: ChannelIdentity) -> CurrentUser:
    """The person this chat acts for, built exactly as the app's routes build it (cipher, row scope, profile)."""
    from fastapi import HTTPException

    try:
        cu = await resolve_current_user(ident.user_id, db, x_profile_id=ident.profile_id)
    except HTTPException:
        ident.profile_id = None  # the family profile was removed in the app
        cu = await resolve_current_user(ident.user_id, db)
    u = cu.account or cu.user
    u.last_seen_at = utcnow()
    return cu


async def profile_name(db: AsyncSession, cu: CurrentUser) -> str | None:
    """The family member's name when a profile other than the account holder is active."""
    if not cu.is_member:
        return None
    link = (await db.scalars(select(HouseholdMember).where(HouseholdMember.user_id == cu.account_id,
                                                           HouseholdMember.member_id == cu.id))).first()
    return cu.account_cipher.dec(link.name_enc) if link and link.name_enc else None


async def members(db: AsyncSession, account_id: str) -> list[tuple[str, str]]:
    acct = await db.get(User, account_id)
    if acct is None:
        return []
    c = Cipher(acct.dek_wrapped, acct.id)
    rows = await db.scalars(select(HouseholdMember).where(HouseholdMember.user_id == account_id))
    return [(r.member_id, c.dec(r.name_enc) if r.name_enc else "?") for r in rows]


# ------------------------------------------------------------------ consents (same rows as POST/DELETE /consents)
async def grant(db: AsyncSession, account_id: str, purposes: list[str]) -> None:
    active = await active_purposes(db, account_id)
    for p in purposes:
        if p not in active:
            db.add(Consent(user_id=account_id, purpose=p, notice_version=NOTICE_VERSION))
            db.add(ConsentEvent(user_id=account_id, purpose=p, event="granted", notice_version=NOTICE_VERSION))


async def withdraw(db: AsyncSession, account_id: str, purpose: str) -> None:
    now = utcnow()
    for c in await db.scalars(select(Consent).where(Consent.user_id == account_id, Consent.purpose == purpose,
                                                    Consent.withdrawn_at.is_(None))):
        c.withdrawn_at = now
        db.add(ConsentEvent(user_id=account_id, purpose=purpose, event="withdrawn", notice_version=c.notice_version))


# ------------------------------------------------------------------ linking
def token_hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


async def new_link_token(db: AsyncSession, account_id: str) -> str:
    token = secrets.token_urlsafe(32)  # 43 characters, A-Z a-z 0-9 _ -: fits Telegram's 64-character start parameter
    db.add(ChannelLinkToken(token_hash=token_hash(token), account_id=account_id, expires_at=utcnow() + LINK_TTL))
    return token


async def check_link_token(db: AsyncSession, token: str) -> ChannelLinkToken | None:
    row = await db.get(ChannelLinkToken, token_hash(token))
    if row is None or row.used_at is not None or row.expires_at < utcnow():
        return None
    return row


def mask_email(email: str | None) -> str:
    if not email or "@" not in email:
        return "…"
    name, dom = email.split("@", 1)
    return (name[:1] + "…" + (name[-1:] if len(name) > 2 else "")) + "@" + dom


async def account_email(db: AsyncSession, account_id: str) -> str:
    u = await db.get(User, account_id)
    if u is None or not u.email_enc:
        return "…"
    return mask_email(Cipher(u.dek_wrapped, u.id).dec(u.email_enc))


async def link(db: AsyncSession, ident: ChannelIdentity, token_row: ChannelLinkToken, move: bool) -> list[ChannelIdentity]:
    """Join this chat to the account. `move`: bring the chat's guest records into the account (guest merge).
    Returns other chats that were linked to the account and are now unlinked (one chat per account)."""
    from app.security import accounts

    account = await db.get(User, token_row.account_id)
    old_user = await db.get(User, ident.user_id)
    replaced = list(await db.scalars(select(ChannelIdentity).where(ChannelIdentity.user_id == account.id,
                                                                    ChannelIdentity.id != ident.id)))
    for other in replaced:  # each gets a fresh guest of its own
        g = await new_guest(db, other.lang or "en")
        other.user_id, other.profile_id, other.linked_at, other.reminders_on = g.id, None, None, False
    token_row.used_at = utcnow()
    ident.user_id, ident.profile_id, ident.linked_at = account.id, None, utcnow()
    await db.flush()  # the identity points at the account before the guest row is removed
    if old_user is not None and old_user.is_guest and old_user.id != account.id and move:
        await accounts.merge_guest_into(db, old_user, account)  # the bot keeps no files, so none to remove
    elif old_user is not None and old_user.is_guest and old_user.id != account.id:
        # "Erase them": the guest is no longer reachable from any chat, so its records go now
        from app.routers.profile import erase_user
        await scope_to(db, old_user.id)
        await erase_user(db, old_user.id, "telegram_link")
    await scope_to(db, account.id)
    return replaced


async def unlink(db: AsyncSession, ident: ChannelIdentity) -> None:
    """Back to a fresh guest of its own; the account and its records stay as they are."""
    g = await new_guest(db, ident.lang or "en")
    ident.user_id, ident.profile_id, ident.linked_at, ident.reminders_on = g.id, None, None, False
    set_state(ident, {})


def is_linked(ident: ChannelIdentity) -> bool:
    return ident.linked_at is not None


def expired(at: str | None, hours: float = 24) -> bool:
    if not at:
        return True
    try:
        return datetime.fromisoformat(at) < utcnow() - timedelta(hours=hours)
    except ValueError:
        return True
