"""HTTP side of the Telegram channel.

POST /channels/telegram/webhook     Telegram -> us. Checks the secret header, stores the update, answers at once.
POST /channels/telegram/tick        cron-job.org -> us at reminder times. Checks X-Tick-Secret, queues reminders.
POST /channels/telegram/link-token  the app -> a one-time https://t.me/<bot>?start=<token> link (10 minutes).
GET  /channels/telegram/link        the app: is a Telegram chat linked to this account?
DELETE /channels/telegram/link      the app: disconnect it.
"""
from __future__ import annotations

import hmac
import logging

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from app.channels.models import ChannelIdentity, ChannelJob
from app.channels.telegram import identity as idn
from app.config import get_settings
from app.db import get_db
from app.models import _uuid
from app.security.auth import CurrentUser, current_user

def _enabled() -> None:
    """With no TELEGRAM_BOT_TOKEN the channel is off: every route answers 404, as if it did not exist."""
    if not get_settings().telegram_bot_token:
        raise HTTPException(404, "Not Found")


router = APIRouter(prefix="/channels/telegram", tags=["telegram"], dependencies=[Depends(_enabled)])
log = logging.getLogger("sushrut.telegram")


def _same(a: str | None, b: str) -> bool:
    return bool(a) and bool(b) and hmac.compare_digest(a.encode(), b.encode())


def _signal() -> None:
    from app.channels.telegram import worker
    if worker.WORKER is not None:
        worker.WORKER.signal()


@router.post("/webhook")
async def webhook(request: Request, db: AsyncSession = Depends(get_db),
                  x_telegram_bot_api_secret_token: str | None = Header(None)):
    if not _same(x_telegram_bot_api_secret_token, get_settings().telegram_webhook_secret):
        raise HTTPException(403, "Forbidden")
    try:
        upd = await request.json()
    except ValueError:
        return {"ok": True}  # nothing to do with a body that is not JSON; a 200 stops Telegram resending it
    if not isinstance(upd, dict) or not isinstance(upd.get("update_id"), int):
        return {"ok": True}
    src = upd.get("message") or upd.get("edited_message") or upd.get("callback_query") or upd.get("my_chat_member") or {}
    who = (src.get("from") or {}).get("id")
    jid = _uuid()
    db.add(ChannelJob(id=jid, kind="update", update_id=upd["update_id"],
                      chat_key=idn.external_hash(who) if who else None,
                      payload_enc=idn.seal_json(upd, f"job:{jid}"), status="pending"))
    try:
        await db.commit()
    except IntegrityError:  # Telegram resent an update we already have
        await db.rollback()
        return {"ok": True}
    _signal()
    return {"ok": True}


@router.post("/tick")
async def tick(db: AsyncSession = Depends(get_db), x_tick_secret: str | None = Header(None)):
    s = get_settings()
    if not _same(x_tick_secret, s.telegram_tick_secret):
        raise HTTPException(403, "Forbidden")
    from app.channels.telegram import awake, reminders

    out = await reminders.run_tick(db)
    out["awake_minutes_this_month"] = await awake.flush(db, notify=_notify_admin)
    try:
        from app.channels.telegram.client import Bot
        info = await Bot(timeout=10).get_webhook_info()
        out["telegram_pending"] = info.get("pending_update_count")
        if info.get("last_error_message"):
            log.warning("Telegram webhook last error: %s", info["last_error_message"][:200])
    except Exception:  # noqa: BLE001  (information only)
        pass
    log.info("tick: %s", out)
    _signal()
    return out


async def _notify_admin(text: str) -> None:
    chat = get_settings().telegram_admin_chat_id
    if chat:
        from app.channels.telegram.client import Bot
        await Bot().send_message(chat, text, parse_mode=None)


@router.post("/link-token")
async def link_token(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    name = get_settings().telegram_bot_username.lstrip("@")
    if not name:
        raise HTTPException(503, "The Telegram bot is not set up on this server")
    token = await idn.new_link_token(db, cu.account_id)
    await db.commit()
    return {"url": f"https://t.me/{name}?start={token}", "expires_in": int(idn.LINK_TTL.total_seconds())}


@router.get("/link")
async def link_status(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    row = (await db.scalars(select(ChannelIdentity).where(ChannelIdentity.user_id == cu.account_id,
                                                          ChannelIdentity.linked_at.is_not(None)))).first()
    return {"available": bool(get_settings().telegram_bot_username), "linked": row is not None,
            "linked_at": row.linked_at if row else None, "reminders_on": bool(row and row.reminders_on)}


@router.delete("/link")
async def unlink(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    from app.channels.telegram.client import Bot, TelegramError
    from app.channels.telegram.texts import t

    rows = list(await db.scalars(select(ChannelIdentity).where(ChannelIdentity.user_id == cu.account_id,
                                                               ChannelIdentity.linked_at.is_not(None))))
    for row in rows:
        lang = row.lang or "en"
        chat = idn.chat_id(row)
        await idn.unlink(db, row)
        await db.commit()
        try:
            await Bot().send_message(chat, t("stopped", lang))
        except TelegramError:
            pass
    await db.commit()
    return {"linked": False}
