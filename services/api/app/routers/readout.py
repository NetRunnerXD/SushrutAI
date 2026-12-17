"""The readout of a checked lab report or prescription, questions about it, and the price a person types from a strip.

    GET  /me/readout?ref=doc:<id> | rx:<id>     the readout (app/clinical/readout.py)
    POST /me/readout/ask                         a question about that record, answered with the record attached
    PUT  /me/readout/rx/{rx_id}/price            the MRP and pack size printed on one medicine's strip
"""
from __future__ import annotations

import json
from datetime import UTC, datetime

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field
from sqlalchemy.ext.asyncio import AsyncSession

from app.clinical import readout as ro
from app.db import get_db
from app.langs import LangCode
from app.llm.providers import ModelBusy, ProviderUnavailable, full_cloud_allowed
from app.models import Prescription
from app.security.auth import CurrentUser, current_user
from app.security.consent import active_purposes
from app.security.settings import cloud_allowed, get_settings_row

router = APIRouter(prefix="/me/readout", tags=["records"])

NOT_READY = ("Check this record's values against the paper first. A report or prescription is explained only after "
             "you have checked what was read from it.")


@router.get("")
async def get_readout(ref: str, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    out = await ro.build(db, cu, ref)
    if out is None:
        raise HTTPException(404, NOT_READY)
    return out


class Turn(BaseModel):
    role: str = Field(pattern="^(user|assistant)$")
    content: str = Field(max_length=4000)


class Ask(BaseModel):
    ref: str = Field(min_length=3, max_length=80)
    question: str = Field(min_length=1, max_length=2000)
    lang: LangCode = "en"
    history: list[Turn] = Field(default_factory=list, max_length=12)


@router.post("/ask")
async def ask(body: Ask, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """A question about one checked record. The record's facts (and, for a prescription, its prices) go with the
    question to the same checked answer the chat uses, so emergency words, consent and model choice work the same."""
    from app.llm.orchestrator import answer
    from app.speech.record_explain import build_brief

    if "core_service" not in await active_purposes(db, cu.account_id):
        raise HTTPException(403, "Please accept the privacy notice (core_service consent) first")
    brief = await build_brief(db, cu, [body.ref])
    if brief is None:
        raise HTTPException(404, NOT_READY)
    allow_deid = await cloud_allowed(db, cu.account_id, "cloud_llm_deidentified")
    allow_full = await cloud_allowed(db, cu.account_id, "cloud_llm_full")
    s_row = await get_settings_row(db, cu.account_id)
    full_cloud_allowed.set(allow_full)
    try:
        result = await answer(db, cu, body.question.strip(), lang=body.lang,
                              history=[h.model_dump() for h in body.history][-6:], allow_cloud=allow_deid,
                              context=brief.text, hint_kind="report_question",
                              model_pref=getattr(s_row, "model_pref", None) or "auto",
                              sos_enabled=bool(getattr(s_row, "sos_enabled", True)))
    except ProviderUnavailable as e:
        raise HTTPException(503, {"message": str(e), "hint": getattr(e, "hint", None),
                                  "busy": isinstance(e, ModelBusy)}) from e
    return {"reply": result.reply, "red_flag": result.red_flag, "citations": result.citations,
            "disclaimer": result.disclaimer, "structured": result.structured, "kind": result.kind,
            "model": result.model}


class PrintedPrice(BaseModel):
    index: int = Field(ge=0, le=60)
    mrp_inr: float | None = Field(default=None, gt=0, le=1_000_000)
    pack_size: float | None = Field(default=None, gt=0, le=10_000)


@router.put("/rx/{rx_id}/price")
async def set_printed_price(rx_id: str, body: PrintedPrice, cu: CurrentUser = Depends(current_user),
                            db: AsyncSession = Depends(get_db)):
    """The MRP printed on the person's own strip or bottle, for a medicine no official list prices (or to replace
    the official figure with what they actually paid). Both empty clears it."""
    rx = await db.get(Prescription, rx_id)
    if rx is None or rx.user_id != cu.id:
        raise HTTPException(404, "Not found")
    parsed = json.loads(cu.cipher.dec(rx.parsed_enc))
    meds = parsed.get("medications") or []
    if body.index >= len(meds):
        raise HTTPException(422, "No such medicine on this prescription")
    if body.mrp_inr is None and body.pack_size is None:
        meds[body.index].pop("printed_price", None)
    elif body.mrp_inr is None or body.pack_size is None:
        raise HTTPException(422, "Give both the MRP and how many tablets, capsules or ml the pack holds")
    else:
        meds[body.index]["printed_price"] = {"mrp_inr": round(body.mrp_inr, 2), "pack_size": body.pack_size,
                                             "entered_on": datetime.now(UTC).date().isoformat()}
    parsed["medications"] = meds
    rx.parsed_enc = cu.cipher.enc(json.dumps(parsed, ensure_ascii=False, default=str))
    await db.commit()
    return await ro.build(db, cu, f"rx:{rx.id}")
