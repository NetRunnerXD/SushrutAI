"""Counts the minutes the server is awake each month. Render's free plan gives 750 hours a month per workspace,
shared by the API and the Gemini relay; over the limit every free service stops until the next month. The count is
written on each scheduler tick and when the server goes to sleep (no database loop of its own)."""
from __future__ import annotations

import logging
import time

from sqlalchemy.ext.asyncio import AsyncSession

from app.channels.models import ChannelAwake
from app.clock import local_now
from app.config import get_settings

log = logging.getLogger("sushrut.telegram.awake")

_last = [time.monotonic()]


async def flush(db: AsyncSession, notify=None) -> int:  # noqa: ANN001
    """Add the minutes since the last flush to this month's row; warn once past TELEGRAM_AWAKE_WARN_HOURS.
    Returns this month's total minutes."""
    now = time.monotonic()
    mins = int((now - _last[0]) // 60)
    if mins <= 0:
        row = await db.get(ChannelAwake, local_now().strftime("%Y-%m"))
        return row.minutes if row else 0
    _last[0] += mins * 60
    month = local_now().strftime("%Y-%m")
    row = await db.get(ChannelAwake, month)
    if row is None:
        row = ChannelAwake(month=month, minutes=0, warned=False)
        db.add(row)
    row.minutes = (row.minutes or 0) + mins
    limit = get_settings().telegram_awake_warn_hours * 60
    if limit and row.minutes >= limit and not row.warned:
        row.warned = True
        msg = (f"SushrutAI server: awake {row.minutes // 60} hours in {month}. Render's free plan allows 750 hours a "
               "month for the API and the Gemini relay together.")
        log.warning(msg)
        if notify is not None:
            try:
                await notify(msg)
            except Exception:  # noqa: BLE001
                log.exception("awake-hours warning could not be sent")
    await db.commit()
    return row.minutes
