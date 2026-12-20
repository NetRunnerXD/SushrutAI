"""Doctor visit summary: one page a patient (or caregiver) can print, save as PDF or show on the phone.

Everything is assembled deterministically from the patient's own records — no AI-generated text — so it is safe
to hand to a clinician. The web app renders it as a print-optimised page; the browser's "Save as PDF" handles
every Indian script correctly, which server-side PDF libraries do not.
"""
from __future__ import annotations

import json
from datetime import date, timedelta

from fastapi import APIRouter, Depends
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.clinical.bmi import bmi, bmi_category
from app.clock import local_today
from app.db import get_db
from app.models import (
    Allergy, ChatSession, CheckIn, Condition, HouseholdMember, LabResult, Medication, Prescription, Message, PatientProfile, TriageSession,
    Vital, VisitQuestion,
)
from app.models import _now as utcnow
from app.security.auth import CurrentUser, current_user
from app.triage import engine
from app.triage.store import load_state

router = APIRouter(prefix="/me", tags=["visit"])
URGENCY_ORDER = {"emergency": 0, "see_doctor_24h": 1, "see_doctor_week": 2, "self_care": 3}

VITAL_LABEL = {"bp_sys": "BP systolic", "bp_dia": "BP diastolic", "hr": "Pulse", "spo2": "SpO2", "temp": "Temperature",
               "rr": "Breathing rate", "glucose_f": "Fasting sugar", "glucose_pp": "Sugar after meal",
               "glucose_r": "Random sugar", "weight": "Weight", "waist": "Waist"}


def _age(dob: str | None) -> int | None:
    try:
        return int((local_today() - date.fromisoformat(dob)).days // 365.25) if dob else None
    except ValueError:
        return None


SHEET_MEASURES = ("bp", "glucose_f", "glucose_pp", "hba1c", "weight", "hr", "spo2", "chol", "ldl", "hdl", "tg",
                  "creat", "hb", "tsh")


async def recent_readings(db: AsyncSession, cu: CurrentUser) -> list[dict]:
    """The newest reading of each measure on record, the one before it, and a flag when it got worse in each of the
    last three reports. Numbers come from the record only."""
    from app.clinical import trends
    from app.llm import record_lookup as rl

    out = []
    for key in SHEET_MEASURES:
        m = rl.MEASURES[key]
        pts = await rl.load_points(db, cu, key)
        if not pts:
            continue
        rng, rng2 = rl.measure_range(key), m.get("range2")
        def one(p) -> dict:
            return {"value": p.value, **({"value2": p.value2} if p.value2 is not None else {}),
                    "at": p.at.date().isoformat(), "source": p.source, "status": rl._status(p, rng, rng2)}
        flag = trends.worsening(key, pts, rng, rng2)
        unit = pts[0].unit or m["unit"]
        out.append({"measure": key, "label": m["label"], "unit": unit, "latest": one(pts[0]),
                    "previous": one(pts[1]) if len(pts) > 1 else None, "count": len(pts),
                    "range": rl._range_txt(rng, rng2) or None,
                    "worsening": {**flag, "text": trends.sentence(flag, m["label"], unit)} if flag else None})
    return out


def questions_to_ask(*, abnormal: list[dict], meds: list[dict], checks: list[dict], allergies: list[str],
                     pregnancy: str | None, worsening: list[dict] | None = None) -> list[str]:
    """Plain, patient-voiced questions chosen by simple rules from the record."""
    q: list[str] = []
    for w in (worsening or [])[:2]:
        word = "gone up" if w["direction"] == "up" else "gone down"
        q.append(f"My {w['label']} has {word} in my last 3 reports. Why might that be, and what should I change?")
    for lab in abnormal[:3]:
        word = "high" if lab["flag"] == "H" else "low"
        q.append(f"My {lab['test']} is {word} ({lab['value']} {lab['unit'] or ''}). What does this mean and what should I do?".replace(" )", ")"))
    if len(meds) >= 5:
        q.append(f"I take {len(meds)} medicines. Are all of them still needed? Do any of them interact?")
    elif meds:
        q.append("Should I continue all my current medicines, and for how long?")
    if checks:
        q.append(f"About my {checks[0]['complaint'][:60]}: which tests do I need, and which warning signs mean I should come back?")
    if meds and allergies:
        q.append("Are any of my medicines a problem with my allergies?")
    if pregnancy in ("pregnant", "possibly_pregnant"):
        q.append("Are my medicines safe in pregnancy?")
    q.append("When should I come for a follow-up visit?")
    return q[:6]


@router.get("/visit-sheet/export")
async def visit_sheet_pdf(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """The doctor visit sheet as a one-page PDF ("Share as PDF" on the Health tab). The address has no ".pdf" in it:
    privacy blockers drop requests to paths like ".../sheet.pdf"."""
    import asyncio

    import pymupdf
    from fastapi.responses import Response

    from app.clinical.health_tab import VISIT_CSS, visit_sheet_html

    s = await visit_summary(90, cu, db)
    body = visit_sheet_html(s, today=local_today())

    def render() -> bytes:
        doc = pymupdf.open()
        page = doc.new_page(width=595, height=842)
        page.insert_htmlbox(pymupdf.Rect(44, 44, 551, 798), body, css=VISIT_CSS, scale_low=0.5)
        return doc.tobytes()
    pdf = await asyncio.to_thread(render)
    return Response(pdf, media_type="application/pdf",
                    headers={"Content-Disposition": 'attachment; filename="doctor-visit-sheet.pdf"'})


@router.get("/visit-summary")
async def visit_summary(days: int = 90, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    days = max(7, min(days, 365))
    since = utcnow() - timedelta(days=days)
    c = cu.cipher
    p = await db.get(PatientProfile, cu.id)
    dob = c.dec(p.dob_enc) if p and p.dob_enc else None

    name = c.dec(p.name_enc) if p and p.name_enc else None
    if cu.is_member:
        link = (await db.scalars(select(HouseholdMember).where(HouseholdMember.user_id == cu.account_id,
                                                               HouseholdMember.member_id == cu.id))).first()
        name = (cu.account_cipher.dec(link.name_enc) if link else None) or name

    vitals = list(await db.scalars(select(Vital).where(Vital.user_id == cu.id).order_by(Vital.measured_at.desc())))
    latest: dict[str, Vital] = {}
    for v in vitals:
        latest.setdefault(v.type, v)
    weight = latest["weight"].value if "weight" in latest else None
    b = bmi(weight, p.height_cm) if (weight and p and p.height_cm) else None
    bp = [{"sys": s.value, "dia": d.value, "at": s.measured_at} for s in vitals if s.type == "bp_sys"
          for d in vitals if d.type == "bp_dia" and abs((d.measured_at - s.measured_at).total_seconds()) < 120][:6]

    today = local_today()
    from app.clinical.health_tab import when_words
    rx_from: dict[str, dict] = {}

    async def _from(m: Medication) -> dict | None:
        """The prescription a medicine was read from: the doctor's name and the prescription's date."""
        if not (m.prescription_item_id and ":" in m.prescription_item_id):
            return None
        rid = m.prescription_item_id.rpartition(":")[0]
        if rid not in rx_from:
            rx = await db.get(Prescription, rid)
            info: dict = {}
            if rx is not None and rx.user_id == cu.id:
                try:
                    parsed = json.loads(c.dec(rx.parsed_enc))
                except Exception:  # noqa: BLE001
                    parsed = {}
                doc = parsed.get("doctor") if isinstance(parsed.get("doctor"), dict) else {}
                info = {"doctor": (doc or {}).get("name") or None, "date": parsed.get("date") or rx.created_at.date().isoformat()}
            rx_from[rid] = info
        return rx_from[rid] or None

    meds = [{"name": c.dec(m.name_enc), "dose": m.dose, "frequency": m.frequency, "timing": m.timing,
             "since": m.start_date, "until": m.end_date, "how": when_words(m.frequency, m.timing), "from": await _from(m)}
            for m in await db.scalars(select(Medication).where(Medication.user_id == cu.id, Medication.status == "active"))
            if not (m.end_date and m.end_date < today)]
    allergies = [c.dec(a.substance_enc) for a in await db.scalars(select(Allergy).where(Allergy.user_id == cu.id))]
    conditions = [c.dec(x.display_enc) for x in await db.scalars(
        select(Condition).where(Condition.user_id == cu.id, Condition.status == "active"))]

    labs_latest: dict[str, LabResult] = {}
    for lr in await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.observed_at >= utcnow() - timedelta(days=365))
                               .order_by(LabResult.observed_at.desc())):
        labs_latest.setdefault(lr.test_name.lower(), lr)
    abnormal = [{"test": lr.test_name, "value": lr.value_text or (f"{lr.value:g}" if lr.value is not None else "—"),
                 "unit": lr.unit, "flag": lr.flag, "range": (f"{lr.ref_low:g}–{lr.ref_high:g}" if lr.ref_low is not None
                                                             and lr.ref_high is not None else None),
                 "at": lr.observed_at} for lr in labs_latest.values() if lr.flag in ("H", "L")]

    checks = []
    for ts in await db.scalars(select(TriageSession).where(TriageSession.user_id == cu.id, TriageSession.created_at >= since)
                               .order_by(TriageSession.created_at.desc())):
        st = load_state(ts, c)
        if not st.get("complaint"):
            continue
        ranked = engine.summary(st)[:3] if st.get("conditions") and st.get("posterior") else []
        checks.append({"at": ts.created_at, "complaint": st["complaint"],
                       "possible": [r["name"] for r in ranked],
                       "urgency": min((r["urgency"] for r in ranked), key=lambda u: URGENCY_ORDER.get(u, 9))
                                  if ranked else None,
                       "yes_answers": [f["question"] for f in st.get("findings", []) if st.get("answers", {}).get(f["id"]) == "yes"][:6]})
        if len(checks) >= 5:
            break

    topics = []
    for s in await db.scalars(select(ChatSession).where(ChatSession.user_id == cu.id, ChatSession.started_at >= since)
                              .order_by(ChatSession.started_at.desc())):
        first = (await db.scalars(select(Message).where(Message.session_id == s.id, Message.role == "user")
                                  .order_by(Message.created_at))).first()
        if first:
            topics.append({"at": s.started_at, "text": c.dec(first.content_enc)[:140]})
        if len(topics) >= 5:
            break

    moods = list(await db.scalars(select(CheckIn).where(CheckIn.user_id == cu.id, CheckIn.day >= since.date())
                                  .order_by(CheckIn.day)))
    checkins = {"good": sum(m.mood == "good" for m in moods), "okay": sum(m.mood == "okay" for m in moods),
                "unwell": sum(m.mood == "unwell" for m in moods),
                "unwell_days": [m.day for m in moods if m.mood == "unwell"][-10:]}

    story = await _health_story(db, cu, since)
    readings = await recent_readings(db, cu)
    worsening = [{**r["worsening"], "label": r["label"], "unit": r["unit"]} for r in readings if r["worsening"]]
    out = {
        "generated_at": utcnow(), "period_days": days, "checkins": checkins, **story,
        "patient": {"name": name, "age": _age(dob) if _age(dob) is not None else (p.age_years if p else None), "sex": p.sex if p else None,
                    "blood_group": p.blood_group if p else None, "height_cm": p.height_cm if p else None,
                    "weight_kg": weight, "bmi": round(b, 1) if b else None,
                    "bmi_category": bmi_category(b) if b else None,
                    "pregnancy_status": p.pregnancy_status if p else None,
                    "smoking_status": p.smoking_status if p else None,
                    "tobacco_chewing": p.tobacco_chewing if p else None,
                    "family_history": json.loads(c.dec(p.family_history_enc)) if p and p.family_history_enc else []},
        "allergies": allergies, "conditions": conditions, "medicines": meds,
        "abnormal_labs": abnormal,
        "readings": readings, "worsening": worsening,
        "vitals": [{"type": k, "label": VITAL_LABEL.get(k, k), "value": v.value, "unit": v.unit, "at": v.measured_at}
                   for k, v in latest.items()],
        "bp_readings": bp,
        "symptom_checks": checks, "questions_asked": topics,
        "my_questions": [c.dec(q.text_enc) for q in await db.scalars(
            select(VisitQuestion).where(VisitQuestion.user_id == cu.id).order_by(VisitQuestion.created_at))],
        "questions_to_ask": questions_to_ask(abnormal=abnormal, meds=meds, checks=checks, allergies=allergies,
                                             pregnancy=p.pregnancy_status if p else None, worsening=worsening),
        "note": "Prepared by the patient using SushrutAI from their own records. Not a medical document; "
                "please verify with the patient.",
    }
    out["spoken"] = spoken_summary(out)
    return out


async def _health_story(db: AsyncSession, cu: CurrentUser, since) -> dict:
    """From the health memory: episodes with their symptom timeline and key values, medicines tried and how they
    went (the person's own words), and the documents of the period."""
    from app.memory.store import episode_lines
    from app.models import Document, Episode, HealthFact

    eps = []
    for e in await db.scalars(select(Episode).where(Episode.user_id == cu.id, Episode.last_activity_at >= since)
                              .order_by(Episode.started_at.desc()).limit(6)):
        eps.append({"title": cu.cipher.dec(e.title_enc), "started_at": e.started_at, "ended_at": e.ended_at,
                    "status": e.status, "timeline": await episode_lines(db, cu, e, limit=15)})
    tried = []
    for f in await db.scalars(select(HealthFact).where(HealthFact.user_id == cu.id, HealthFact.kind == "medicine_response",
                                                       HealthFact.observed_at >= since).order_by(HealthFact.observed_at)):
        v = json.loads(cu.cipher.dec(f.value_enc))
        tried.append({"medicine": f.name, "effect": v.get("effect"), "note": v.get("note") or "", "at": f.observed_at})
    docs = [{"id": d.id, "kind": d.kind, "title": d.title, "date": d.report_date or d.uploaded_at.date()}
            for d in await db.scalars(select(Document).where(Document.user_id == cu.id, Document.uploaded_at >= since)
                                      .order_by(Document.uploaded_at.desc()).limit(12))]
    return {"episodes": eps, "medicines_tried": tried, "documents": docs}


def spoken_summary(s: dict) -> str:
    """A short summary to play to the doctor (about 30–45 seconds), from the summary data only."""
    p = s.get("patient") or {}
    who = ", ".join(x for x in [f"{p['age']} years" if p.get("age") else "", p.get("sex") or ""] if x)
    parts = [f"Health summary{(' for ' + p['name']) if p.get('name') else ''}{(', ' + who) if who else ''}."]
    for e in (s.get("episodes") or [])[:2]:
        since = e["started_at"].strftime("%d %B") if hasattr(e["started_at"], "strftime") else str(e["started_at"])[:10]
        tl = "; ".join(l.split(": ", 1)[-1] for l in e["timeline"][:6])
        parts.append(f"Since {since}: {e['title']}." + (f" Noted: {tl}." if tl else ""))
    if s.get("medicines"):
        parts.append("Current medicines: " + ", ".join(m.get("name", "") for m in s["medicines"][:6]) + ".")
    for t in (s.get("medicines_tried") or [])[-3:]:
        parts.append(f"{t['medicine']}: {str(t['effect']).replace('_', ' ')}{(', ' + t['note']) if t['note'] else ''}.")
    if s.get("allergies"):
        parts.append("Allergies: " + ", ".join(str(a) for a in s["allergies"][:5]) + ".")
    if s.get("conditions"):
        parts.append("Known conditions: " + ", ".join(str(c) for c in s["conditions"][:5]) + ".")
    for w in (s.get("worsening") or [])[:2]:
        parts.append(w["text"])
    ab = s.get("abnormal_labs") or []
    if ab:
        parts.append("Abnormal tests: " + "; ".join(f"{l.get('test')} {l.get('value')} {l.get('unit') or ''}".strip()
                                                    for l in ab[:4]) + ".")
    return " ".join(parts)
