"""What the scheduler tick does. A sleeping free server cannot run a reminder loop, so cron-job.org calls
POST /channels/telegram/tick at the bot's fixed reminder times (3 minutes early to wake the server, then on the
minute). Each tick queues the reminders that are due; a repeated tick sends nothing twice."""
from __future__ import annotations

import logging
from datetime import datetime, timedelta

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.channels.models import ChannelIdentity, ChannelJob, ChannelSent
from app.channels.telegram import identity as idn
from app.channels.telegram.handlers import _mins, slot_times
from app.clock import TZ, local_now
from app.db import scope_to
from app.models import _now as utcnow
from app.models import _uuid

log = logging.getLogger("sushrut.telegram.tick")

CATCH_UP = timedelta(hours=2)  # a missed tick is caught up this long; older reminders are dropped, never sent late at night
LATE_AFTER = timedelta(minutes=10)


def _at(day, hhmm: str) -> datetime:
    return datetime(day.year, day.month, day.day, _mins(hhmm) // 60, _mins(hhmm) % 60, tzinfo=TZ)


async def _sent(db: AsyncSession, key: str) -> bool:
    return await db.get(ChannelSent, key) is not None


async def run_tick(db: AsyncSession, now: datetime | None = None) -> dict:
    """Queue due reminders and refill alerts. Returns counts (logged by the router; no names or ids)."""
    from app.routers import records, today
    from app.security.auth import resolve_current_user
    from app.security.settings import get_settings_row

    now = now or local_now()
    day = now.date()
    stamp = day.strftime("%Y%m%d")
    # housekeeping: unsaved readouts after 24 hours, and old send marks
    await db.execute(delete(ChannelJob).where(ChannelJob.kind == "readout", ChannelJob.expires_at < utcnow()))
    await db.execute(delete(ChannelSent).where(ChannelSent.day < day - timedelta(days=2)))
    await db.commit()

    queued = refills = 0
    idents = list(await db.scalars(select(ChannelIdentity).where(ChannelIdentity.reminders_on.is_(True),
                                                                 ChannelIdentity.status == "active")))
    for ident in idents:
        try:
            await scope_to(db, ident.user_id)
            srow = await get_settings_row(db, ident.user_id)
            times = slot_times(ident, srow.reminder_times)
            people: list[tuple[str | None, str | None]] = [(None, None)]  # (profile id, name) ; None = account holder
            for mid, name in await idn.members(db, ident.user_id):
                people.append((mid, name))
            state = idn.get_state(ident)
            snoozed = state.get("snooze") or []
            keep_snooze = []
            for pid, name in people:
                cu = await resolve_current_user(ident.user_id, db, x_profile_id=pid)
                data = await records.doses(day=day, cu=cu, db=db)
                by_slot: dict[str, list[dict]] = {}
                for it in data.get("items") or []:
                    if it["slot"] in times and not it.get("status"):
                        by_slot.setdefault(it["slot"], []).append({"medication_id": it["medication_id"], "name": it["name"]})
                for slot, items in by_slot.items():
                    due = _at(day, times[slot])
                    key = f"{ident.id}|{stamp}|{slot}|{pid or '-'}"
                    if now < due or now - due > CATCH_UP or await _sent(db, key):
                        continue
                    await _queue(db, ident, {"slot": slot, "day": stamp, "items": items, "name": name,
                                             "late": now - due > LATE_AFTER, "profile_id": pid})
                    db.add(ChannelSent(key=key, day=day))
                    queued += 1
                # snoozes (account holder's chat; Snooze is per slot and day) ride this tick
                for sn in snoozed:
                    if sn.get("day") != stamp or sn.get("slot") not in by_slot:
                        continue
                    if utcnow() >= datetime.fromisoformat(sn["after"]):
                        key = f"{ident.id}|{stamp}|{sn['slot']}|{pid or '-'}|z|{sn['after']}"
                        if not await _sent(db, key):
                            await _queue(db, ident, {"slot": sn["slot"], "day": stamp, "items": by_slot[sn["slot"]],
                                                     "name": name, "late": False, "profile_id": pid})
                            db.add(ChannelSent(key=key, day=day))
                            queued += 1
                    elif pid is None:
                        keep_snooze.append(sn)
                # refill alerts once a day, with the first tick after the morning time
                rkey = f"{ident.id}|{stamp}|refill|{pid or '-'}"
                if now >= _at(day, times["morning"]) and not await _sent(db, rkey):
                    rows = await today.refills(days=3, cu=cu, db=db)
                    db.add(ChannelSent(key=rkey, day=day))
                    if rows:
                        await _queue(db, ident, {"rows": rows, "name": name}, kind="refill")
                        refills += 1
            idn.update_state(ident, snooze=keep_snooze or None)
            await db.commit()
        except Exception:  # noqa: BLE001  (one person's error must not stop everyone's reminders)
            await db.rollback()
            log.exception("tick failed for one chat")
    return {"chats": len(idents), "reminders": queued, "refills": refills}


async def _queue(db: AsyncSession, ident: ChannelIdentity, payload: dict, kind: str = "reminder") -> None:
    jid = _uuid()
    db.add(ChannelJob(id=jid, kind=kind, identity_id=ident.id, chat_key=ident.external_id_hash, status="pending",
                      payload_enc=idn.seal_json(payload, f"job:{jid}")))
