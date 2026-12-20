"""The Medicine tab: the person's medicines with what is left of each course, prices against the same salt at Jan
Aushadhi, and one medicine's page (price, how to take it, and how it sits with the others).

Prices come from app/clinical/readout.py, so the tab shows the same figures as the prescription's readout: a
medicine read from a prescription uses that prescription's readout line, and one added by hand is priced from its
catalogue product. Supply comes from app/medicine/schedule.py: the doses the course covers less the doses marked
taken.
"""
from __future__ import annotations

import json
from datetime import date

from fastapi import APIRouter, Depends, HTTPException
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.clinical import readout as ro
from app.clock import local_today
from app.db import get_db
from app.medicine import prices as pm
from app.medicine import schedule as sch
from app.models import DoseLog, Medication, Prescription, Product
from app.security.auth import CurrentUser, current_user
from app.security.settings import get_settings_row

router = APIRouter(prefix="/me/medicine-tab", tags=["medicine-tab"])


def _ja(price: dict) -> dict | None:
    """The same salt at Jan Aushadhi, when it costs less than this medicine (readout's cheaper generic)."""
    g = price.get("cheaper_generic")
    return {"name": g.get("name"), "per_unit_inr": g["per_unit_inr"]} if g and g.get("per_unit_inr") else None


def card(m: Medication, name: str, line: dict | None, *, form: str | None, taken: int, today: date,
         doctor: str | None, rx_id: str | None) -> dict:
    """One medicine on the tab. `line` is its readout line (salts and price), when one could be worked out."""
    n = sch.per_day(m.frequency)
    sup = sch.supply(per_day_n=n, start=m.start_date, end=m.end_date, taken=taken, today=today)
    price = (line or {}).get("price") or {}
    unit = price.get("unit_price_inr")
    ja = _ja(price)
    days = sch.course_days(m.start_date, m.end_date)
    units = (n * days) if n and days else None
    salts = (line or {}).get("salts") or []
    salt_text = " + ".join(" ".join(x for x in (s.get("generic", "").capitalize(),
                                                 f"{s['strength']:g} {s.get('unit') or ''}".strip()
                                                 if isinstance(s.get("strength"), (int, float)) else "") if x)
                           for s in salts) or None
    return {
        "id": m.id, "name": name, "salt": salt_text, "product_id": m.product_id, "form": form,
        "frequency": m.frequency, "code": sch.code(m.frequency), "timing": m.timing,
        "slots": sch.slot_counts(m.frequency, m.timing), "per_day": n,
        "course_days": days, "start_date": m.start_date, "end_date": m.end_date,
        "supply": {"units_total": sup.units_total, "units_left": sup.units_left, "days_left": sup.days_left,
                   "refill_by": sup.runs_out_on, "share_left": sup.share_left} if sup.days_left is not None else None,
        "price": {"unit_inr": unit, "basis": price.get("basis"), "unit_word": price.get("unit_word"),
                  "course_inr": price.get("course_inr"),
                  "ja_unit_inr": ja["per_unit_inr"] if ja else None, "ja_name": ja["name"] if ja else None,
                  "ja_course_inr": pm.course_cost(ja["per_unit_inr"], n, days) if ja and days else None,
                  "save_inr": sch.saving(unit, ja["per_unit_inr"] if ja else None, units)},
        "doctor": doctor, "rx_id": rx_id,
        "how_to_take": [{"slot": s, "count": c, "note": sch.dose_note("night" if s == "bedtime" else s, m.timing, form, c)}
                        for s, c in sch.slot_counts(m.frequency, m.timing).items() if c],
    }


async def _cards(db: AsyncSession, cu: CurrentUser) -> list[dict]:
    today = local_today()
    meds = [m for m in await db.scalars(select(Medication).where(Medication.user_id == cu.id,
                                                                 Medication.status == "active"))
            if not (m.end_date and m.end_date < today)]
    if not meds:
        return []
    taken = dict((await db.execute(
        select(DoseLog.medication_id, func.count()).where(DoseLog.user_id == cu.id, DoseLog.status == "taken",
                                                          DoseLog.medication_id.in_([m.id for m in meds]))
        .group_by(DoseLog.medication_id))).all())
    pids = [m.product_id for m in meds if m.product_id]
    prods = {p.id: p for p in await db.scalars(select(Product).where(Product.id.in_(pids)))} if pids else {}
    readouts: dict[str, dict | None] = {}
    out = []
    for m in meds:
        name = cu.cipher.dec(m.name_enc)
        rx_id, idx, line, doctor = None, None, None, None
        if m.prescription_item_id and ":" in m.prescription_item_id:
            rx_id, _, i = m.prescription_item_id.rpartition(":")
            idx = int(i) if i.isdigit() else None
            if rx_id not in readouts:
                readouts[rx_id] = await ro.build(db, cu, f"rx:{rx_id}")
            r = readouts[rx_id]
            if r and idx is not None and idx < len(r.get("medicines") or []):
                line = r["medicines"][idx]
                doctor = (r.get("doctor") or {}).get("name") or None
        if line is None and m.product_id in prods:
            line = await _product_line(db, prods[m.product_id], m)
        p = prods.get(m.product_id or "")
        out.append(card(m, name, line, form=(line or {}).get("form") or (p.form if p else None),
                        taken=int(taken.get(m.id, 0)), today=today, doctor=doctor, rx_id=rx_id))
    return out


async def _product_line(db: AsyncSession, p: Product, m: Medication) -> dict:
    """A readout line for a medicine added by hand, priced from its catalogue product."""
    from app.medicine import service

    idx = await service.PRICES.ensure(db)
    latest = await service.latest_prices(db, [p.id])
    view = service.price_view(p, latest.get(p.id), idx)
    days = sch.course_days(m.start_date, m.end_date)
    comp = [c for c in (p.composition or []) if isinstance(c, dict) and c.get("generic")]
    return {"salts": comp, "form": p.form,
            "price": ro.medicine_price({"frequency": m.frequency, "duration_days": days}, view, p.form)}


@router.get("")
async def overview(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Every active medicine with its course, supply and price, and what the same salts at Jan Aushadhi would
    save over the rest of the courses."""
    cards = await _cards(db, cu)
    s = await get_settings_row(db, cu.account_id)
    await db.commit()
    saves = [c["price"]["save_inr"] for c in cards if c["price"]["save_inr"]]
    return {"today": local_today(), "medicines": cards,
            "savings": {"inr": round(sum(saves)) if saves else None, "medicines": len(saves),
                        "source": pm.JA_CREDIT},
            "reminder_times": s.reminder_times}


@router.get("/{mid}")
async def detail(mid: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """One medicine's page: the tab card plus how it sits with the person's other medicines (checked together from
    their labels and the interaction list, as GET /medicines/mine/check does)."""
    from app.routers.medicines import check_mine

    cards = await _cards(db, cu)
    me = next((c for c in cards if c["id"] == mid), None)
    if me is None:
        raise HTTPException(404, "Not found")
    together = await check_mine(None, cu, db)
    mine = {me["name"].lower()}
    others = []
    for c in cards:
        if c["id"] == mid:
            continue
        found = [f for f in together.get("findings") or []
                 if {str(f.get("a", "")).lower(), str(f.get("b", "")).lower()} == mine | {c["name"].lower()}]
        others.append({"id": c["id"], "name": c["name"], "findings": found,
                       "checked": c["name"] not in (together.get("unknown") or []) and me["name"] not in (together.get("unknown") or [])})
    return {**me, "with_others": others, "check_source": together.get("source"),
            "check_unavailable": bool(together.get("service_unavailable"))}
