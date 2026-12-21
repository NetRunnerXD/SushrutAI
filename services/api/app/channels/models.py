"""Tables for messaging channels. Registered with the other tables by app.db.init_db."""
from __future__ import annotations

from datetime import date, datetime

from sqlalchemy import JSON, Boolean, Date, DateTime, ForeignKey, Integer, LargeBinary, String
from sqlalchemy.orm import Mapped, mapped_column

from app.db import Base
from app.models import _now, _uuid


class ChannelIdentity(Base):
    """Who a Telegram chat belongs to. The Telegram user id is stored only as a keyed hash; the chat id and the
    chat's small state (current consultation, a pending question) are encrypted with the channel key."""

    __tablename__ = "channel_identity"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    channel: Mapped[str] = mapped_column(String(16), default="telegram")
    external_id_hash: Mapped[str] = mapped_column(String(64), unique=True)
    chat_id_enc: Mapped[bytes] = mapped_column(LargeBinary)
    user_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    profile_id: Mapped[str | None] = mapped_column(String(36))  # a family member the account manages (/who)
    lang: Mapped[str | None] = mapped_column(String(8))
    adult: Mapped[bool | None] = mapped_column(Boolean)  # answer to "Are you 18 or older?"
    reminders_on: Mapped[bool] = mapped_column(Boolean, default=False)
    reminder_times: Mapped[dict | None] = mapped_column(JSON)  # {"morning": "08:00", ...}
    state_enc: Mapped[bytes | None] = mapped_column(LargeBinary)
    linked_at: Mapped[datetime | None] = mapped_column(DateTime)
    status: Mapped[str] = mapped_column(String(12), default="active")  # active | stopped
    created_at: Mapped[datetime] = mapped_column(DateTime, default=_now)
    last_seen_at: Mapped[datetime] = mapped_column(DateTime, default=_now)


class ChannelLinkToken(Base):
    """One-time deep-link tokens (only the hash is kept) that join a Telegram chat to an app account."""

    __tablename__ = "channel_link_token"
    token_hash: Mapped[str] = mapped_column(String(64), primary_key=True)
    account_id: Mapped[str] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), index=True)
    expires_at: Mapped[datetime] = mapped_column(DateTime)
    used_at: Mapped[datetime | None] = mapped_column(DateTime)


class ChannelJob(Base):
    """Durable queue: incoming updates (deleted once answered), reminders, and readouts waiting for Save
    (extracted data only, never the file; deleted after 24 hours)."""

    __tablename__ = "channel_job"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    update_id: Mapped[int | None] = mapped_column(Integer, unique=True)
    kind: Mapped[str] = mapped_column(String(16))  # update | reminder | refill | readout
    identity_id: Mapped[str | None] = mapped_column(ForeignKey("channel_identity.id", ondelete="CASCADE"), index=True)
    chat_key: Mapped[str | None] = mapped_column(String(64))  # keeps one chat's jobs in order
    payload_enc: Mapped[bytes | None] = mapped_column(LargeBinary)
    status: Mapped[str] = mapped_column(String(12), default="pending")  # pending | running | held | failed
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=_now)
    run_after: Mapped[datetime] = mapped_column(DateTime, default=_now)
    expires_at: Mapped[datetime | None] = mapped_column(DateTime)


class ChannelAwake(Base):
    """Minutes the server was awake each month (free plan: 750 hours a month shared by the API and the relay)."""

    __tablename__ = "channel_awake"
    month: Mapped[str] = mapped_column(String(7), primary_key=True)  # YYYY-MM
    minutes: Mapped[int] = mapped_column(Integer, default=0)
    warned: Mapped[bool] = mapped_column(Boolean, default=False)


class ChannelSent(Base):
    """Reminder sends already made (identity, day, time, profile): a repeated tick sends nothing twice."""

    __tablename__ = "channel_sent"
    key: Mapped[str] = mapped_column(String(120), primary_key=True)
    day: Mapped[date] = mapped_column(Date, index=True)
