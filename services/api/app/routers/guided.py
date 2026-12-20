"""Guided consultation API: start with what's wrong, answer one question at a time, get a summary, save or share it.

The engine (app/clinical/guided.py) is deterministic; this router stores each consultation encrypted with the
user's key, so it can be resumed, saved to the records (as an Encounter) and shared.
"""
from __future__ import annotations

import json
import uuid
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException
from fastapi.responses import Response
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.clinical import guided
from app.db import get_db
from app.langs import LangCode
from app.llm.orchestrator import profile_summary
from app.models import Encounter, GuidedConsultation, PatientProfile
from app.security.auth import CurrentUser, current_user
from app.security.consent import active_purposes

router = APIRouter(prefix="/consultations/guided", tags=["consultation"])


class StartIn(BaseModel):
    text: str = Field(min_length=2, max_length=1000)
    lang: LangCode = "en"
    channel: str = Field(default="text", pattern="^(text|voice)$")


class AnswerIn(BaseModel):
    key: str = Field(min_length=1, max_length=40)
    values: list[str] = Field(default_factory=list, max_length=8)
    number: float | None = None
    text: str | None = Field(default=None, max_length=1000)


def _load(row: GuidedConsultation, cu: CurrentUser) -> dict:
    return json.loads(cu.cipher.dec(row.state_enc))


def _store(row: GuidedConsultation, cu: CurrentUser, st: dict) -> None:
    st["updated_at"] = datetime.now(timezone.utc).replace(microsecond=0).isoformat()
    row.state_enc = cu.cipher.enc(json.dumps(st, ensure_ascii=False, default=str))
    row.status = st.get("status", "asking")
    row.updated_at = datetime.now(timezone.utc).replace(tzinfo=None)


async def _own(db: AsyncSession, cu: CurrentUser, cid: str) -> GuidedConsultation:
    row = await db.get(GuidedConsultation, cid)
    if row is None or row.user_id != cu.id:
        raise HTTPException(404, "Consultation not found")
    return row


def _out(row: GuidedConsultation, st: dict) -> dict:
    v = guided.view(st, row.id)
    v["saved"] = bool(row.encounter_id)
    return v


@router.post("", status_code=201)
async def start(body: StartIn, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    if "core_service" not in await active_purposes(db, cu.account_id):
        raise HTTPException(403, "Please accept the privacy notice first")
    _, age = await profile_summary(db, cu)
    p = await db.get(PatientProfile, cu.id)
    female = bool(p and str(getattr(p, "sex", "") or "").lower() in ("female", "f", "woman"))
    st = guided.start(body.text, lang=body.lang, age_years=age, female=female)
    st["channel"] = body.channel
    row = GuidedConsultation(user_id=cu.id)
    _store(row, cu, st)
    db.add(row)
    await db.commit()
    return _out(row, st)


@router.get("/{cid}")
async def get(cid: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    row = await _own(db, cu, cid)
    return _out(row, _load(row, cu))


@router.post("/{cid}/answer")
async def answer(cid: str, body: AnswerIn, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    row = await _own(db, cu, cid)
    st = _load(row, cu)
    if not body.values and body.number is None and not (body.text or "").strip():
        raise HTTPException(422, "An answer is needed")
    try:
        st = guided.answer(st, body.key, values=body.values, number=body.number, text=body.text)
    except ValueError as e:
        raise HTTPException(409, str(e)) from e
    _store(row, cu, st)
    await db.commit()
    return _out(row, st)


@router.post("/{cid}/save")
async def save(cid: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Keep the consultation in the health records (Health > Visits), once."""
    row = await _own(db, cu, cid)
    st = _load(row, cu)
    if st.get("status") not in ("done", "emergency"):
        raise HTTPException(409, "Finish the consultation first")
    if row.encounter_id:
        return {"encounter_id": row.encounter_id, "saved": True}
    s = st.get("summary") or {}
    doc = s.get("doctor") or {}
    started = datetime.fromisoformat(st["started_at"]).astimezone(timezone.utc).replace(tzinfo=None)
    text = guided.share_text(st, s) if s else "; ".join(st.get("emergency", {}).get("messages") or [])
    enc = Encounter(
        user_id=cu.id, status="escalated" if st.get("status") == "emergency" else "completed",
        channel=st.get("channel", "text"), language=st.get("lang", "en"),
        chief_complaint_enc=cu.cipher.enc(st.get("text") or ""), summary_enc=cu.cipher.enc(text),
        urgency=(st.get("emergency") or {}).get("kind") or doc.get("urgency"),
        specialist=(doc.get("title") or None), conversation_state="CONCLUDED", interview_outcome="SUFFICIENT_INFORMATION",
        questions_asked=len(st.get("answers") or {}), started_at=started, ended_at=datetime.now(timezone.utc).replace(tzinfo=None),
    )
    db.add(enc)
    await db.flush()
    row.encounter_id = enc.id
    await db.commit()
    return {"encounter_id": enc.id, "saved": True}


def _ics(text: str) -> str:
    return text.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")


@router.get("/{cid}/reminder.ics")
async def reminder(cid: str, hour: int = 9, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """A calendar reminder for tomorrow morning to check how you feel (opens in any calendar app)."""
    row = await _own(db, cu, cid)
    st = _load(row, cu)
    s = st.get("summary") or {}
    title = st.get("title") or "your symptoms"
    tomorrow = (datetime.now() + timedelta(days=1)).replace(hour=max(0, min(23, hour)), minute=0, second=0, microsecond=0)
    body = f"How is your {title.lower()} today? If it's not better, see {(s.get('doctor') or {}).get('title', 'a doctor')}."
    if s.get("sooner"):
        body += f" Get help sooner if: {s['sooner']}"
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//SushrutAI//Consultation follow-up//EN", "CALSCALE:GREGORIAN",
             "BEGIN:VEVENT", f"UID:{uuid.uuid5(uuid.NAMESPACE_URL, row.id)}@sushrutai", f"DTSTAMP:{stamp}",
             f"DTSTART:{tomorrow.strftime('%Y%m%dT%H%M%S')}", f"DTEND:{(tomorrow + timedelta(minutes=15)).strftime('%Y%m%dT%H%M%S')}",
             f"SUMMARY:{_ics('Check how you feel: ' + title)}", f"DESCRIPTION:{_ics(body)}",
             "BEGIN:VALARM", "ACTION:DISPLAY", f"DESCRIPTION:{_ics('Check how you feel')}", "TRIGGER:PT0M", "END:VALARM",
             "END:VEVENT", "END:VCALENDAR"]
    return Response("\r\n".join(lines) + "\r\n", media_type="text/calendar",
                    headers={"Content-Disposition": 'attachment; filename="sushrut-follow-up.ics"'})


@router.get("")
async def recent(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """The newest unfinished consultation, so the page can offer to carry on."""
    rows = list(await db.scalars(select(GuidedConsultation).where(GuidedConsultation.user_id == cu.id)
                                 .order_by(GuidedConsultation.created_at.desc()).limit(1)))
    if not rows:
        return {"consultation": None}
    st = _load(rows[0], cu)
    return {"consultation": {"id": rows[0].id, "status": st.get("status"), "title": st.get("title"),
                             "started_at": st.get("started_at")}}
