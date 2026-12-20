"""'Ask about this': turn references to the person's own records into short context for the assistant.

A reference is "<type>:<id>" — lab, med (my medication), product (catalogue medicine), rx (prescription),
vital (a vital type, e.g. vital:bp_sys), triage (a symptom check) or guided (a guided consultation). Every lookup is scoped to the active profile
(and decrypted with its key), so a reference can never pull in another person's data.
"""
from __future__ import annotations

import json

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import GuidedConsultation, Medication, Prescription, Product, TriageSession, Vital
from app.security.auth import CurrentUser
from app.triage import engine
from app.triage.store import load_state

# the kind of question an attached record implies, used when the message itself is vague ("explain this")
HINT = {"lab": "report_question", "doc": "report_question", "vital": "report_question", "med": "medicine", "product": "medicine",
        "rx": "medicine", "triage": "symptoms", "guided": "symptoms"}
_VITAL_LABEL = {"bp_sys": "BP systolic", "bp_dia": "BP diastolic", "glucose_f": "fasting sugar",
                "glucose_pp": "after-meal sugar", "glucose_r": "random sugar", "hr": "pulse", "spo2": "SpO2",
                "temp": "temperature", "weight": "weight", "rr": "breathing rate", "waist": "waist"}


def _d(dt) -> str:
    return dt.strftime("%d %b %Y") if dt else "?"


async def _one(db: AsyncSession, cu: CurrentUser, kind: str, rid: str) -> str | None:
    c = cu.cipher
    if kind in ("lab", "doc"):
        # one value, or a whole checked report: values against their ranges, what each test measures, earlier
        # results of the same test and readings to re-check (the same facts the spoken explanation uses)
        from app.speech.record_explain import build_brief

        brief = await build_brief(db, cu, [f"{kind}:{rid}"])
        return brief.text if brief else None
    if kind == "med":
        m = await db.get(Medication, rid)
        if not m or m.user_id != cu.id:
            return None
        f = m.frequency or {}
        sched = f.get("label") or (f"{f.get('morning', 0)}-{f.get('afternoon', 0)}-{f.get('night', 0)}" if f else "")
        return (f"My medicine: {c.dec(m.name_enc)}{' ' + m.dose if m.dose else ''}, {sched} {(m.timing or '').replace('_', ' ')}"
                f"{', since ' + str(m.start_date) if m.start_date else ''}{', until ' + str(m.end_date) if m.end_date else ''}").strip()
    if kind == "product":
        p = await db.get(Product, rid)
        if not p:
            return None
        comp = ", ".join(f"{x.get('generic')} {x.get('strength') or ''}{x.get('unit') or ''}".strip() for x in p.composition or [])
        return f"Medicine: {p.name} ({comp}; {p.form or 'form unknown'}, {p.release_type})"
    if kind == "rx":
        r = await db.get(Prescription, rid)
        if not r or r.user_id != cu.id:
            return None
        if r.status == "confirmed":   # the checked fact sheet: salts, schedule, duration, alerts and prices
            from app.speech.record_explain import build_brief

            brief = await build_brief(db, cu, [f"rx:{rid}"])
            if brief:
                return brief.text
        parsed = json.loads(c.dec(r.parsed_enc))
        meds = "; ".join(f"{m.get('name')} {m.get('dose') or ''} {m.get('frequency_text') or m.get('frequency') or ''}".strip()
                         for m in parsed.get("medications", []))
        dx = parsed.get("diagnosis")
        dx = ", ".join(map(str, dx)) if isinstance(dx, list) else dx
        return f"My prescription from {_d(r.created_at)}: {meds or 'no medicines read'}" + \
               (f"; diagnosis written: {dx}" if dx else "")
    if kind == "vital":
        rows = list(await db.scalars(select(Vital).where(Vital.user_id == cu.id, Vital.type == rid)
                                     .order_by(Vital.measured_at.desc()).limit(8)))
        if not rows:
            return None
        return f"My {_VITAL_LABEL.get(rid, rid)} readings (newest first): " + ", ".join(
            f"{v.value:g} {v.unit} on {_d(v.measured_at)}" for v in rows)
    if kind == "triage":
        ts = await db.get(TriageSession, rid)
        if not ts or ts.user_id != cu.id:
            return None
        st = load_state(ts, c)
        if st.get("emergency"):
            return f"My symptom check on {_d(ts.created_at)} stopped at an emergency warning."
        ranked = engine.summary(st)[:3] if st.get("conditions") and st.get("posterior") else []
        yes = [f["question"] for f in st.get("findings", []) if st.get("answers", {}).get(f["id"]) == "yes"]
        return (f"My symptom check on {_d(ts.created_at)}: complaint '{st.get('complaint', '')}'"
                + (f"; I answered yes to: {'; '.join(yes)}" if yes else "")
                + (f"; possible causes it listed: {', '.join(r['name'] for r in ranked)}" if ranked else ""))
    if kind == "guided":
        row = await db.get(GuidedConsultation, rid)
        if not row or row.user_id != cu.id:
            return None
        st = json.loads(c.dec(row.state_enc))
        if st.get("emergency"):
            return (f"My consultation on {_d(row.created_at)} about '{st.get('text', '')}' stopped at a danger sign: "
                    + "; ".join(st["emergency"].get("messages") or []))
        from app.clinical.guided import share_text
        return share_text(st, st["summary"]) if st.get("summary") else f"My consultation so far: '{st.get('text', '')}'"
    return None


async def resolve(db: AsyncSession, cu: CurrentUser, refs: list[str]) -> tuple[str, str | None]:
    """-> (context text for the prompt, implied question kind). Unknown or foreign references are ignored."""
    parts, hint = [], None
    for ref in refs[:3]:
        kind, _, rid = ref.partition(":")
        if kind in HINT and rid and (txt := await _one(db, cu, kind, rid)):
            parts.append(txt)
            hint = hint or HINT[kind]
    return "\n".join(parts), hint
