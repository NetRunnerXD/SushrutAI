"""The Health tab, as the Health concept video: Daily (today's check-in, what needs a look, my numbers) and Records
(my papers, a lab report's readout, and the doctor visit sheet, which is /me/visit-summary).

The rules live in app/clinical/health_tab.py and app/clinical/trends.py; this file loads the rows. Numbers come
from app/llm/record_lookup.py, so a fasting sugar read from a lab report and one typed in at home sit on one chart,
the same way the chat answers "what was my sugar before".
"""
from __future__ import annotations

import json
from datetime import date, datetime, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.clinical import health_tab as H
from app.clinical import trends
from app.clock import TZ, local_today
from app.db import get_db
from app.llm import record_lookup as rl
from app.models import CheckIn, Document, FollowUp, LabResult, Prescription, VisitQuestion
from app.security.auth import CurrentUser, current_user

router = APIRouter(prefix="/me/health", tags=["health-tab"])

TILES = ("bp", "glucose_f", "weight", "hr")      # always shown (an empty one offers to add a reading)
EXTRA_TILES = ("spo2", "temp")                   # shown when there is a reading
CHART_DAYS = 366


def _local(dt: datetime) -> datetime:
    return (dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)).astimezone(TZ)


def _clock(dt: datetime) -> str:
    """'9:12 AM' in the person's time."""
    d = _local(dt)
    return d.strftime("%I:%M %p").lstrip("0")


def _num(p: rl.Point) -> str:
    return rl._val(p)


async def _measure(db: AsyncSession, cu: CurrentUser, key: str) -> tuple[list[rl.Point], tuple | None, tuple | None]:
    pts = await rl.load_points(db, cu, key)
    pts = [p for p in pts if p.source != "estimate"]
    return pts, rl.measure_range(key), rl.MEASURES[key].get("range2")


def _tile(key: str, pts: list[rl.Point], rng: tuple | None, rng2: tuple | None) -> dict:
    m = rl.MEASURES[key]
    if not pts:
        return {"key": key, "label": m["label"], "unit": m["unit"], "has": False}
    last = pts[0]
    st = rl._status(last, rng, rng2) if (rng or last.lo is not None or last.hi is not None or last.flag) else None
    series = [p.value for p in reversed(pts[:6])]
    return {"key": key, "label": m["label"], "unit": last.unit or m["unit"], "has": True, "value": _num(last),
            "at": last.at.date().isoformat(), "source": last.source,
            "status": H.tile_status(key, series, st), "series": series}


# ---------------------------------------------------------------- Daily
@router.get("/daily")
async def daily(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Today's check-in and this week's, the numbers that went worse in each of the last three reports, and the
    number tiles."""
    today = local_today()
    monday = today - timedelta(days=today.weekday())
    rows = {r.day: r for r in await db.scalars(select(CheckIn).where(CheckIn.user_id == cu.id, CheckIn.day >= monday))}
    t = rows.get(today)
    week = [{"day": (monday + timedelta(days=i)).isoformat(), "mood": (rows.get(monday + timedelta(days=i)).mood
                                                                       if rows.get(monday + timedelta(days=i)) else None),
             "today": monday + timedelta(days=i) == today, "future": monday + timedelta(days=i) > today} for i in range(7)]
    tiles, flags = [], []
    for key in TILES + EXTRA_TILES:
        pts, rng, rng2 = await _measure(db, cu, key)
        if key in TILES or pts:
            tiles.append(_tile(key, pts, rng, rng2))
    for key in trends.WORSE:
        if not rl.MEASURES.get(key):
            continue
        pts, rng, rng2 = await _measure(db, cu, key)
        if (f := trends.worsening(key, pts, rng, rng2)):
            m = rl.MEASURES[key]
            unit = pts[0].unit or m["unit"]
            flags.append({**f, "label": m["label"], "unit": unit, "text": trends.sentence(f, m["label"], unit),
                          "points": [{**p, "label": H.point_label(date.fromisoformat(p["at"]), today=today, last=i == len(f["points"]) - 1)}
                                     for i, p in enumerate(f["points"])]})
    flags.sort(key=lambda f: f["points"][-1]["at"], reverse=True)
    return {"today": today.isoformat(),
            "checkin": {"mood": t.mood if t else None, "at": _clock(t.at) if t and t.at else None, "week": week},
            "flags": flags, "tiles": tiles, "alerts": await _alerts(db, cu)}


ALERT_HOURS = 24


async def _alerts(db: AsyncSession, cu: CurrentUser) -> list[dict]:
    """Dangerous readings from the last day that no newer reading has replaced (app/safety/vital_alerts.py)."""
    from app.models import Vital
    from app.safety.vital_alerts import RULES, assess

    since = datetime.now(timezone.utc).replace(tzinfo=None) - timedelta(hours=ALERT_HOURS)
    newest: dict[str, Vital] = {}
    for v in await db.scalars(select(Vital).where(Vital.user_id == cu.id, Vital.measured_at >= since,
                                                  Vital.type.in_({t for r in RULES for t in r.types})).order_by(Vital.measured_at)):
        if not getattr(v, "is_estimate", False):
            newest[v.type] = v
    vals = {t: round((v.value - 32) * 5 / 9, 1) if t == "temp" and v.value > 45 else v.value for t, v in newest.items()}
    return [{**a, "at": newest[a["type"]].measured_at.replace(tzinfo=timezone.utc).isoformat(),
             **({"value2": vals.get("bp_dia")} if a["code"] == "bp_very_high" and "bp_sys" in vals else {}),
             **({"value": vals["bp_sys"]} if a["code"] == "bp_very_high" and "bp_sys" in vals else {})} for a in assess(vals)]


@router.get("/numbers/{key}")
async def number(key: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """One number's page: its readings over the last year on a chart, the normal band and how it has moved."""
    if key not in rl.MEASURES:
        raise HTTPException(404, "Unknown number")
    today = local_today()
    m = rl.MEASURES[key]
    pts, rng, rng2 = await _measure(db, cu, key)
    since = datetime.combine(today - timedelta(days=CHART_DAYS), datetime.min.time())
    shown = list(reversed([p for p in pts if p.at >= since])) or list(reversed(pts[:1]))
    tile = _tile(key, pts, rng, rng2)
    lo, hi = (rng or (None, None))
    if pts and (pts[0].lo is not None or pts[0].hi is not None):
        lo, hi = pts[0].lo, pts[0].hi
    chg = H.change_since(shown[0].value, shown[-1].value) if len(shown) > 1 else None
    if chg:
        chg["since"] = H.month_word(shown[0].at, today=today)
        chg["since_at"] = shown[0].at.date().isoformat()
    from app.models import Medication
    meds = (await db.scalars(select(Medication.id).where(Medication.user_id == cu.id, Medication.status == "active").limit(1))).first()
    both = [p.value for p in shown] + [p.value2 for p in shown if p.value2 is not None]
    q = (await db.scalars(select(VisitQuestion).where(VisitQuestion.user_id == cu.id, VisitQuestion.source == f"n:{key}"))).first()
    return {
        "key": key, "label": m["label"], "unit": tile.get("unit", m["unit"]), "has": bool(pts),
        "value": tile.get("value"), "status": tile.get("status"), "change": chg,
        "range": {"lo": lo, "hi": hi, "text": (f"Normal {lo:g} to {hi:g}" if lo is not None and hi is not None else
                                                f"Normal under {hi:g}" if hi is not None else f"Normal over {lo:g}" if lo is not None else None)},
        "range2": {"lo": rng2[0], "hi": rng2[1]} if rng2 and any(p.value2 is not None for p in shown) else None,
        "scale": H.chart_scale(both, min(x for x in (lo, rng2[0]) if x is not None) if rng2 and len(both) > len(shown) else lo, hi),
        "points": [{"at": p.at.date().isoformat(), "value": p.value, "value2": p.value2,
                    "report": p.source in trends.REPORT_SOURCES, "source": p.source, "title": p.title,
                    "ids": list(p.ids) if p.source == "home" else [], "time": p.at.replace(tzinfo=timezone.utc).isoformat(),
                    "label": H.point_label(p.at, today=today, last=i == len(shown) - 1)} for i, p in enumerate(shown)],
        "ask": H.ask_questions(key, m["label"], tile.get("status") or "", has_medicines=meds is not None),
        "in_visit": q is not None,
    }


def _visit_text(label: str, pts: list[rl.Point], today: date) -> str:
    shown = list(reversed(pts[:3]))
    path = " → ".join(_num(p) for p in shown)
    unit = pts[0].unit or ""
    if len(shown) > 1:
        return (f"My {label.lower()} went {path} {unit} ({H.short_day(shown[0].at, today=today)} to "
                f"{H.short_day(shown[-1].at, today=today)}). What does this mean, and should anything change?").replace("  ", " ")
    return f"My {label.lower()} is {path} {unit}. Is that okay?".replace("  ", " ")


@router.post("/numbers/{key}/visit")
async def add_to_visit(key: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """'Add to doctor visit': a question about this number on the visit sheet (once; a second tap keeps one)."""
    if key not in rl.MEASURES:
        raise HTTPException(404, "Unknown number")
    pts, _, _ = await _measure(db, cu, key)
    if not pts:
        raise HTTPException(409, "There is no reading of this yet")
    src = f"n:{key}"
    row = (await db.scalars(select(VisitQuestion).where(VisitQuestion.user_id == cu.id, VisitQuestion.source == src))).first()
    text = _visit_text(rl.MEASURES[key]["label"], pts, local_today())
    if row is None:
        db.add(VisitQuestion(user_id=cu.id, text_enc=cu.cipher.enc(text), source=src))
    else:
        row.text_enc = cu.cipher.enc(text)
    await db.commit()
    return {"in_visit": True, "text": text}


@router.delete("/numbers/{key}/visit")
async def remove_from_visit(key: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    for row in await db.scalars(select(VisitQuestion).where(VisitQuestion.user_id == cu.id, VisitQuestion.source == f"n:{key}")):
        await db.delete(row)
    await db.commit()
    return {"in_visit": False}


class RemindIn(BaseModel):
    days: int = 7


@router.post("/numbers/{key}/remind")
async def remind(key: str, body: RemindIn | None = None, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """'Remind me to check': a check-in on Home in a week (or `days`) that asks to measure this again."""
    if key not in rl.MEASURES:
        raise HTTPException(404, "Unknown number")
    days = max(1, min((body.days if body else 7), 90))
    due = local_today() + timedelta(days=days)
    text = f"Check my {rl.MEASURES[key]['label'].lower()} again"
    db.add(FollowUp(user_id=cu.id, text_enc=cu.cipher.enc(text), due_day=due))
    await db.commit()
    return {"due_day": due.isoformat(), "label": H.short_day(due, today=local_today()), "text": text}


# ---------------------------------------------------------------- Records
def _rx_parsed(cu: CurrentUser, p: Prescription) -> dict:
    try:
        d = json.loads(cu.cipher.dec(p.parsed_enc))
        return d if isinstance(d, dict) else {}
    except Exception:  # noqa: BLE001
        return {}


@router.get("/papers")
async def papers(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Every paper, newest first, each as its row says it: what it is, where from, when, and one word on it."""
    today = local_today()
    docs = list(await db.scalars(select(Document).where(Document.user_id == cu.id)))
    labs = list(await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id.is_not(None))))
    rxs = list(await db.scalars(select(Prescription).where(Prescription.user_id == cu.id)))
    by_doc: dict[str, list[LabResult]] = {}
    for lr in labs:
        by_doc.setdefault(lr.document_id or "", []).append(lr)
    rx_by_doc = {p.document_id: p for p in rxs if p.document_id}
    out = []
    for d in docs:
        rx = rx_by_doc.get(d.id)
        kind = H.paper_kind(d.kind, rx is not None)
        day = d.report_date or _local(d.uploaded_at).date()
        if kind == "prescription":
            parsed = _rx_parsed(cu, rx) if rx else {}
            doc = parsed.get("doctor") if isinstance(parsed.get("doctor"), dict) else {}
            items = parsed.get("medications") or parsed.get("items") or []
            if rx and (ds := parsed.get("date")):
                day = H.printed_date(ds, today=today) or day
            row = H.paper_row(kind=kind, doc_title=d.title, day=day, today=today,
                              medicines=len(items) if rx else None, doctor=(doc or {}).get("name") or None)
            row["n"] = len(items) if rx else None
            row["href"] = f"/medicines/rx?id={rx.id}" if rx else f"/medicines/rx?doc={d.id}"
            row["rx_id"] = rx.id if rx else None
        elif kind == "scan":
            ex = d.extracted[0] if d.extracted and isinstance(d.extracted[0], dict) and d.extracted[0].get("scan") else None
            row = H.paper_row(kind=kind, doc_title=d.title, day=day, today=today, scan=ex)
            row |= {"modality": (ex or {}).get("modality"), "scanned": ex is not None,
                    "n": 0 if ex and ex.get("none_found") else (ex or {}).get("findings") or (1 if ex else None)}
            row["href"] = f"/health?tab=images&doc={d.id}"
        else:
            saved = by_doc.get(d.id, [])
            pending = d.extracted or []
            vals = len(saved) or len(pending)
            ab = (sum(r.flag in ("H", "L") for r in saved) if saved
                  else sum(1 for p in pending if H.readout_row(p)["out"]))
            row = H.paper_row(kind=kind, doc_title=d.title, day=day, today=today, values=vals, abnormal=ab,
                              reviewed=d.reviewed_at is not None or bool(saved))
            row |= {"n": vals, "abnormal": ab}
            row["href"] = None
            row["reviewed"] = d.reviewed_at is not None or bool(saved)
        out.append({"id": d.id, "day": day.isoformat(), "at": d.uploaded_at.isoformat(), "mime": d.mime, **row})
    # prescriptions typed in or read without a stored paper
    for p in rxs:
        if p.document_id and any(d.id == p.document_id for d in docs):
            continue
        parsed = _rx_parsed(cu, p)
        doc = parsed.get("doctor") if isinstance(parsed.get("doctor"), dict) else {}
        items = parsed.get("medications") or parsed.get("items") or []
        day = _local(p.created_at).date()
        row = H.paper_row(kind="prescription", doc_title=None, day=day, today=today, medicines=len(items),
                          doctor=(doc or {}).get("name") or None)
        out.append({"id": f"rx-{p.id}", "day": day.isoformat(), "at": p.created_at.isoformat(), "mime": None,
                    "href": f"/medicines/rx?id={p.id}", "rx_id": p.id, "n": len(items), **row})
    out.sort(key=lambda r: (r["day"], r["at"]), reverse=True)
    return out


@router.get("/readout/{doc_id}")
async def lab_readout(doc_id: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """A lab report's readout: its results grouped by what they test, with ranges and how far outside each is.
    Saved values when it has been checked, else the values read from it, waiting to be saved."""
    d = await db.get(Document, doc_id)
    if d is None or d.user_id != cu.id:
        raise HTTPException(404, "Not found")
    saved = list(await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id == doc_id)))
    values = ([{"test_name": r.test_name, "loinc_code": r.loinc_code, "value": r.value, "value_text": r.value_text,
                "unit": r.unit, "ref_low": r.ref_low, "ref_high": r.ref_high, "flag": r.flag} for r in saved]
              if saved else [v for v in (d.extracted or []) if isinstance(v, dict) and not v.get("scan")])
    today = local_today()
    day = d.report_date or _local(d.uploaded_at).date()
    return {"id": d.id, "place": d.title, "day": day.isoformat(), "date": H.short_day(day, today=today, year=True),
            "from_photo": (d.mime or "").startswith("image/"), "saved": d.reviewed_at is not None or bool(saved),
            "values": values, **H.readout(values)}
