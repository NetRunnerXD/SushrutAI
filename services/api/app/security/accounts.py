"""Turning a guest into an account, and tidying up guests nobody comes back to.

Every health field is encrypted with its owner's own key, and the owner's id is bound into each ciphertext. So:

- `claim_guest`: a guest who signs up with a new email keeps their user id and key. The guest row simply gains the
  email, and nothing is copied or re-encrypted.
- `merge_guest_into`: a guest who signs in to an email that already has an account brings their records across.
  Each row is decrypted with the guest's key, encrypted again with the account's key and given the account's id, in
  one transaction, and the guest is then deleted. Rows are read and deleted under the guest's row-level scope and
  written under the account's, so this works with Postgres row-level security enforced.
- `prune_idle_guests`: erases guest accounts idle for longer than GUEST_RETENTION_DAYS (off by default).
"""
from __future__ import annotations

import logging
import shutil
from dataclasses import dataclass, field
from datetime import timedelta
from pathlib import Path

from cryptography.exceptions import InvalidTag
from sqlalchemy import LargeBinary, UniqueConstraint, delete, func, insert, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import Base, scope_to
from app.models import AuditLog, ChatSession, HouseholdMember, Message, User, _now as utcnow
from app.security.crypto import Cipher

log = logging.getLogger("sushrut.accounts")

# Tables with a user_id that are not part of a person's record, or are handled by hand.
_NOT_MOVED = {"login_sessions", "otp_challenges", "channel_identity"}  # the bot repoints its own row


def user_tables():
    """Every table holding a person's rows, parents before children."""
    return [t for t in Base.metadata.sorted_tables if "user_id" in t.c and t.name not in _NOT_MOVED]


def _blob_cols(t) -> list[str]:
    return [c.name for c in t.c if isinstance(c.type, LargeBinary)]


def _unique_keys(t) -> list[tuple[str, ...]]:
    """Unique column sets that include user_id (a merge must not create a second row for the same key)."""
    keys = [tuple(c.name for c in u.columns) for u in t.constraints
            if isinstance(u, UniqueConstraint) and "user_id" in {c.name for c in u.columns}]
    pk = tuple(c.name for c in t.primary_key)
    if pk == ("user_id",):
        keys.append(pk)
    return keys


async def records_count(db: AsyncSession, user: User) -> int:
    """How many health rows a user has (settings and consents do not count)."""
    await scope_to(db, user.id)
    n = 0
    for t in user_tables():
        if t.name in ("user_settings", "consents", "consent_events", "data_requests", "audit_events"):
            continue
        n += await db.scalar(select(func.count()).select_from(t).where(t.c.user_id == user.id)) or 0
    return n


def claim_guest(guest: User, email_hash: str, email: str) -> None:
    """The guest becomes an email account in place: same id, same key, same records. The caller commits."""
    now = utcnow()
    guest.is_guest = False
    guest.email_hash = email_hash
    guest.email_enc = Cipher(guest.dek_wrapped, guest.id).enc(email)
    guest.email_verified_at = now
    guest.last_login_at = now


@dataclass
class MergeResult:
    moved: dict[str, int] = field(default_factory=dict)
    kept_from_account: dict[str, int] = field(default_factory=dict)
    old_files: list[Path] = field(default_factory=list)

    @property
    def total(self) -> int:
        return sum(self.moved.values())

    def remove_old_files(self) -> None:
        """Call after the commit: the guest's files have been written again under the account."""
        for p in self.old_files:
            shutil.rmtree(p, ignore_errors=True)


def _rekey(src: Cipher, dst: Cipher, blob: bytes | None) -> bytes | None:
    return None if blob is None else dst.enc_bytes(src.dec_bytes(blob))


async def merge_guest_into(db: AsyncSession, guest: User, target: User) -> MergeResult:
    """Move every record of `guest` into `target`, re-encrypted with the target's key, and delete the guest.

    Where both have a row for the same unique key (one profile per person, one check-in per day), the account's row
    stays and only its empty fields are filled from the guest's. Consents the account already has stay as they are.
    One transaction: the caller commits, then calls `remove_old_files()`. On any error, roll back and nothing moved.
    """
    if guest.id == target.id or not guest.is_guest:
        raise ValueError("only a guest can be merged into another account")
    src, dst = Cipher(guest.dek_wrapped, guest.id), Cipher(target.dek_wrapped, target.id)
    storage = get_settings().storage_dir
    res = MergeResult()
    tables = user_tables()

    # 1. read the guest's rows (and the messages of their chats, which carry no user_id) under the guest's scope
    await scope_to(db, guest.id)
    rows: dict[str, list[dict]] = {}
    for t in tables:
        rows[t.name] = [dict(r._mapping) for r in await db.execute(select(t).where(t.c.user_id == guest.id))]
    session_ids = [r["id"] for r in rows.get(ChatSession.__tablename__, [])]
    msgs = [dict(r._mapping) for r in await db.execute(
        select(Message.__table__).where(Message.__table__.c.session_id.in_(session_ids)))] if session_ids else []

    # 2. what the account already has, under the account's scope
    await scope_to(db, target.id)
    existing: dict[str, dict[tuple, dict]] = {}
    for t in tables:
        keys = _unique_keys(t)
        if not keys and t.name != "consents":
            continue
        have = [dict(r._mapping) for r in await db.execute(select(t).where(t.c.user_id == target.id))]
        idx: dict[tuple, dict] = {}
        for row in have:
            for k in keys:
                idx[(k, tuple(target.id if c == "user_id" else row[c] for c in k))] = row
            if t.name == "consents":
                idx[("purpose", row["purpose"])] = row
        existing[t.name] = idx

    # 3. rewrite each guest row for the account
    inserts: dict[str, list[dict]] = {}
    fills: list[tuple] = []  # (table, account row, {col: value})
    for t in tables:
        blobs, keys, idx = _blob_cols(t), _unique_keys(t), existing.get(t.name, {})
        for row in rows[t.name]:
            new = dict(row, user_id=target.id)
            for c in blobs:
                new[c] = _rekey(src, dst, row[c])
            if t.name == "documents" and row.get("object_key"):
                new["object_key"] = _move_file(storage, row["object_key"], target.id, src, dst)
            clash = next((idx[(k, tuple(new[c] for c in k))] for k in keys if (k, tuple(new[c] for c in k)) in idx), None)
            if t.name == "consents" and ("purpose", row["purpose"]) in idx:
                clash = idx[("purpose", row["purpose"])]
            if clash is not None:
                gaps = {c: new[c] for c in new if c not in ("user_id", *[c.name for c in t.primary_key])
                        and clash.get(c) is None and new[c] is not None} if t.name != "consents" else {}
                if gaps:
                    fills.append((t, clash, gaps))
                res.kept_from_account[t.name] = res.kept_from_account.get(t.name, 0) + 1
                continue
            inserts.setdefault(t.name, []).append(new)
    for m in msgs:
        for c in _blob_cols(Message.__table__):
            m[c] = _rekey(src, dst, m[c])

    # 4. delete the guest's rows (children first) under the guest's scope
    await scope_to(db, guest.id)
    if session_ids:
        await db.execute(delete(Message.__table__).where(Message.__table__.c.session_id.in_(session_ids)))
    for t in reversed(tables):
        if rows[t.name]:
            await db.execute(delete(t).where(t.c.user_id == guest.id))

    # 5. write them for the account (parents first) under the account's scope
    await scope_to(db, target.id)
    for t in tables:
        if inserts.get(t.name):
            await db.execute(insert(t), inserts[t.name])
            res.moved[t.name] = len(inserts[t.name])
    if msgs:
        await db.execute(insert(Message.__table__), msgs)
        res.moved["messages"] = len(msgs)
    for t, acct_row, gaps in fills:
        pk = [c.name for c in t.primary_key]
        await db.execute(update(t).where(*[t.c[c] == acct_row[c] for c in pk]).values(**gaps))

    # 6. family members came across with household_members; their own rows keep their own keys, but text the guest
    #    wrote into a member's chat with the guest's key (see patient_summary) must be re-keyed too
    for link in inserts.get(HouseholdMember.__tablename__, []):
        await _rekey_member(db, link["member_id"], target.id, src, dst)

    await scope_to(db, target.id)
    await db.execute(delete(User).where(User.id == guest.id))
    db.add(AuditLog(actor=target.id, action="merge_guest", resource="user", resource_id=target.id))
    res.old_files.append(storage / guest.id)
    return res


def _move_file(storage: Path, key: str, target_id: str, src: Cipher, dst: Cipher) -> str:
    """Re-encrypt one stored upload under the account. The old copy is removed after the commit."""
    old = storage / key
    new_key = f"{target_id}/{Path(key).name}"
    if old.exists():
        new = storage / new_key
        new.parent.mkdir(parents=True, exist_ok=True)
        new.write_bytes(dst.enc_bytes(src.dec_bytes(old.read_bytes())))
    return new_key


async def _rekey_member(db: AsyncSession, member_id: str, account_id: str, src: Cipher, dst: Cipher) -> None:
    await scope_to(db, member_id, account_id)
    sessions = list(await db.scalars(select(ChatSession.id).where(ChatSession.user_id == member_id)))
    if sessions:
        mt = Message.__table__
        for row in await db.execute(select(mt.c.id, mt.c.content_enc).where(mt.c.session_id.in_(sessions))):
            if row.content_enc is None:
                continue
            try:
                plain = src.dec_bytes(row.content_enc)
            except InvalidTag:
                continue  # encrypted with the member's own key: unaffected
            await db.execute(update(mt).where(mt.c.id == row.id).values(content_enc=dst.enc_bytes(plain)))


async def prune_idle_guests(db: AsyncSession, idle_days: int, limit: int = 200) -> int:
    """Erase guest accounts (and the family profiles they made) not seen for `idle_days`. Email accounts are never
    touched. Returns how many guests were erased. Commits per guest so one failure doesn't stop the rest."""
    if idle_days <= 0:
        return 0
    from app.routers.profile import erase_user

    cutoff = utcnow() - timedelta(days=idle_days)
    seen = func.coalesce(User.last_seen_at, User.last_login_at, User.created_at)
    member_ids = select(HouseholdMember.member_id)
    stale = list(await db.scalars(select(User.id).where(
        User.is_guest.is_(True), User.email_hash.is_(None), User.phone_hash.is_(None), seen < cutoff,
        User.id.not_in(member_ids)).limit(limit)))
    done = 0
    for uid in stale:
        try:
            await scope_to(db, uid)
            members = list(await db.scalars(select(HouseholdMember.member_id).where(HouseholdMember.user_id == uid)))
            for mid in members:
                await scope_to(db, mid, uid)
                await erase_user(db, mid, "retention")
            await scope_to(db, uid)
            await erase_user(db, uid, "retention")
            await db.commit()
            done += 1
        except Exception:  # noqa: BLE001
            await db.rollback()
            log.exception("could not erase idle guest %s", uid)
    if done:
        log.info("erased %d guest accounts idle for over %d days", done, idle_days)
    return done


async def prune_loop(stop) -> None:  # noqa: ANN001
    """Daily idle-guest clean-up while the API runs (only when GUEST_RETENTION_DAYS > 0)."""
    import asyncio

    from app.db import SessionLocal

    days = get_settings().guest_retention_days
    if days <= 0:
        return
    while not stop.is_set():
        try:
            async with SessionLocal() as db:
                await prune_idle_guests(db, days)
        except Exception:  # noqa: BLE001
            log.exception("idle-guest clean-up failed")
        try:
            await asyncio.wait_for(stop.wait(), timeout=24 * 3600)
        except asyncio.TimeoutError:
            pass

