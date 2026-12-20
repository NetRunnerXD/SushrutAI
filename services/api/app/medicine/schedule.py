"""The Medicine tab's day: when each dose falls, what to say about it, and how long a supply lasts.

Pure functions, tested without a database (tests/test_medicine_tab.py).

Dose times follow meals for medicines taken before or after food: the doctor writes "before food", so the reminder
is half an hour before the meal, and "after food" half an hour after it. Other medicines keep the person's own slot
time from Settings (morning, afternoon, night). The meals are breakfast 08:30, lunch 13:30 and dinner 20:30, moved
by as much as the person moved that slot's reminder from its default, so someone who wakes later gets later doses.

A supply is counted from the course: the doses the prescription covers, less the doses marked taken. Medicines with
no end date (taken until the doctor says stop) have no supply count.
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import date, timedelta
from typing import Any

DEFAULT_TIMES = {"morning": "08:00", "afternoon": "14:00", "night": "21:00"}
MEALS = {"morning": ("08:30", "breakfast"), "afternoon": ("13:30", "lunch"), "night": ("20:30", "dinner")}
SLOTS = ("morning", "afternoon", "night", "bedtime")


def _mins(hhmm: str) -> int:
    h, m = str(hhmm).split(":")[:2]
    return int(h) * 60 + int(m)


def _hhmm(mins: int) -> str:
    mins %= 24 * 60
    return f"{mins // 60:02d}:{mins % 60:02d}"


def dose_time(slot: str, timing: str | None, times: dict[str, str] | None) -> str | None:
    """The clock time of one dose ("08:00"). Before and after food follow the meal of that slot."""
    times = {**DEFAULT_TIMES, **(times or {})}
    if slot not in DEFAULT_TIMES:
        return None
    own = times.get(slot) or DEFAULT_TIMES[slot]
    try:
        shift = _mins(own) - _mins(DEFAULT_TIMES[slot])
        meal = _mins(MEALS[slot][0]) + shift
        if timing == "before_food" or timing == "empty_stomach":
            return _hhmm(meal - 30)
        if timing == "after_food":
            return _hhmm(meal + 30)
        if timing == "bedtime" and slot == "night":
            return _hhmm(_mins(own) + 60)
        return _hhmm(_mins(own))
    except (ValueError, TypeError):
        return own


def amount_word(form: str | None, n: float = 1) -> str:
    """'1 tablet', '2 capsules', '1 dose'."""
    f = (form or "").upper()
    word = "tablet" if f in ("TAB", "SL_TAB", "VAG_TAB") else "capsule" if f == "CAP" else "dose"
    return f"{float(n):g} {word}{'' if float(n) == 1 else 's'}"


def dose_note(slot: str, timing: str | None, form: str | None, n: float = 1) -> str:
    """'1 tablet · 30 min before breakfast', '1 tablet · after dinner', '1 tablet · at bedtime'."""
    meal = MEALS.get(slot, (None, None))[1]
    when = None
    if timing == "before_food" and meal:
        when = f"30 min before {meal}"
    elif timing == "empty_stomach" and meal:
        when = f"on an empty stomach, before {meal}"
    elif timing == "after_food" and meal:
        when = f"after {meal}"
    elif timing == "bedtime":
        when = "at bedtime"
    return " · ".join(x for x in (amount_word(form, n), when) if x)


def slot_counts(frequency: Any, timing: str | None) -> dict[str, float]:
    """Doses in each of the four parts of the day shown on a medicine (Morning, Afternoon, Night, Bedtime).
    A medicine taken at bedtime (HS) moves its night dose to Bedtime."""
    out = {s: 0.0 for s in SLOTS}
    if not isinstance(frequency, dict):
        return out
    for s in ("morning", "afternoon", "night"):
        try:
            out[s] = float(frequency.get(s) or 0)
        except (TypeError, ValueError):
            out[s] = 0.0
    if not any(out.values()) and frequency.get("per_day"):
        out["morning"] = 1.0
    if timing == "bedtime" and out["night"]:
        out["bedtime"], out["night"] = out["night"], 0.0
    return out


def code(frequency: Any) -> str | None:
    """'1-0-1' from the parsed frequency."""
    if not isinstance(frequency, dict) or frequency.get("per_day") is None:
        return None
    vals = []
    for s in ("morning", "afternoon", "night"):
        v = frequency.get(s) or 0
        vals.append(f"{float(v):g}")
    return "-".join(vals)


def per_day(frequency: Any) -> float | None:
    if not isinstance(frequency, dict):
        return None
    n = sum(float(frequency.get(k) or 0) for k in ("morning", "afternoon", "night"))
    if n:
        return n
    pd = frequency.get("per_day")
    return float(pd) if isinstance(pd, (int, float)) and pd > 0 else None


@dataclass
class Supply:
    units_total: float | None
    units_left: float | None
    days_left: int | None
    runs_out_on: date | None
    share_left: float | None   # 0..1, for the bar


def supply(*, per_day_n: float | None, start: date | None, end: date | None, taken: int, today: date) -> Supply:
    """How long the course lasts: the doses it covers less the doses marked taken, at the daily rate.

    Doses not marked are not assumed taken, so a missed day leaves its tablets in the count."""
    if not per_day_n or not start or not end or end < start:
        return Supply(None, None, None, None, None)
    total = per_day_n * ((end - start).days)
    left = max(0.0, total - taken)
    days = min(int(math.floor(left / per_day_n + 1e-9)), max(0, (end - today).days))  # the course still ends on its end date
    return Supply(total, left, days, today + timedelta(days=days), (left / total) if total else None)


def course_days(start: date | None, end: date | None) -> int | None:
    return (end - start).days if start and end and end >= start else None


def saving(unit_inr: float | None, ja_unit_inr: float | None, units: float | None) -> float | None:
    """What the same salt at Jan Aushadhi saves over the given number of units, rounded to the rupee."""
    if unit_inr is None or ja_unit_inr is None or not units or ja_unit_inr >= unit_inr:
        return None
    return round((unit_inr - ja_unit_inr) * units)
