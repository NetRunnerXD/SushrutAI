"""What the patient has already said earlier in THIS consultation.

In "This chat" mode nothing is written to the long-term record, so per-turn clinical routing would otherwise
forget earlier symptoms ("cough with wheezing" → "it's actually one month") and both downgrade the doctor and
re-ask answered questions. Routing, test selection and the interview read this context; fact persistence
still uses only the current turn, so nothing is recorded twice.
"""
from __future__ import annotations

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Message
from app.security.auth import CurrentUser


async def prior_patient_text(
    db: AsyncSession,
    cu: CurrentUser,
    session_id: str | None,
    *,
    current: str = "",
    limit: int = 6,
    max_chars: int = 1500,
) -> str:
    """The patient's earlier messages in this chat session, oldest first, excluding the current one."""
    if not session_id:
        return ""
    rows = list(await db.scalars(
        select(Message)
        .where(Message.session_id == session_id, Message.role == "user")
        .order_by(Message.created_at.desc())
        .limit(limit + 1)
    ))
    cur = " ".join((current or "").lower().split())
    texts: list[str] = []
    for m in reversed(rows):
        try:
            t = cu.cipher.dec(m.content_enc)
        except Exception:  # noqa: BLE001 — an unreadable row must not break the turn
            continue
        t = (t or "").strip()
        if not t or " ".join(t.lower().split()) == cur:
            continue
        texts.append(t)
    out = "\n".join(texts[-limit:])
    return out[-max_chars:]


def with_context(prior: str, current: str) -> str:
    return f"{prior}\n{current}".strip() if prior else current
