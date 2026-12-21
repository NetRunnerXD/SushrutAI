"""Drains the job table in the background: incoming updates, reminders and refill alerts.

The webhook only stores an update and returns, so slow models never make Telegram resend. The worker starts with
the server, answers everything that waited while it slept (oldest first), then waits for the webhook or the tick to
signal new work: there is no loop that queries the database every minute (Neon's free plan counts compute time).
One chat's jobs run one at a time, in order; up to CONCURRENCY chats run at once."""
from __future__ import annotations

import asyncio
import logging
from datetime import timedelta

from sqlalchemy import select, update

from app.channels.models import ChannelIdentity, ChannelJob
from app.channels.telegram import identity as idn
from app.channels.telegram.client import Bot, TelegramError
from app.models import _now as utcnow

log = logging.getLogger("sushrut.telegram.worker")

CONCURRENCY = 4
MAX_ATTEMPTS = 3


class Worker:
    def __init__(self, bot: Bot | None = None, session_factory=None):  # noqa: ANN001
        from app.db import SessionLocal

        self.bot = bot or Bot()
        self.sessions = session_factory or SessionLocal
        self.wake = asyncio.Event()
        self.busy: dict[str, asyncio.Task] = {}
        self.sem = asyncio.Semaphore(CONCURRENCY)
        self._task: asyncio.Task | None = None
        self._stop = asyncio.Event()

    def signal(self) -> None:
        self.wake.set()

    def start(self) -> None:
        self._task = asyncio.create_task(self._run())

    async def stop(self) -> None:
        self._stop.set()
        self.wake.set()
        if self._task:
            self._task.cancel()
        for t in list(self.busy.values()):
            t.cancel()

    async def _run(self) -> None:
        async with self.sessions() as db:  # jobs left "running" by a server that stopped mid-job run again
            await db.execute(update(ChannelJob).where(ChannelJob.status == "running").values(status="pending"))
            await db.commit()
        while not self._stop.is_set():
            self.wake.clear()
            try:
                await self.drain()
            except Exception:  # noqa: BLE001
                log.exception("worker drain failed")
            await self.wake.wait()

    async def drain(self) -> int:
        """Start every runnable job whose chat is free. Returns how many were started."""
        started = 0
        async with self.sessions() as db:
            jobs = list(await db.scalars(select(ChannelJob).where(ChannelJob.status == "pending",
                                                                  ChannelJob.run_after <= utcnow())
                                         .order_by(ChannelJob.created_at, ChannelJob.update_id).limit(100)))
            seen: set[str] = set()
            for job in jobs:
                key = job.chat_key or job.id
                if key in self.busy or key in seen:
                    seen.add(key)
                    continue
                seen.add(key)
                claimed = await db.execute(update(ChannelJob).where(ChannelJob.id == job.id,
                                                                    ChannelJob.status == "pending")
                                           .values(status="running", attempts=ChannelJob.attempts + 1))
                await db.commit()
                if claimed.rowcount != 1:
                    continue
                t = asyncio.create_task(self._guarded(job.id))
                self.busy[key] = t
                t.add_done_callback(lambda _t, k=key: (self.busy.pop(k, None), self.wake.set()))
                started += 1
        return started

    async def _guarded(self, job_id: str) -> None:
        async with self.sem:
            await self.process(job_id)

    async def process(self, job_id: str) -> None:
        from app.channels.telegram import handlers

        async with self.sessions() as db:
            job = await db.get(ChannelJob, job_id)
            if job is None:
                return
            upd = None
            try:
                if job.kind == "update":
                    upd = idn.unseal_json(job.payload_enc, f"job:{job.id}", {})
                    sent = _sent_at(upd)
                    age = (utcnow() - sent).total_seconds() if sent else (utcnow() - job.created_at).total_seconds()
                    await handlers.handle_update(db, self.bot, upd, age_s=age)
                elif job.kind in ("reminder", "refill"):
                    ident = await db.get(ChannelIdentity, job.identity_id) if job.identity_id else None
                    payload = idn.unseal_json(job.payload_enc, f"job:{job.id}", {})
                    if ident is not None and ident.status == "active" and ident.reminders_on:
                        if job.kind == "reminder":
                            await handlers.send_reminder(db, self.bot, ident, payload)
                        else:
                            await handlers.send_refills(db, self.bot, ident, payload)
                await db.rollback()  # whatever a handler left open
                await db.execute(ChannelJob.__table__.delete().where(ChannelJob.id == job_id))
                await db.commit()
            except Exception as e:  # noqa: BLE001
                await db.rollback()
                job = await db.get(ChannelJob, job_id)
                if job is None:
                    return
                retry_after = e.retry_after if isinstance(e, TelegramError) and e.retry_after else None
                if job.attempts >= MAX_ATTEMPTS and not retry_after:
                    log.warning("job %s (%s) failed %d times: %s", job.id[:8], job.kind, job.attempts, type(e).__name__)
                    await db.execute(ChannelJob.__table__.delete().where(ChannelJob.id == job_id))
                    await db.commit()
                    if upd is not None:
                        await self._tell_failed(upd)
                    return
                log.info("job %s retry: %s", job.id[:8], type(e).__name__)
                delay = retry_after or 5 * job.attempts
                job.status, job.run_after = "pending", utcnow() + timedelta(seconds=delay)
                await db.commit()
                asyncio.get_running_loop().call_later(delay + 0.1, self.wake.set)

    async def _tell_failed(self, upd: dict) -> None:
        from app.channels.telegram.texts import t

        src = upd.get("message") or (upd.get("callback_query") or {}).get("message") or {}
        chat = (src.get("chat") or {}).get("id")
        who = (upd.get("message") or upd.get("callback_query") or {}).get("from") or {}
        if chat:
            try:
                await self.bot.send_message(chat, t("error", (who.get("language_code") or "en")[:2]))
            except Exception:  # noqa: BLE001
                pass


def _sent_at(upd: dict):
    from datetime import datetime, timezone

    m = upd.get("message") or upd.get("edited_message") or (upd.get("callback_query") or {}).get("message")
    if upd.get("callback_query"):
        return None  # a tap is answered now; the message it sits on can be old
    ts = (m or {}).get("date")
    return datetime.fromtimestamp(ts, timezone.utc).replace(tzinfo=None) if ts else None


WORKER: Worker | None = None
