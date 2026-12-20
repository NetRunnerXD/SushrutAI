"""Lab-report parsing and medical-image description.

Images stay on this device unless the person chose Gemini and gave the cloud_llm_full consent.
"""
from __future__ import annotations

import asyncio
import logging
import re
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.clinical.labs import parse_lab_report
from app.config import get_settings
from app.db import get_db
from app.llm.orchestrator import LANG_NAMES
from app.llm.providers import ProviderUnavailable, ollama
from app.models import Document, LabResult, Prescription
from app.models import _now
from app.ocr.images import MODALITY_PROMPT, doc_image_b64 as _doc_image_b64
from app.ocr.pipeline import load_image, load_pages
from app.routers.documents import read_document
from app.vision.screen import for_person, prompt_block, screen
from app.safety.disclaimer import disclaimer
from app.security.auth import CurrentUser, current_user
from app.security.consent import active_purposes
from app.langs import LangCode

router = APIRouter(tags=["reports"])
log = logging.getLogger("sushrut.reports")

LAB_PROMPT = """This is a medical laboratory report from India. Transcribe every test result line exactly as written,
one test per line, in the form:
TEST: <test name> <value> <unit> <reference range>
Copy numbers exactly. Do not add tests that are not printed. Do not interpret the results."""

SUPPORTED = {"chest_xray", "other_xray", "skin", "eye_fundus", "ct", "mri", "ultrasound", "ecg"}
# MedGemma-4B was trained on chest X-ray, dermatology, ophthalmology and histopathology images; CT/MRI/US/ECG
# single slices are described with an explicit low-confidence warning.
LOW_CONFIDENCE_MODALITIES = {"ct", "mri", "ultrasound", "ecg", "other_xray"}


class ReportIn(BaseModel):
    document_id: str
    save: bool = False  # values are saved only after the person checks them against the document (/confirm)


@router.post("/reports/parse")
async def parse_report(body: ReportIn, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    purposes = await active_purposes(db, cu.account_id)
    if "core_service" not in purposes:
        raise HTTPException(403, "Please accept the privacy notice first")
    doc = await _own_doc(db, cu, body.document_id)
    from app.llm.providers import full_cloud_allowed
    from app.security.settings import cloud_allowed, get_settings_row

    pref = (await get_settings_row(db, cu.account_id)).model_pref or "balanced"
    full_cloud_allowed.set(await cloud_allowed(db, cu.account_id, "cloud_llm_full"))

    header: dict = {}
    try:
        results, model, transcript, is_report = await read_report(
            read_document(cu, doc), doc.mime, pref,
            local_b64=lambda: _doc_image_b64(cu, db, body.document_id, max_side=1600), header=header)
    except ProviderUnavailable as e:
        raise HTTPException(503, e.hint) from e
    doc.extracted = [r.as_dict() for r in results]
    from app.clinical.health_tab import clean_lab_name, printed_date
    if not doc.title and (name := clean_lab_name(header.get("lab_name"))):
        doc.title = name
    if not doc.report_date and (day := printed_date(header.get("report_date"), today=_now().date())):
        doc.report_date = day
    if body.save and "history_storage" in purposes:
        doc.reviewed_at = _now()
        for r in results:
            db.add(LabResult(user_id=cu.id, document_id=doc.id, test_name=r.test_name, loinc_code=r.loinc_code,
                             value=r.value, value_text=r.value_text, unit=r.unit, ref_low=r.ref_low,
                             ref_high=r.ref_high, flag=r.flag))
    await db.commit()
    abnormal = [r for r in results if r.flag in ("H", "L")]
    return {
        "results": [r.as_dict() for r in results],
        "abnormal": [f"{r.display}: {r.value_text} {r.unit or ''} ({'high' if r.flag == 'H' else 'low'})"
                     for r in abnormal],
        "document_id": doc.id, "model": model, "saved": body.save and "history_storage" in purposes,
        "is_lab_report": is_report,
        "notice": "Values were read by a machine from your report — check them against the original. "
                  "Only a doctor can interpret what they mean for you.",
        "transcript": transcript,
    }


async def read_report(data: bytes, mime: str, model_pref: str = "balanced", *, local_b64=None,
                      header: dict | None = None) -> tuple[list, str, str, bool]:
    """Read a lab report from bytes in memory: (results, model, transcript, is_lab_report). Gemini reads every page
    when it is available (the caller sets full_cloud_allowed); otherwise the local reader reads the first page.
    `local_b64` optionally supplies the local reader's image (an awaitable factory); by default it is made from the
    bytes. `header`, when given, gets the lab's name and the date printed on the report. Shared by the app's /reports/parse and the Telegram bot, which never stores the file."""
    from app.llm.providers import doc_model_for
    from app.ocr.pipeline import preprocess

    s = get_settings()
    model = doc_model_for(model_pref, "lab_report")
    transcript = [""]
    is_report = True
    b64: list[str] = []

    async def _image() -> str:
        if local_b64 is not None:
            return (await local_b64())[0]
        import base64
        import io

        img = preprocess(await asyncio.to_thread(load_image, data, mime), max_side=1600)
        buf = io.BytesIO()
        img.save(buf, format="JPEG", quality=90)
        return base64.b64encode(buf.getvalue()).decode()

    async def read(m: str):
        if not b64:  # the local reader's contrast-adjusted copy, made only when it is needed
            b64.append(await _image())
        r = await ollama().chat(m, [{"role": "user", "content": LAB_PROMPT}], images=[b64[0]],
                                temperature=0.0, num_ctx=6144, num_predict=1500)
        transcript[0] = r.text
        return r
    try:
        results = []
        g = await gemini_lab_read_bytes(data, mime, header)
        if g is not None:
            results, g_model, transcript[0], is_report = g
            if results or not is_report:
                model = g_model
        if not results and is_report:
            results = parse_lab_report((await read(model)).text)
    except ProviderUnavailable:
        results = []
        if model == s.rx_vlm_model:
            raise
    if not results and is_report and model != s.rx_vlm_model:  # the faster reader failed or read nothing
        model = s.rx_vlm_model
        results = parse_lab_report((await read(model)).text)
    return results, model, transcript[0], is_report


def merge_lab_pages(raws: list[dict]) -> dict:
    """One answer from the per-page reads of a multi-page report: tests in page order, a test printed twice
    (a repeated summary table, a header carried over) kept once, the patient's age and sex from the first page
    that shows them, and a lab report if any page is one."""
    tests, seen = [], set()
    out: dict = {"is_lab_report": False, "patient_age_years": None, "patient_sex": None, "lab_name": None, "report_date": None}
    for page, raw in enumerate(raws, 1):
        raw = raw if isinstance(raw, dict) else {}
        out["is_lab_report"] = out["is_lab_report"] or bool(raw.get("is_lab_report", True))
        for k in ("patient_age_years", "patient_sex", "lab_name", "report_date"):
            out[k] = out[k] or raw.get(k) or None
        for r in raw.get("tests") or []:
            if not isinstance(r, dict):
                continue
            key = tuple(" ".join(str(r.get(f) or "").lower().split()) for f in ("name", "result", "unit"))
            if not key[0] or key in seen:
                continue
            seen.add(key)
            tests.append({**r, "page": page})
    out["tests"] = tests
    return out


async def gemini_lab_read(cu: CurrentUser, doc: Document, header: dict | None = None) -> tuple[list, str, str, bool] | None:
    """(results, model, transcript, is_lab_report) from structured reads of every page of the original (up to
    MAX_PDF_PAGES) by the Gemini vision model, or None when it is unavailable. `header`, when given, gets the lab's
    name and the date printed on the report."""
    from app.llm import gemini_vision as gv

    if not gv.available():
        return None
    return await gemini_lab_read_bytes(read_document(cu, doc), doc.mime, header)


async def gemini_lab_read_bytes(data: bytes, mime: str, header: dict | None = None) -> tuple[list, str, str, bool] | None:
    """gemini_lab_read on bytes in memory (the Telegram bot keeps no Document)."""
    from app.clinical.labs import LAB_PROMPT_STRUCTURED, LAB_SCHEMA, LAB_SYSTEM, parse_lab_rows
    from app.llm import gemini_vision as gv

    if not gv.available():
        return None
    try:
        pages = await asyncio.to_thread(load_pages, data, mime)
        gate = asyncio.Semaphore(3)  # a few pages at a time keeps a long report inside the per-minute limit

        async def read_page(p):
            async with gate:
                return await gv.read_json(LAB_PROMPT_STRUCTURED, gv.image_b64(p, max_side=2400), LAB_SCHEMA,
                                          system=LAB_SYSTEM, max_tokens=8192)
        reads = await asyncio.gather(*(read_page(p) for p in pages))
    except ProviderUnavailable as e:
        log.warning("Gemini lab read failed (%s); using the local reader", e)
        return None
    model = reads[0][1]
    raw = merge_lab_pages([r[0] for r in reads])
    rows = raw["tests"]
    if header is not None:
        header.update(lab_name=raw.get("lab_name"), report_date=raw.get("report_date"))
    age = raw.get("patient_age_years") or None
    results = parse_lab_rows(rows, sex=raw.get("patient_sex") or None, age_years=float(age) if age else None)
    transcript = "\n".join(f"TEST: {r.get('name', '')} {r.get('result', '')} {r.get('unit', '')} {r.get('reference_range', '')}".rstrip()
                           for r in rows)
    return results, model, transcript, raw["is_lab_report"]


@router.get("/reports/labs")
async def list_labs(loinc: str | None = None, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    q = select(LabResult).where(LabResult.user_id == cu.id)
    if loinc:
        q = q.where(LabResult.loinc_code == loinc)
    return [{"id": r.id, "test_name": r.test_name, "loinc_code": r.loinc_code, "value": r.value, "unit": r.unit,
             "ref_low": r.ref_low, "ref_high": r.ref_high, "flag": r.flag, "observed_at": r.observed_at}
            for r in await db.scalars(q.order_by(LabResult.observed_at))]


class ImageIn(BaseModel):
    document_id: str
    question: str = Field("", max_length=500)
    lang: LangCode = "en"


@router.post("/images/analyze")
async def analyze_image(body: ImageIn, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    if "core_service" not in await active_purposes(db, cu.account_id):
        raise HTTPException(403, "Please accept the privacy notice first")
    if (g := await _gemini_image(cu, db, body)) is not None:
        if g.get("supported"):
            await _remember_scan(db, cu, body.document_id, g)
        return g
    b64, doc = await _doc_image_b64(cu, db, body.document_id, max_side=896)
    s = get_settings()
    from app.llm.providers import full_cloud_allowed, gemini, gemini_model_for
    from app.security.settings import cloud_allowed, get_settings_row

    pref = (await get_settings_row(db, cu.account_id)).model_pref or "balanced"
    allow_full = await cloud_allowed(db, cu.account_id, "cloud_llm_full")
    full_cloud_allowed.set(allow_full)

    async def _vision(prompt_text: str, *, num_predict: int, temp: float = 0.0):
        try:
            res = await ollama().chat(s.vlm_model, [{"role": "user", "content": prompt_text}], images=[b64],
                                      temperature=temp, num_ctx=4096, num_predict=num_predict)
            return res.text, s.vlm_model
        except ProviderUnavailable:
            if gemini().available:
                res = await gemini().chat(s.gemini_fast_model, [{"role": "user", "content": prompt_text}], images=[b64],
                                          temperature=temp, num_predict=num_predict)
                return res.text, res.model
            raise

    try:
        mod_text, _ = await _vision(MODALITY_PROMPT, num_predict=8, temp=0.0)
    except ProviderUnavailable as e:
        raise HTTPException(503, e.hint) from e
    modality = re.sub(r"[^a-z_]", "", mod_text.strip().lower().split()[0] if mod_text.strip() else "other")
    if modality in ("lab_report", "prescription", "document"):
        return {"modality": modality, "supported": False,
                "message": "This looks like a document. Use 'Prescriptions' or lab-report upload to read it."}
    if modality not in SUPPORTED:
        return {"modality": modality, "supported": False,
                "message": "SushrutAI can only describe medical images such as X-rays or skin photos."}
    lang = LANG_NAMES.get(body.lang, "English")
    # a dedicated screening model looks first, on the original image (MedGemma gets a contrast-adjusted copy)
    sc = None
    try:
        sc = await asyncio.wait_for(
            screen(load_image(read_document(cu, doc), doc.mime), modality),
            timeout=60.0,
        )
    except Exception:  # noqa: BLE001 — never block X-ray analysis if local screening stalls
        log.warning("local screening timed out or failed for modality=%s; continuing with vision model", modality)
        sc = None
    band_ctx = ""
    if sc and sc.get("flagged"):
        bands = "; ".join(f"{f['plain_en'].split(' — ')[0]} ({f['band']} confidence)" for f in sc["flagged"])
        band_ctx = f" Screening confidence bands: {bands}. Explain these confidence levels simply."
    prompt = (f"You are helping a patient in India understand a medical image ({modality.replace('_', ' ')}). "
              "Describe what is visible in plain language, mention any areas that look unusual, and say clearly "
              "that only a radiologist or specialist can give a diagnosis. Do not state a definitive diagnosis, "
              "do not recommend medicines. Keep it under 150 words. "
              f"Answer in {lang}." + prompt_block(sc) + band_ctx + (f" The patient asks: {body.question}" if body.question else ""))
    try:
        desc_text, used_model = await _vision(prompt, num_predict=400, temp=0.2)
    except ProviderUnavailable as e:
        raise HTTPException(503, e.hint) from e
    warn = ("MedGemma-4B has limited training on this image type; treat this description as very uncertain."
            if (used_model == s.vlm_model and modality in LOW_CONFIDENCE_MODALITIES) else None)
    return {"modality": modality, "supported": True, "description": desc_text.strip(), "low_confidence_warning": warn,
            "screening": for_person(sc, body.lang),
            "model": used_model, "advice": "Please get this image reviewed by a radiologist or specialist.",
            "disclaimer": disclaimer(body.lang)}


async def _gemini_image(cu: CurrentUser, db: AsyncSession, body: ImageIn) -> dict | None:
    """One Gemini read gives the image type, a plain summary and each finding with the model's confidence and an
    approximate box (app/vision/gemini_xray.py). On chest films the local screening model runs after it as a second
    opinion. None when Gemini is unavailable or fails: the local MedGemma path then answers."""
    from app.llm import gemini_vision as gv
    from app.vision import gemini_xray as gx

    if not gv.available():
        return None
    doc = await _own_doc(db, cu, body.document_id)
    img = await asyncio.to_thread(load_image, read_document(cu, doc), doc.mime)
    try:
        raw, model, ms = await gx.read(img, LANG_NAMES.get(body.lang, "English"), body.question,
                                        told_scan=doc.kind in ("xray", "ct", "mri", "skin"))
    except ProviderUnavailable as e:
        log.warning("Gemini image read failed (%s); using the local reader", e)
        return None
    modality = raw.get("modality") or "other"
    if modality in ("lab_report", "prescription", "document"):
        return {"modality": modality, "supported": False,
                "message": "This looks like a document. Use 'Prescriptions' or lab-report upload to read it."}
    if modality not in SUPPORTED:
        return {"modality": modality, "supported": False,
                "message": "SushrutAI can only describe medical images such as X-rays or skin photos."}
    sc = None
    if modality == "chest_xray":  # the dedicated chest model, as a second opinion on the same film
        try:
            # findings only: the boxes come from the Gemini read, so the slow heat maps are not drawn
            sc = await asyncio.wait_for(screen(img, modality, pictures=False), timeout=30.0)
        except Exception:  # noqa: BLE001 — never block the read on local screening
            log.warning("local screening timed out or failed; showing the Gemini read alone")
    items = gx.findings(raw, sc)
    pics = await asyncio.to_thread(lambda: [gx.render(img, items, focus=i) for i in range(len(items))])
    return {
        "modality": modality, "supported": True, "description": str(raw.get("summary") or "").strip(),
        "body_part": raw.get("body_part") or "", "view": raw.get("view") or "",
        "image_quality": raw.get("image_quality") or "good",
        "low_confidence_warning": None,
        "findings": [{"key": f["category"], "text": f["plain"] or f["label"], "label": f["label"],
                      "location": f["location"], "confidence": f["confidence"], "band": f["band"],
                      "urgent": f["urgent"], "screen_agrees": f["screen_agrees"], "overlay": pic,
                      "box_2d": f["box_2d"],  # the phone app draws its own boxes on the film it holds
                      "region": "approx" if pic else None}
                     for f, pic in zip(items, pics)],
        "none_found": not items,
        "screening": for_person(sc, body.lang),
        "model": model, "ms": ms, "advice": "Please get this image reviewed by a radiologist or specialist.",
        "disclaimer": disclaimer(body.lang),
    }


async def _remember_scan(db: AsyncSession, cu: CurrentUser, doc_id: str, g: dict) -> None:
    """Keep what kind of image this was and whether anything was found, so the Health tab's paper list can say
    "Chest X-ray" and "No problems seen" without reading the image again. Nothing else from the read is kept."""
    doc = await _own_doc(db, cu, doc_id)
    doc.extracted = [{"scan": True, "modality": g.get("modality"), "body_part": g.get("body_part") or None,
                      "none_found": bool(g.get("none_found")), "findings": len(g.get("findings") or [])}]
    await db.commit()


# ---------------------------------------------------------------- report library, review, delete
class ReviewedValue(BaseModel):
    test_name: str = Field(min_length=1, max_length=120)
    loinc_code: str | None = Field(None, max_length=12)
    value: float | None = None
    value_text: str | None = Field(None, max_length=60)
    unit: str | None = Field(None, max_length=30)
    ref_low: float | None = None
    ref_high: float | None = None


class ConfirmIn(BaseModel):
    results: list[ReviewedValue] = Field(max_length=200)
    report_date: str | None = None  # YYYY-MM-DD printed on the report (defaults to the upload day)
    title: str | None = Field(None, max_length=120)


def _flag(v: ReviewedValue) -> str | None:
    if v.value is None or (v.ref_low is None and v.ref_high is None):
        return None
    return "L" if v.ref_low is not None and v.value < v.ref_low else "H" if v.ref_high is not None and v.value > v.ref_high else "N"


async def _own_doc(db: AsyncSession, cu: CurrentUser, doc_id: str) -> Document:
    doc = await db.get(Document, doc_id)
    if doc is None or doc.user_id != cu.id:
        raise HTTPException(404, "Not found")
    return doc


@router.get("/reports/library")
async def library(cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Every uploaded document with what was read from it: reports (values, abnormal count, reviewed or not),
    prescriptions and scans. Newest first."""
    docs = list(await db.scalars(select(Document).where(Document.user_id == cu.id).order_by(Document.uploaded_at.desc())))
    labs = list(await db.scalars(select(LabResult).where(LabResult.user_id == cu.id)))
    rx = {p.document_id for p in await db.scalars(select(Prescription).where(Prescription.user_id == cu.id)) if p.document_id}
    by_doc: dict[str, list[LabResult]] = {}
    for lr in labs:
        if lr.document_id:
            by_doc.setdefault(lr.document_id, []).append(lr)
    out = []
    for d in docs:
        rows = by_doc.get(d.id, [])
        pending = d.extracted or []
        out.append({
            "id": d.id, "kind": d.kind, "mime": d.mime, "uploaded_at": d.uploaded_at, "report_date": d.report_date,
            "title": d.title, "reviewed": d.reviewed_at is not None or bool(rows),
            "values": len(rows) or len(pending),
            "abnormal": sum(r.flag in ("H", "L") for r in rows) if rows else sum((p.get("flag") in ("H", "L")) for p in pending),
            "abnormal_names": [r.test_name for r in rows if r.flag in ("H", "L")][:4],
            "in_prescriptions": d.id in rx,
        })
    return out


@router.get("/reports/{doc_id}")
async def get_report(doc_id: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """A report for review: the saved values if checked already, else the values read from it (not yet saved)."""
    doc = await _own_doc(db, cu, doc_id)
    rows = list(await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id == doc_id)))
    values = ([{"test_name": r.test_name, "loinc_code": r.loinc_code, "value": r.value, "value_text": r.value_text, "unit": r.unit,
                "ref_low": r.ref_low, "ref_high": r.ref_high, "flag": r.flag} for r in rows] if rows else (doc.extracted or []))
    return {"id": doc.id, "kind": doc.kind, "mime": doc.mime, "uploaded_at": doc.uploaded_at, "title": doc.title,
            "report_date": doc.report_date, "reviewed": doc.reviewed_at is not None or bool(rows), "values": values}


@router.post("/reports/{doc_id}/confirm")
async def confirm_report(doc_id: str, body: ConfirmIn, cu: CurrentUser = Depends(current_user),
                         db: AsyncSession = Depends(get_db)):
    """Save the values the person checked (and corrected) against the document. Replaces earlier values of this
    report, so it can be re-reviewed any time."""
    from datetime import date as _date
    from datetime import datetime as _dt

    purposes = await active_purposes(db, cu.account_id)
    if "history_storage" not in purposes:
        raise HTTPException(403, "Saving reports needs the 'save my health history' choice in Privacy")
    doc = await _own_doc(db, cu, doc_id)
    day = None
    if body.report_date:
        try:
            day = _date.fromisoformat(body.report_date)
        except ValueError:
            raise HTTPException(422, "report_date must be YYYY-MM-DD") from None
    from sqlalchemy import delete
    await db.execute(delete(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id == doc_id))
    observed = _dt.combine(day, _dt.min.time()) if day else doc.uploaded_at
    for v in body.results:
        db.add(LabResult(user_id=cu.id, document_id=doc.id, test_name=v.test_name.strip(), loinc_code=v.loinc_code, value=v.value,
                         value_text=v.value_text or (f"{v.value:g}" if v.value is not None else None), unit=v.unit,
                         ref_low=v.ref_low, ref_high=v.ref_high, flag=_flag(v), observed_at=observed))
    doc.report_date, doc.title, doc.reviewed_at = day, (body.title or doc.title), _now()
    doc.extracted = [v.model_dump() | {"flag": _flag(v)} for v in body.results]
    await db.commit()
    return {"saved": len(body.results), "abnormal": sum(_flag(v) in ("H", "L") for v in body.results)}


@router.delete("/reports/{doc_id}", status_code=204)
async def delete_report(doc_id: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Delete a paper: the file and what was read from it (a lab report's values, a prescription's reading). Medicines
    saved from a prescription stay, with their reminders: deleting a photo must never stop someone's medicines.
    They are stopped one by one on their own pages."""
    from sqlalchemy import delete, update

    from app.models import Medication

    # "rx-<id>" is how the Health tab lists a prescription with no stored photo
    doc = None if doc_id.startswith("rx-") else await _own_doc(db, cu, doc_id)
    which = Prescription.document_id == doc_id if doc else Prescription.id == doc_id.removeprefix("rx-")
    rxs = list(await db.scalars(select(Prescription).where(Prescription.user_id == cu.id, which)))
    if doc is None and not rxs:
        raise HTTPException(404, "Not found")
    for rx in rxs:
        await db.execute(update(Medication).where(Medication.user_id == cu.id, Medication.prescription_item_id.like(f"{rx.id}:%"))
                         .values(prescription_item_id=None))
        await db.delete(rx)
    if doc is not None:
        await db.execute(delete(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id == doc_id))
        (get_settings().storage_dir / doc.object_key).unlink(missing_ok=True)
        await db.delete(doc)
    await db.commit()
