"""Spoken explanations of a person's own checked records, with Gemini 4 Live.

Gemini 4 Live only answers in audio (a TEXT response is refused) and a 6 Dec 2026 probe found it too slow and loose to
read values off a page (app/llm/gemini_vision.py). So it does not read the document here. The values come from the
database, after the person checked them against the paper, and the server turns them into a short fact sheet (a
"brief"): what each test measures, the value against its range and how far out it is, earlier results of the same
test, and any reading the plausibility checks marked. For a prescription: each confirmed medicine with when and how
long to take it, and the safety alerts the reader raised.

The live model speaks the brief in the person's language and then answers spoken questions. Anything the brief does not
cover goes to the same checked answer the chat uses (app.llm.orchestrator.answer) with the record attached, and the
model speaks only what that returns. What the person says is checked for emergency words on every final transcript.

The browser opens /voice/explain; the Google socket and key stay on the server (as in app/speech/gemini_live.py).
"""
from __future__ import annotations

import asyncio
import json
import logging
import time
from dataclasses import dataclass, field
from datetime import datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.speech.gemini_live import (
    LIVE_PATH, LiveSession, _BCP, _LANG_NAMES, emergency_for, emergency_turn, is_self_echo, tool_response,
)

log = logging.getLogger("sushrut.record_explain")

MAX_ROWS = 40          # a full panel (CBC + LFT + KFT + lipids) fits; anything past this is named only by count
FAR_FACTOR = 2.0       # "far outside": at least double the upper limit, or at most half the lower limit
TREND_SAME = 0.05      # within 5% of the last result counts as "about the same"

ANSWER_TOOL = {
    "functionDeclarations": [{
        "name": "answer_health_question",
        "description": ("SushrutAI's checked answer to a question the record facts do not answer (symptoms, what to do, "
                        "food, medicines, what a result means for an illness). Speak only the text it returns."),
        "parameters": {
            "type": "object",
            "properties": {"question": {"type": "string", "description": "The person's question, in their words."}},
            "required": ["question"],
        },
    }],
}

EXPLAIN_INSTRUCTION = """You are the speaking voice of SushrutAI, a careful, warm health-information companion for people in India.
The person has asked you to explain one of their own medical records out loud. They already checked the values against the paper.

Speak ONLY from the RECORD FACTS at the end of these instructions. Do not read the facts out as a list; explain them like a kind family doctor sitting beside the person.

How to explain:
1. One short sentence: what kind of record this is and its date.
2. First, every value marked HIGH or LOW: what the test measures (only when the facts give it), the person's value against the normal range in plain words ("a little above", "well above"), and the earlier results when the facts give them (going up, going down, about the same).
3. Any value marked "far outside": say plainly that it is well outside the usual range and that they should show this report to a doctor soon. Do not say what illness it means.
4. Any value marked RECHECK: say the reading may have been misread and ask them to compare it with the paper. Do not explain what it means.
5. Then say in one sentence how many other values are within the normal range. Do not read them all unless asked.
6. For a prescription: for each medicine, its name, what it contains when the facts say, when to take it and for how long. Then say every ALERT in the facts. Never suggest starting, stopping or changing a medicine or a dose.
7. Finish by suggesting they discuss the values outside the range with their doctor, then ask if they have a question.

Rules:
- Never name a diagnosis or a cause, and never say the person is healthy or that nothing is wrong. The range only says whether a number is usual.
- For a test the facts do not describe, say only its name and whether it is in range; suggest asking the doctor what it measures.
- When they ask something the facts already answer (a value, a range, an earlier result, when to take a medicine), answer from the facts.
- For every other question (symptoms, what to do, food, medicines, what a result means for an illness), call answer_health_question and speak only the text it returns.
- If that text says to call 108 or 112, say that and stop.
- Short sentences. Say numbers and units the way people say them aloud. Ask one question at a time."""

KICKOFF = "Please explain this record to me now."


@dataclass
class Brief:
    """The facts the live model may speak. `text` is English; the model speaks it in the person's language."""
    kind: str                 # lab_report | lab | prescription
    title: str
    text: str
    flagged: list[str] = field(default_factory=list)   # test names outside their range, for the screen
    refs: list[str] = field(default_factory=list)      # the references the brief was built from


def _d(dt: datetime | None) -> str:
    return dt.strftime("%d %b %Y") if dt else "unknown date"


def _g(x: float) -> str:
    return f"{x:g}"


def lab_line(name: str, loinc: str | None, value: float | None, value_text: str | None, unit: str | None,
             ref_low: float | None, ref_high: float | None, flag: str | None, check: str | None = None,
             earlier: list[tuple[float | None, str | None, datetime | None]] | None = None) -> tuple[str, str | None]:
    """One fact line for a lab value -> (line, "H" | "L" | None). Pure: tested without a database."""
    from app.clinical.labs import LAB_EDUCATION

    unit = (unit or "").strip()
    shown = value_text or (_g(value) if value is not None else "no value")
    parts = [f"- {name}: {shown} {unit}".rstrip() + "."]
    if ref_low is not None and ref_high is not None:
        parts.append(f"Normal range on the report: {_g(ref_low)} to {_g(ref_high)} {unit}".rstrip() + ".")
    elif ref_low is not None:
        parts.append(f"Normal on the report: {_g(ref_low)} {unit} or more".replace("  ", " ") + ".")
    elif ref_high is not None:
        parts.append(f"Normal on the report: up to {_g(ref_high)} {unit}".replace("  ", " ") + ".")
    else:
        parts.append("The report prints no normal range for it.")

    if check:
        parts.append("RECHECK: this reading cannot be right as read; it may have been misread from the paper.")
        return " ".join(parts), None

    out = (flag or "").upper()[:1] or None
    if out not in ("H", "L", "N"):
        out = None
    if value is not None and out is None:
        if ref_high is not None and value > ref_high:
            out = "H"
        elif ref_low is not None and value < ref_low:
            out = "L"
        elif ref_low is not None or ref_high is not None:
            out = "N"
    if out == "H":
        how = ""
        if value is not None and ref_high:
            how = f", about {round((value - ref_high) / ref_high * 100)}% above the top of the range"
            if value >= FAR_FACTOR * ref_high:
                how += "; far outside the usual range"
        parts.append(f"HIGH{how}.")
    elif out == "L":
        how = ""
        if value is not None and ref_low:
            how = f", about {round((ref_low - value) / ref_low * 100)}% below the bottom of the range"
            if value <= ref_low / FAR_FACTOR:
                how += "; far outside the usual range"
        parts.append(f"LOW{how}.")
    elif out == "N":
        parts.append("Within the normal range.")

    edu = LAB_EDUCATION.get(loinc or "")
    if edu:
        parts.append(f"What it measures: {edu['measures']}")
        if out == "H":
            parts.append(f"A high value can be seen when: {edu['high']}")
        elif out == "L":
            parts.append(f"A low value can be seen when: {edu['low']}")

    past = [(v, vt, at) for v, vt, at in (earlier or []) if v is not None or vt]
    if past:
        parts.append("Earlier results: " + ", ".join(f"{vt or _g(v)} on {_d(at)}" for v, vt, at in past[-4:]) + ".")
        last = past[-1][0]
        if value is not None and last is not None and last != 0:
            change = (value - last) / abs(last)
            parts.append("Compared with the last result it is "
                         + ("about the same." if abs(change) <= TREND_SAME else "higher." if change > 0 else "lower."))
    return " ".join(parts), (out if out in ("H", "L") else None)


def lab_report_brief(rows: list[Any], history: dict[str, list[Any]], *, when: datetime | None,
                     title: str | None) -> tuple[str, list[str]]:
    """Fact sheet for a checked lab report. rows are LabResult-like objects; history maps a test name to that
    person's earlier LabResult rows of the same test (oldest first, this report excluded)."""
    from app.clinical.lab_checks import check_rows

    marks = check_rows([(r.loinc_code, r.value, r.unit) for r in rows])
    lines, flagged, normal = [], [], 0
    for r, mark in zip(rows[:MAX_ROWS], marks):
        earlier = [(h.value, h.value_text, h.observed_at) for h in history.get(r.test_name, [])]
        line, out = lab_line(r.test_name, r.loinc_code, r.value, r.value_text, r.unit, r.ref_low, r.ref_high,
                             r.flag, mark, earlier)
        lines.append(line)
        if out:
            flagged.append(r.test_name)
        elif not mark:
            normal += 1
    head = (f"RECORD FACTS\nKind: lab report{' (' + title + ')' if title else ''}, dated {_d(when)}. "
            f"{len(rows)} values: {len(flagged)} outside the normal range, {normal} within it or with no range.")
    if len(rows) > MAX_ROWS:
        head += f" Only the first {MAX_ROWS} are listed below."
    # values outside the range first, so a cut-off answer still says what matters
    lines.sort(key=lambda s: 0 if (" HIGH" in s or " LOW" in s) else 1 if "RECHECK" in s else 2)
    return head + "\n" + "\n".join(lines), flagged


def prescription_brief(parsed: dict, *, when: datetime | None) -> str:
    """Fact sheet for a confirmed prescription (the parsed JSON after the person checked it)."""
    lines = [f"RECORD FACTS\nKind: prescription, confirmed by the person, dated {parsed.get('date') or _d(when)}."]
    doc = parsed.get("doctor") or {}
    if isinstance(doc, dict) and (doc.get("qualification") or doc.get("clinic")):
        lines.append("Written by a doctor" + (f" ({doc['qualification']})" if doc.get("qualification") else "")
                     + (f" at {doc['clinic']}" if doc.get("clinic") else "") + ".")
    dx = parsed.get("diagnosis")
    dx = ", ".join(map(str, dx)) if isinstance(dx, list) else (dx or "")
    if dx.strip():
        lines.append(f"Diagnosis written on it: {dx}.")
    meds = parsed.get("medications") or []
    lines.append(f"{len(meds)} medicines:")
    for m in meds[:MAX_ROWS]:
        name = " ".join(x for x in (m.get("name"), m.get("strength")) if x) or "unnamed"
        comp = ", ".join(f"{c.get('generic')} {c.get('strength') or ''}{c.get('unit') or ''}".strip()
                         for c in (m.get("composition") or []) if isinstance(c, dict) and c.get("generic"))
        freq = m.get("frequency") or {}
        when_txt = freq.get("label") if isinstance(freq, dict) else ""
        timing = str(m.get("timing") or "").replace("_", " ")
        days = m.get("duration_days")
        bits = [f"- {name}"]
        if comp:
            bits.append(f"contains {comp}")
        bits.append(f"take: {when_txt}" if when_txt else f"as written: {m.get('frequency_raw') or 'not read'}")
        if timing:
            bits.append(timing)
        if days:
            bits.append(f"for {days} days")
        if m.get("instructions"):
            bits.append(str(m["instructions"]))
        lines.append("; ".join(bits) + ".")
    for key, label in (("tests", "Tests written"), ("advice", "Advice written")):
        v = parsed.get(key)
        if isinstance(v, list) and v:
            lines.append(f"{label}: {', '.join(map(str, v))}.")
    if parsed.get("follow_up"):
        lines.append(f"Follow-up written: {parsed['follow_up']}.")
    for a in parsed.get("alerts") or []:
        if isinstance(a, dict) and a.get("text"):
            lines.append(f"ALERT: {a['text']}")
    return "\n".join(lines)


async def _rx_text(db: AsyncSession, cu: Any, rx: Any) -> str:
    """A confirmed prescription's fact sheet, with each medicine's price from the government lists when known."""
    text = prescription_brief(json.loads(cu.cipher.dec(rx.parsed_enc)), when=rx.created_at)
    try:
        from app.clinical import readout

        out = await readout.build(db, cu, f"rx:{rx.id}")
        extra = readout.rx_price_facts(out) if out else ""
    except Exception:
        log.exception("prescription prices for the brief failed")
        extra = ""
    return f"{text}\n{extra}" if extra else text


async def build_brief(db: AsyncSession, cu: Any, refs: list[str]) -> Brief | None:
    """The first reference that points at a checked record of this profile -> its brief. Unchecked readings
    (a lab report not yet reviewed, a prescription still a draft) are never explained: the values may be wrong."""
    from app.models import Document, LabResult, Prescription

    for ref in refs[:3]:
        kind, _, rid = str(ref).partition(":")
        if not rid:
            continue
        if kind == "doc":
            rows = list(await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id == rid)
                                         .order_by(LabResult.id)))
            if rows:
                doc = await db.get(Document, rid)
                names = {r.test_name for r in rows}
                hist: dict[str, list[Any]] = {}
                for h in await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.test_name.in_(names))
                                          .order_by(LabResult.observed_at)):
                    if h.document_id != rid and h.observed_at <= rows[0].observed_at:
                        hist.setdefault(h.test_name, []).append(h)
                title = doc.title if doc and doc.user_id == cu.id else None
                text, flagged = lab_report_brief(rows, hist, when=rows[0].observed_at, title=title)
                return Brief("lab_report", title or "Lab report", text, flagged, [ref])
            rx = await db.scalar(select(Prescription).where(Prescription.user_id == cu.id, Prescription.document_id == rid))
            if rx is not None and rx.status == "confirmed":
                return Brief("prescription", "Prescription", await _rx_text(db, cu, rx), [], [ref])
        elif kind == "rx":
            rx = await db.get(Prescription, rid)
            if rx is not None and rx.user_id == cu.id and rx.status == "confirmed":
                return Brief("prescription", "Prescription", await _rx_text(db, cu, rx), [], [ref])
        elif kind == "lab":
            lr = await db.get(LabResult, rid)
            if lr is None or lr.user_id != cu.id:
                continue
            hist_rows = [h for h in await db.scalars(select(LabResult).where(
                LabResult.user_id == cu.id, LabResult.test_name == lr.test_name).order_by(LabResult.observed_at))
                if h.id != lr.id and h.observed_at <= lr.observed_at]
            text, flagged = lab_report_brief([lr], {lr.test_name: hist_rows}, when=lr.observed_at, title=lr.test_name)
            return Brief("lab", lr.test_name, text.replace("Kind: lab report", "Kind: one lab result", 1), flagged, [ref])
    return None


def setup_message(model: str, brief: Brief, *, lang: str, voice_name: str | None = None,
                  speech_mode: str = "general") -> dict:
    """The first frame to Gemini for an explanation session."""
    inst = EXPLAIN_INSTRUCTION
    specific = lang not in ("auto", "app", "")
    if specific:
        lname = _LANG_NAMES.get(lang, lang)
        inst += (f"\n\nThe person's language is {lname} ({lang}). Speak, listen and answer ONLY in {lname}, even though the "
                 f"facts are written in English; keep medicine and test names as they are usually said in {lname}.")
    if speech_mode == "elderly":
        inst += ("\n\nSpeak slowly and warmly in simple everyday words, one value at a time, and pause between values. "
                 "Wait patiently while the person thinks.")
    inst += "\n\n" + brief.text
    gen: dict[str, Any] = {"responseModalities": ["AUDIO"]}
    if voice_name and voice_name.strip():
        gen["speechConfig"] = {"voiceConfig": {"prebuiltVoiceConfig": {"voiceName": voice_name.strip()}}}
    return {"setup": {
        "model": f"models/{model}",
        "generationConfig": gen,
        "systemInstruction": {"parts": [{"text": inst}]},
        "tools": [ANSWER_TOOL],
        "inputAudioTranscription": {"languageCodes": [_BCP.get(lang, lang)]} if specific else {},
        "outputAudioTranscription": {},
    }}


def kickoff_turn() -> str:
    return json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": KICKOFF}]}], "turnComplete": True}})


async def answer_about_record(account_id: str, profile_id: str | None, question: str, lang: str, brief: Brief,
                              history: list[dict]) -> dict[str, Any]:
    """The tool behind answer_health_question: the chat's checked answer, with the record attached."""
    from app.db import SessionLocal
    from app.llm.orchestrator import answer
    from app.llm.providers import full_cloud_allowed
    from app.security.auth import resolve_current_user
    from app.security.settings import cloud_allowed, get_settings_row

    question = (question or "").strip()
    if not question:
        return {"reply": "I did not catch a question."}
    use_lang = "en" if lang in ("auto", "app", "") else lang
    try:
        async with SessionLocal() as db:
            cu = await resolve_current_user(account_id, db, x_profile_id=profile_id)
            allow_full = await cloud_allowed(db, cu.account_id, "cloud_llm_full")
            allow_deid = await cloud_allowed(db, cu.account_id, "cloud_llm_deidentified")
            s_row = await get_settings_row(db, cu.account_id)
            pref = getattr(s_row, "model_pref", None) or "auto"
            if pref == "auto":
                pref = "gemini_fast"  # as Talk live (app/speech/gemini_live.py): a spoken turn needs a quick model
            full_cloud_allowed.set(True if pref in ("gemini", "gemini_fast") else allow_full)
            result = await answer(
                db, cu, question[:2000], lang=use_lang, history=history[-6:], allow_cloud=allow_deid,
                context=brief.text, hint_kind="report_question", model_pref=pref, live_mode=True,
                sos_enabled=bool(getattr(s_row, "sos_enabled", True)),
            )
            return {"reply": result.reply or "I could not check that just now.", "red_flag": result.red_flag,
                    "kind": result.kind, "model": result.model}
    except Exception:  # noqa: BLE001
        log.exception("record explain tool failed")
        return {"reply": "I could not check that just now. Please ask your doctor about it."}


async def connect(model: str, brief: Brief, *, lang: str, voice_name: str | None, speech_mode: str) -> LiveSession:
    import websockets

    from app.llm.gemini_host import gemini_ws_url, relay_headers

    key = get_settings().gemini_api_key
    if not key:
        raise RuntimeError("GEMINI_API_KEY not set")
    ws = await websockets.connect(f"{gemini_ws_url(LIVE_PATH)}?key={key}", max_size=8_000_000, open_timeout=20,
                                  additional_headers=relay_headers())
    session = LiveSession(ws=ws, mode="explain", lang=lang)
    await ws.send(json.dumps(setup_message(model, brief, lang=lang, voice_name=voice_name, speech_mode=speech_mode)))
    return session


async def serve(browser: Any, *, token: str, profile_id: str | None, connector=None) -> None:
    """Browser WebSocket <-> Gemini Live, explaining one record. The first browser frame is
    {"type": "start", "refs": ["doc:<id>"], "lang": "hi", "voice_name": "", "speech_mode": "general"}.
    Closes with 4401 (not signed in) or 4403 (no Gemini Live consent, or offline mode) before accepting."""
    from fastapi import HTTPException

    from app.db import SessionLocal
    from app.security.auth import authenticate_token
    from app.security.consent import active_purposes
    from app.security.settings import cloud_allowed, get_settings_row

    if not token:
        await browser.close(code=4401)
        return
    async with SessionLocal() as db:
        try:
            cu = await authenticate_token(token, db, x_profile_id=profile_id)
        except HTTPException:
            await browser.close(code=4401)
            return
        allowed = ("core_service" in await active_purposes(db, cu.account_id)
                   and await cloud_allowed(db, cu.account_id, "cloud_llm_live"))
        s_row = await get_settings_row(db, cu.account_id)
        sos_enabled = bool(getattr(s_row, "sos_enabled", True))
        speech_default = getattr(s_row, "speech_mode", None) or "general"
        account_id = cu.account_id
        if not allowed:
            await browser.close(code=4403)
            return
        await browser.accept()
        try:
            start = json.loads(await browser.receive_text())
        except (json.JSONDecodeError, RuntimeError):
            await browser.close(code=1003)
            return
        refs = [str(r) for r in (start.get("refs") or []) if isinstance(r, str)][:3]
        brief = await build_brief(db, cu, refs)
    lang = str(start.get("lang") or "en")
    if brief is None:
        await browser.send_json({"type": "error", "code": "not_checked",
                                 "message": "Check this record's values against the paper first, then listen."})
        await browser.close()
        return
    await browser.send_json({"type": "brief", "kind": brief.kind, "title": brief.title, "flagged": brief.flagged})
    model = get_settings().gemini_explain_live_model
    try:
        session = await (connector or connect)(
            model, brief, lang=lang, voice_name=(str(start.get("voice_name") or "").strip() or None),
            speech_mode=str(start.get("speech_mode") or speech_default))
    except Exception as e:  # noqa: BLE001
        log.warning("record explain connect failed: %s", e)
        await browser.send_json({"type": "error", "message": "Gemini Live did not connect. Try again in a minute."})
        await browser.close()
        return

    said: list[dict] = []           # this call's exchange, for the checked answer's history
    state: dict[str, Any] = {"recent_ai": "", "last_ai_at": 0.0, "spoken": "", "heard": "", "kicked": False}
    tasks: set[asyncio.Task] = set()

    async def from_browser() -> None:
        while True:
            msg = await browser.receive()
            if msg.get("type") == "websocket.disconnect":
                return
            if msg.get("bytes"):
                await session.send_audio(msg["bytes"])
            elif msg.get("text"):
                try:
                    cmd = json.loads(msg["text"])
                except json.JSONDecodeError:
                    continue
                if cmd.get("type") == "stop":
                    return
                if cmd.get("type") == "end":
                    await session.send_text_frame(json.dumps({"realtimeInput": {"audioStreamEnd": True}}))

    async def run_tool(call_id: str, name: str, question: str) -> None:
        try:
            await browser.send_json({"type": "processing", "question": question})
            out = await answer_about_record(account_id, profile_id, question, lang, brief, said)
            reply = str(out.get("reply") or "")
            said.extend([{"role": "user", "content": question}, {"role": "assistant", "content": reply}])
            state["recent_ai"] = f"{state['recent_ai']} {reply}"[-1500:]
            state["last_ai_at"] = time.monotonic()
            rf = out.get("red_flag")
            if isinstance(rf, dict) and rf.get("triggered"):
                await browser.send_json({"type": "red_flag", "text": "\n\n".join(rf.get("messages") or []) or reply,
                                         "safety": rf})
            await browser.send_json({"type": "answer", "question": question, "text": reply})
            await session.send_text_frame(tool_response(call_id, name, reply[:1500]))
        except asyncio.CancelledError:
            raise
        except Exception as e:  # noqa: BLE001
            log.warning("record explain tool turn failed: %s", e)

    async def from_gemini() -> None:
        async for ev in session.messages():
            if ev.audio:
                await browser.send_bytes(ev.audio)
                continue
            data = dict(ev.json or {})
            kind = data.get("type")
            text = str(data.get("text") or "")
            if kind == "ready" and not state["kicked"]:
                state["kicked"] = True
                await session.send_text_frame(kickoff_turn())
            if kind in ("interim", "final", "input_transcript") and text.strip():
                if (time.monotonic() - state["last_ai_at"] <= 2.5) and is_self_echo(text, state["recent_ai"]):
                    continue  # the speaker's own voice picked up by the microphone
                if session.blocked:
                    continue
            if kind == "final" and text.strip():
                state["heard"] = f"{state['heard']} {text.strip()}".strip()[-1500:]
                flag = emergency_for(text, lang) if sos_enabled else None
                if flag:
                    session.blocked = True
                    await browser.send_json(data)
                    await browser.send_json(flag)
                    await session.send_text_frame(emergency_turn(flag["text"]))
                    continue
            if kind == "output_transcript" and text.strip():
                state["spoken"] = f"{state['spoken']} {text.strip()}".strip()[-3000:]
                state["recent_ai"] = f"{state['recent_ai']} {text.strip()}"[-1500:]
                state["last_ai_at"] = time.monotonic()
            if kind == "turn_complete":
                if state["spoken"]:
                    if state["heard"]:
                        said.append({"role": "user", "content": state["heard"]})
                    said.append({"role": "assistant", "content": state["spoken"]})
                state["spoken"], state["heard"] = "", ""
            if kind == "tool_call":
                name = data.get("name") or "answer_health_question"
                question = str(data.get("question") or "")
                if session.blocked:
                    await session.send_text_frame(tool_response(
                        data.get("id") or "", name, "An emergency was already shown. Say only those instructions."))
                    continue
                flag = emergency_for(question, lang) if sos_enabled else None
                if flag:
                    session.blocked = True
                    await browser.send_json(flag)
                    await session.send_text_frame(tool_response(data.get("id") or "", name, flag["text"]))
                    continue
                t = asyncio.create_task(run_tool(data.get("id") or "", name, question))
                tasks.add(t)
                t.add_done_callback(tasks.discard)
                continue
            if data:
                await browser.send_json(data)

    b_task = asyncio.create_task(from_browser())
    g_task = asyncio.create_task(from_gemini())
    try:
        done, pending = await asyncio.wait({b_task, g_task}, return_when=asyncio.FIRST_COMPLETED)
        for t in pending:
            t.cancel()
        for t in done:
            exc = t.exception()
            if exc:
                log.info("record explain ended: %s: %s", type(exc).__name__, exc)
                if t is g_task:
                    try:
                        await browser.send_json({"type": "error", "message": f"Gemini Live disconnected ({type(exc).__name__})."})
                    except Exception:  # noqa: BLE001
                        pass
    finally:
        for t in list(tasks):
            t.cancel()
        closer = getattr(session.ws, "close", None)
        if closer:
            try:
                await closer()
            except Exception:  # noqa: BLE001
                pass
