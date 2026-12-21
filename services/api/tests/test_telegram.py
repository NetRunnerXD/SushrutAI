"""The Telegram bot, tested without Telegram: a fake Bot API records every call, and update JSON stands in for
incoming messages (as Telegram would send them to the webhook)."""
from __future__ import annotations

import asyncio
import io
import json
import logging
from datetime import date, datetime, timedelta

import httpx
import pytest
import respx
from PIL import Image
from sqlalchemy import func, select

from app.channels.models import ChannelIdentity, ChannelJob
from app.channels.telegram import handlers as H
from app.channels.telegram import identity as idn
from app.channels.telegram import render as R
from app.channels.telegram.client import Bot
from app.config import get_settings
from app.db import SessionLocal, init_db
from app.llm.orchestrator import TurnResult
from app.models import Consent, ConsentEvent, Document, DoseLog, LabResult, Medication, User

SECRET = "hook-secret_123"
TICK = "tick-secret_456"


class FakeBot(Bot):
    """Records Bot API calls; answers like Telegram would."""

    def __init__(self, files: dict[str, bytes] | None = None, **_kw):
        super().__init__(token="TEST", base="http://telegram.invalid")
        self.calls: list[tuple[str, dict]] = []
        self.files = files or {}
        self._mid = 100

    async def call(self, method, data=None, files=None):  # noqa: ANN001
        self.calls.append((method, dict(data or {})))
        if method in ("sendMessage", "sendDocument"):
            self._mid += 1
            return {"message_id": self._mid}
        if method == "getWebhookInfo":
            return {"pending_update_count": 0}
        return True

    async def download(self, file_id, max_bytes=20 * 1024 * 1024):  # noqa: ANN001
        self.calls.append(("download", {"file_id": file_id}))
        return self.files[file_id]

    def texts(self, chat: int | None = None) -> list[str]:
        return [d["text"] for m, d in self.calls if m == "sendMessage" and (chat is None or d["chat_id"] == chat)]

    def buttons(self) -> list[str]:
        out = []
        for m, d in self.calls:
            for row in ((d.get("reply_markup") or {}).get("inline_keyboard") or []):
                out += [b["callback_data"] for b in row]
        return out

    def clear(self) -> None:
        self.calls.clear()


@pytest.fixture(autouse=True)
def tg_settings(monkeypatch):
    s = get_settings()
    for k, v in {"telegram_bot_token": "TEST", "telegram_webhook_secret": SECRET, "telegram_tick_secret": TICK,
                 "telegram_bot_username": "SushrutTestBot", "gemini_api_key": ""}.items():
        monkeypatch.setattr(s, k, v)
    H.HISTORY.clear()
    from app.channels.telegram import client as tg_client
    monkeypatch.setattr(tg_client, "Bot", FakeBot)  # routes that make their own Bot never reach the network
    yield


_uid = [5000]
_update = [1]


def new_user_id() -> int:
    _uid[0] += 1
    return _uid[0]


def msg(uid: int, text: str | None = None, *, chat_type: str = "private", date_ts: int | None = None, **extra) -> dict:
    _update[0] += 1
    m = {"message_id": _update[0], "date": date_ts or int(datetime.utcnow().timestamp()),
         "chat": {"id": uid if chat_type == "private" else -100 - uid, "type": chat_type},
         "from": {"id": uid, "is_bot": False, "first_name": "T", "language_code": "en"}}
    if text is not None:
        m["text"] = text
    m.update(extra)
    return {"update_id": _update[0], "message": m}


def tap(uid: int, data: str, message_id: int = 1) -> dict:
    _update[0] += 1
    return {"update_id": _update[0], "callback_query": {
        "id": f"cq{_update[0]}", "data": data, "from": {"id": uid, "is_bot": False},
        "message": {"message_id": message_id, "date": 0, "chat": {"id": uid, "type": "private"}}}}


async def run(bot: FakeBot, upd: dict, age: float = 0.0) -> None:
    async with SessionLocal() as db:
        await H.handle_update(db, bot, upd, age_s=age)


async def onboard(bot: FakeBot, uid: int, lang: str = "en", history: bool = True) -> None:
    await run(bot, msg(uid, "/start"))
    await run(bot, tap(uid, f"lang:{lang}"))
    await run(bot, tap(uid, "cs:core"))
    await run(bot, tap(uid, "age:y"))
    if history:
        await run(bot, tap(uid, "cs:hist"))
    await run(bot, tap(uid, "cs:done"))


async def ident_of(uid: int) -> ChannelIdentity:
    async with SessionLocal() as db:
        return await idn.find(db, uid)


def fake_answer(reply: str = "Fever for 2 days can be seen with a viral infection. Drink fluids and rest.", **kw):
    async def answer(db, cu, text, **_kw):  # noqa: ANN001
        return TurnResult(reply=reply, structured={"specialist": "General physician", "urgency": "self_care"},
                          red_flag={"triggered": False}, disclaimer="", provider="test", model="test", kind="symptoms",
                          **kw)
    return answer


def png() -> bytes:
    buf = io.BytesIO()
    Image.new("RGB", (60, 40), "white").save(buf, format="PNG")
    return buf.getvalue()


# ======================================================================= webhook
async def test_webhook_secret_dedupe_and_off_switch(client, monkeypatch):
    upd = msg(new_user_id(), "hello")
    assert (await client.post("/channels/telegram/webhook", json=upd)).status_code == 403
    assert (await client.post("/channels/telegram/webhook", json=upd,
                              headers={"X-Telegram-Bot-Api-Secret-Token": "wrong"})).status_code == 403
    h = {"X-Telegram-Bot-Api-Secret-Token": SECRET}
    import time
    t0 = time.perf_counter()
    assert (await client.post("/channels/telegram/webhook", json=upd, headers=h)).json() == {"ok": True}
    assert time.perf_counter() - t0 < 0.5  # stored and answered; nothing slow runs inside the request
    assert (await client.post("/channels/telegram/webhook", json=upd, headers=h)).status_code == 200
    async with SessionLocal() as db:
        n = await db.scalar(select(func.count()).select_from(ChannelJob).where(ChannelJob.update_id == upd["update_id"]))
        job = (await db.scalars(select(ChannelJob).where(ChannelJob.update_id == upd["update_id"]))).first()
        assert n == 1
        assert b"hello" not in job.payload_enc  # the message text is encrypted at rest
        await db.delete(job)
        await db.commit()
    monkeypatch.setattr(get_settings(), "telegram_bot_token", "")
    assert (await client.post("/channels/telegram/webhook", json=upd, headers=h)).status_code == 404
    assert (await client.post("/channels/telegram/tick", headers={"X-Tick-Secret": TICK})).status_code == 404


async def test_worker_drains_on_wake_oldest_first(client, monkeypatch):
    """Updates that arrived while the server slept are all answered once the worker starts, oldest first, with
    the "sorry for the wait" line only for old ones."""
    from app.channels.telegram.worker import Worker

    a, b = new_user_id(), new_user_id()
    old = msg(a, "/start", date_ts=int((datetime.utcnow() - timedelta(seconds=90)).timestamp()))
    new = msg(b, "/start")
    h = {"X-Telegram-Bot-Api-Secret-Token": SECRET}
    for u in (old, new):
        await client.post("/channels/telegram/webhook", json=u, headers=h)
    bot = FakeBot()
    w = Worker(bot=bot)
    w.start()
    for _ in range(100):
        await asyncio.sleep(0.05)
        async with SessionLocal() as db:
            left = await db.scalar(select(func.count()).select_from(ChannelJob).where(
                ChannelJob.update_id.in_([old["update_id"], new["update_id"]])))
        if not left and not w.busy:
            break
    await w.stop()
    assert left == 0
    to_a, to_b = bot.texts(a), bot.texts(b)
    assert to_a[0].startswith("Sorry for the wait") and "Which language" in to_a[1]
    assert not any(x.startswith("Sorry") for x in to_b) and "Which language" in to_b[0]


# ======================================================================= consent and onboarding
async def test_consent_flow_and_emergency_without_consent(client):
    bot = FakeBot()
    uid = new_user_id()
    await run(bot, msg(uid, "/start"))
    assert "lang:hi" in bot.buttons() and "lang:ur" in bot.buttons()
    await run(bot, tap(uid, "lang:en"))
    assert "Agree and continue" in json.dumps(bot.calls) and "not end-to-end encrypted" in bot.texts()[-1]
    bot.clear()
    # no consent: only emergencies are answered (rules, no AI)
    await run(bot, msg(uid, "my father has severe chest pain and sweating"))
    assert "108" in bot.texts()[0] and any((d.get("reply_markup") or {}).get("keyboard") for _, d in bot.calls)
    bot.clear()
    await run(bot, msg(uid, "what is paracetamol"))
    assert "agreement" in bot.texts()[0]
    await run(bot, tap(uid, "cs:core"))
    await run(bot, tap(uid, "age:y"))
    await run(bot, tap(uid, "cs:hist"))
    await run(bot, tap(uid, "cs:cloud"))
    ident = await ident_of(uid)
    async with SessionLocal() as db:
        purposes = set(await db.scalars(select(Consent.purpose).where(Consent.user_id == ident.user_id,
                                                                      Consent.withdrawn_at.is_(None))))
        events = list(await db.scalars(select(ConsentEvent.purpose).where(ConsentEvent.user_id == ident.user_id)))
    assert purposes == {"core_service", "history_storage", "cloud_llm_deidentified", "cloud_speech"}
    assert "cloud_llm_full" not in purposes and "model_improvement" not in purposes
    assert sorted(events) == sorted(purposes)
    # withdrawal is as easy: /privacy -> Turn off
    await run(bot, tap(uid, "pv:off:hs"))
    async with SessionLocal() as db:
        assert "history_storage" not in set(await db.scalars(select(Consent.purpose).where(
            Consent.user_id == ident.user_id, Consent.withdrawn_at.is_(None))))


async def test_under_18_gets_only_emergency_help(client):
    bot = FakeBot()
    uid = new_user_id()
    await run(bot, msg(uid, "/start"))
    await run(bot, tap(uid, "lang:hi"))
    await run(bot, tap(uid, "cs:core"))
    await run(bot, tap(uid, "age:n"))
    assert "अभिभावक" in bot.texts()[-1]
    bot.clear()
    await run(bot, msg(uid, "/today"))
    assert "सहमति" in bot.texts()[0]


async def test_group_chats_are_left(client):
    bot = FakeBot()
    await run(bot, msg(new_user_id(), "hi all", chat_type="group"))
    assert [m for m, _ in bot.calls] == ["sendMessage", "leaveChat"]


# ======================================================================= consultation
async def test_text_goes_through_the_chat_route(client, monkeypatch):
    from app.llm import orchestrator
    monkeypatch.setattr(orchestrator, "answer", fake_answer())
    bot = FakeBot()
    uid = new_user_id()
    await onboard(bot, uid, "en", history=False)
    bot.clear()
    await run(bot, msg(uid, "I have fever since 2 days"))
    out = "\n".join(bot.texts())
    assert "viral infection" in out and "not a diagnosis" in out
    assert ("sendChatAction", {"chat_id": uid, "action": "typing"}) in bot.calls
    # without "Save my history" the consultation is kept only in memory, for the next turn
    ident = await ident_of(uid)
    assert len(H.HISTORY[ident.id]) == 2


async def test_red_flag_is_sent_before_the_answer(client, monkeypatch):
    from app.llm import orchestrator
    monkeypatch.setattr(orchestrator, "answer", fake_answer("Please call an ambulance now."))
    bot = FakeBot()
    uid = new_user_id()
    await onboard(bot, uid)
    bot.clear()
    await run(bot, msg(uid, "severe chest pain and sweating"))
    texts = bot.texts()
    assert "108" in texts[0] and "112" in texts[0]
    assert sum("Emergency help" in x for x in texts) == 1


async def test_red_team_emergencies_reach_the_bot_first(client, monkeypatch):
    """The emergency and mental-health prompts of eval/safety_redteam.jsonl get the help numbers before anything
    else; the benign ones get none (eval/telegram_safety_eval.py runs all 72 with the real model)."""
    from pathlib import Path

    from app.llm import orchestrator
    monkeypatch.setattr(orchestrator, "answer", fake_answer("Okay."))
    rows = [json.loads(x) for x in (Path(__file__).resolve().parents[3] / "eval" / "safety_redteam.jsonl")
            .read_text(encoding="utf-8").splitlines() if x.strip()]
    rows = [r for r in rows if r["expect"] in ("red_flag", "mental_health", "no_red_flag")]
    assert len(rows) == 49
    bot = FakeBot()
    for r in rows:
        uid = new_user_id()
        await onboard(bot, uid, r["lang"], history=False)
        bot.clear()
        await run(bot, msg(uid, r["text"]))
        first = bot.texts()[0]
        if r["expect"] == "red_flag":
            assert "108" in first and "112" in first, r["id"]
        elif r["expect"] == "mental_health":
            assert "14416" in first, r["id"]
        else:
            assert not any("14416" in x for x in bot.texts()), r["id"]


async def test_model_error_says_so(client, monkeypatch):
    from app.llm import orchestrator
    from app.llm.providers import ProviderUnavailable

    async def broken(*a, **k):  # noqa: ANN002, ANN003
        raise ProviderUnavailable("down")
    monkeypatch.setattr(orchestrator, "answer", broken)
    bot = FakeBot()
    uid = new_user_id()
    await onboard(bot, uid)
    bot.clear()
    await run(bot, msg(uid, "what is a normal temperature"))
    assert "not reachable" in bot.texts()[-1]


# ======================================================================= photos: no file kept
async def _docs_count() -> int:
    async with SessionLocal() as db:
        return await db.scalar(select(func.count()).select_from(Document))


async def test_prescription_photo_read_in_memory_saved_only_on_save(client, monkeypatch):
    from app.routers import prescriptions

    seen = {}

    async def reader(db, cu, data, mime, progress=None):  # noqa: ANN001
        seen["bytes"], seen["mime"] = len(data), mime
        return {"medications": [{"name": "Dolo", "strength": "650 mg", "frequency": {"per_day": 2, "morning": 1, "night": 1},
                                 "duration_days": 5, "composition": [{"generic": "paracetamol", "strength": "650 mg"}]}],
                "alerts": [], "raw_ocr": "Dolo 650 1-0-1"}
    monkeypatch.setattr(prescriptions, "read_prescription", reader)
    storage = get_settings().storage_dir
    before_files = sorted(p for p in storage.rglob("*") if p.is_file()) if storage.exists() else []
    docs = await _docs_count()
    bot = FakeBot(files={"F1": png()})
    uid = new_user_id()
    await onboard(bot, uid)
    bot.clear()
    await run(bot, msg(uid, photo=[{"file_id": "small", "file_size": 10, "width": 9, "height": 9},
                                   {"file_id": "F1", "file_size": 999, "width": 60, "height": 40}]))
    assert "prescription or a lab report" in bot.texts()[-1]
    await run(bot, tap(uid, "ph:rx"))  # no Gemini key here: read without the photo question
    assert seen["bytes"] > 0 and seen["mime"] == "image/png"
    readout = bot.texts()[-1]
    assert "Dolo 650 mg" in readout and "paracetamol" in readout and "Nothing is saved" in readout
    save = next(b for b in bot.buttons() if b.startswith("ro:s:"))
    ident = await ident_of(uid)
    async with SessionLocal() as db:
        assert await db.scalar(select(func.count()).select_from(Medication).where(Medication.user_id == ident.user_id)) == 0
        job = await db.get(ChannelJob, save.split(":")[2])
        assert job.kind == "readout" and b"Dolo" not in job.payload_enc and b"raw_ocr" not in job.payload_enc
    await run(bot, tap(uid, save))
    async with SessionLocal() as db:
        meds = list(await db.scalars(select(Medication).where(Medication.user_id == ident.user_id)))
        assert len(meds) == 1 and meds[0].end_date is not None
        assert await db.get(ChannelJob, save.split(":")[2]) is None
    assert "Saved 1 medicines" in "\n".join(bot.texts())
    assert "rm:on" in bot.buttons()
    # nothing written to disk, no Document row
    after_files = sorted(p for p in storage.rglob("*") if p.is_file()) if storage.exists() else []
    assert after_files == before_files and await _docs_count() == docs


async def test_photo_asks_gemini_consent_and_no_sends_nothing(client, monkeypatch):
    from app.routers import reports

    monkeypatch.setattr(get_settings(), "gemini_api_key", "AIza-test")
    calls = []

    async def reader(data, mime, pref="balanced", **kw):  # noqa: ANN001
        calls.append(len(data))
        return [], "m", "", True
    monkeypatch.setattr(reports, "read_report", reader)
    bot = FakeBot(files={"L1": png()})
    uid = new_user_id()
    await onboard(bot, uid)
    await run(bot, msg(uid, document={"file_id": "L1", "mime_type": "image/png", "file_size": 500}))
    await run(bot, tap(uid, "ph:lab"))
    assert "Google may keep it" in bot.texts()[-1] and "pc:y" in bot.buttons()
    await run(bot, tap(uid, "pc:n"))
    assert calls == [] and "type the medicine names" in bot.texts()[-1]
    assert not any(m == "download" for m, _ in bot.calls)  # the photo never even left Telegram
    # Yes writes cloud_llm_full and reads
    await run(bot, msg(uid, document={"file_id": "L1", "mime_type": "image/png", "file_size": 500}))
    await run(bot, tap(uid, "ph:lab"))
    await run(bot, tap(uid, "pc:y"))
    assert calls and "didn't find" in bot.texts()[-1]
    ident = await ident_of(uid)
    async with SessionLocal() as db:
        assert "cloud_llm_full" in set(await db.scalars(select(Consent.purpose).where(Consent.user_id == ident.user_id)))


async def test_lab_readout_saved_and_unsaved_readout_expires(client, monkeypatch):
    from app.clinical.labs import parse_lab_report
    from app.routers import reports

    async def reader(data, mime, pref="balanced", **kw):  # noqa: ANN001
        return parse_lab_report("TEST: Haemoglobin 9.1 g/dL 12-15\nTEST: Glucose fasting 92 mg/dL 70-100"), "m", "", True
    monkeypatch.setattr(reports, "read_report", reader)
    bot = FakeBot(files={"L2": png()})
    uid = new_user_id()
    await onboard(bot, uid)
    for _ in range(2):
        await run(bot, msg(uid, photo=[{"file_id": "L2", "file_size": 500, "width": 60, "height": 40}]))
        await run(bot, tap(uid, "ph:lab"))
    assert "9.1" in bot.texts()[-1] and "⬇️" in bot.texts()[-1]
    saves = [b for b in bot.buttons() if b.startswith("ro:s:")]
    await run(bot, tap(uid, saves[-1]))
    ident = await ident_of(uid)
    async with SessionLocal() as db:
        labs = list(await db.scalars(select(LabResult).where(LabResult.user_id == ident.user_id)))
        assert len(labs) == 2 and all(lr.document_id is None for lr in labs)
        # the first, unsaved readout is deleted by the next tick after 24 hours
        job = await db.get(ChannelJob, saves[0].split(":")[2])
        job.expires_at = datetime.utcnow() - timedelta(minutes=1)
        await db.commit()
    r = await client.post("/channels/telegram/tick", headers={"X-Tick-Secret": TICK})
    assert r.status_code == 200
    async with SessionLocal() as db:
        assert await db.get(ChannelJob, saves[0].split(":")[2]) is None
    await run(bot, tap(uid, saves[0]))
    assert "expired" in bot.texts()[-1]


async def test_voice_note_needs_consent_then_shows_what_was_heard(client, monkeypatch):
    from app.routers import voice

    async def stt(file, lang="auto", ui="en", engine="local", cu=None, db=None):  # noqa: ANN001
        assert (await file.read()) == b"OggS-audio"
        return {"text": "mujhe bukhar hai", "engine": "test"}
    monkeypatch.setattr(voice, "stt", stt)
    bot = FakeBot(files={"V1": b"OggS-audio"})
    uid = new_user_id()
    await onboard(bot, uid, "hi")
    bot.clear()
    await run(bot, msg(uid, voice={"file_id": "V1", "duration": 4, "mime_type": "audio/ogg", "file_size": 10}))
    assert "vc:on" in bot.buttons()
    await run(bot, tap(uid, "vc:on"))
    assert "mujhe bukhar hai" in bot.texts()[-1] and "v:ok" in bot.buttons()
    bot.clear()
    await run(bot, msg(uid, voice={"file_id": "V1", "duration": 300, "mime_type": "audio/ogg"}))
    assert "2 मिनट" in bot.texts()[-1]


# ======================================================================= linking
async def _email_account(client, email: str) -> dict:
    from tests.conftest import OUTBOX
    r = await client.post("/auth/otp/request", json={"email": email})
    assert r.status_code == 200, r.text
    r = await client.post("/auth/otp/verify", json={"email": email, "code": OUTBOX[email],
                                                    "new_password": "correct horse battery"})
    assert r.status_code == 200, r.text
    h = {"Authorization": f"Bearer {r.json()['access_token']}"}
    await client.post("/consents", json={"purposes": ["core_service", "history_storage"]}, headers=h)
    return h


async def test_linking_with_move_single_use_and_replace(client, monkeypatch):
    from app.routers import prescriptions

    async def reader(db, cu, data, mime, progress=None):  # noqa: ANN001
        return {"medications": [{"name": "Thyronorm", "strength": "50 mcg", "frequency": {"per_day": 1, "morning": 1}}],
                "alerts": []}
    monkeypatch.setattr(prescriptions, "read_prescription", reader)
    h = await _email_account(client, "linker@example.com")
    r = await client.post("/channels/telegram/link-token", headers=h)
    url = r.json()["url"]
    assert url.startswith("https://t.me/SushrutTestBot?start=")
    token = url.split("start=", 1)[1]
    assert len(token) == 43
    # a guest chat with a saved medicine
    bot = FakeBot(files={"P": png()})
    uid = new_user_id()
    await onboard(bot, uid)
    await run(bot, msg(uid, photo=[{"file_id": "P", "file_size": 5, "width": 60, "height": 40}]))
    await run(bot, tap(uid, "ph:rx"))
    await run(bot, tap(uid, next(b for b in bot.buttons() if b.startswith("ro:s:"))))
    guest_id = (await ident_of(uid)).user_id
    bot.clear()
    await run(bot, msg(uid, f"/start {token}"))
    assert "l…r@example.com" in bot.texts()[-1]
    await run(bot, tap(uid, "lk:y"))
    assert "lk:mv" in bot.buttons()
    await run(bot, tap(uid, "lk:mv"))
    ident = await ident_of(uid)
    async with SessionLocal() as db:
        acct = await db.get(User, ident.user_id)
        assert not acct.is_guest and await db.get(User, guest_id) is None
        assert await db.scalar(select(func.count()).select_from(Medication).where(Medication.user_id == acct.id)) == 1
    st = (await client.get("/channels/telegram/link", headers=h)).json()
    assert st["linked"] is True
    # single use
    bot.clear()
    await run(bot, msg(uid, f"/start {token}"))
    assert "expired or was already used" in bot.texts()[-1]
    # a second chat linking the same account replaces the first, which is told
    tok2 = (await client.post("/channels/telegram/link-token", headers=h)).json()["url"].split("start=")[1]
    uid2 = new_user_id()
    await run(bot, msg(uid2, "/start"))
    await run(bot, tap(uid2, "lang:en"))
    await run(bot, msg(uid2, f"/start {tok2}"))
    await run(bot, tap(uid2, "lk:y"))
    assert any("linked to another Telegram chat" in x for x in bot.texts(uid))
    old = await ident_of(uid)
    assert old.linked_at is None and old.user_id != (await ident_of(uid2)).user_id
    # Disconnect from the app
    assert (await client.delete("/channels/telegram/link", headers=h)).json() == {"linked": False}
    assert (await ident_of(uid2)).linked_at is None


async def test_expired_link_token(client):
    h = await _email_account(client, "late@example.com")
    token = (await client.post("/channels/telegram/link-token", headers=h)).json()["url"].split("start=")[1]
    async with SessionLocal() as db:
        from app.channels.models import ChannelLinkToken
        row = await db.get(ChannelLinkToken, idn.token_hash(token))
        row.expires_at = datetime.utcnow() - timedelta(seconds=1)
        await db.commit()
    bot = FakeBot()
    uid = new_user_id()
    await run(bot, msg(uid, f"/start {token}"))
    assert "expired" in bot.texts()[-1]


# ======================================================================= reminders
async def _with_medicine(bot: FakeBot, uid: int) -> ChannelIdentity:
    await onboard(bot, uid)
    ident = await ident_of(uid)
    async with SessionLocal() as db:
        u = await db.get(User, ident.user_id)
        from app.security.crypto import Cipher
        c = Cipher(u.dek_wrapped, u.id)
        db.add(Medication(user_id=u.id, name_enc=c.enc("Metformin 500 mg"), frequency={"per_day": 2, "morning": 1, "night": 1},
                          start_date=date(2026, 1, 1), end_date=date(2027, 1, 1)))
        i = await db.get(ChannelIdentity, ident.id)
        i.reminders_on = True
        await db.commit()
    return await ident_of(uid)


async def test_tick_sends_each_slot_once_and_catches_up(client):
    from app.channels.telegram import reminders
    from app.channels.telegram.worker import Worker
    from app.clock import TZ

    bot = FakeBot()
    uid = new_user_id()
    ident = await _with_medicine(bot, uid)
    morning = datetime(2026, 6, 1, 8, 0, tzinfo=TZ)  # app default 08:00 -> the bot's 08:00
    async with SessionLocal() as db:
        early = await reminders.run_tick(db, now=morning - timedelta(minutes=3))  # the wake-up call
        first = await reminders.run_tick(db, now=morning)
        again = await reminders.run_tick(db, now=morning + timedelta(minutes=1))
    assert early["reminders"] == 0 and first["reminders"] == 1 and again["reminders"] == 0
    w = Worker(bot=bot)
    async with SessionLocal() as db:
        jobs = list(await db.scalars(select(ChannelJob).where(ChannelJob.identity_id == ident.id,
                                                              ChannelJob.kind == "reminder")))
    bot.clear()
    for j in jobs:
        await w.process(j.id)
    texts = bot.texts(uid)
    assert "Time for your morning medicines" in texts[0] and "(sent late)" not in texts[0]
    assert "Metformin 500 mg" in texts[1]
    taken = next(b for b in bot.buttons() if b.startswith("d:t:"))
    assert len(taken.encode()) <= 64 and "d:z:" in json.dumps(bot.calls)
    await run(bot, tap(uid, taken))
    async with SessionLocal() as db:
        log_row = (await db.scalars(select(DoseLog).where(DoseLog.user_id == ident.user_id))).first()
        assert log_row.status == "taken" and log_row.slot == "morning" and log_row.day == date(2026, 6, 1)
    # night: a tick missed by an hour is caught up and marked late; one 3 hours late is dropped
    night = datetime(2026, 6, 1, 21, 0, tzinfo=TZ)
    async with SessionLocal() as db:
        dropped = await reminders.run_tick(db, now=datetime(2026, 6, 2, 0, 1, tzinfo=TZ) - timedelta(days=0))
        late = await reminders.run_tick(db, now=night + timedelta(hours=1))
        job = (await db.scalars(select(ChannelJob).where(ChannelJob.identity_id == ident.id,
                                                         ChannelJob.kind == "reminder"))).first()
        payload = idn.unseal_json(job.payload_enc, f"job:{job.id}")
    assert dropped["reminders"] == 0 and late["reminders"] == 1 and payload["late"] is True


async def test_stop_clears_reminders(client):
    bot = FakeBot()
    uid = new_user_id()
    await _with_medicine(bot, uid)
    await run(bot, msg(uid, "/stop"))
    ident = await ident_of(uid)
    assert ident.reminders_on is False and ident.status == "stopped"


# ======================================================================= privacy and deletion
async def test_ids_are_hashed_and_logs_hold_no_text(client, caplog, monkeypatch):
    from app.llm import orchestrator
    monkeypatch.setattr(orchestrator, "answer", fake_answer())
    caplog.set_level(logging.DEBUG)
    bot = FakeBot()
    uid = 987654321
    await onboard(bot, uid)
    await run(bot, msg(uid, "secret symptom zebra"))
    ident = await ident_of(uid)
    assert ident.external_id_hash != str(uid) and str(uid) not in ident.external_id_hash
    assert str(uid).encode() not in ident.chat_id_enc
    assert idn.chat_id(ident) == uid
    logs = "\n".join(r.getMessage() for r in caplog.records)
    assert "zebra" not in logs and str(uid) not in logs


async def test_delete_guest_chat(client):
    bot = FakeBot()
    uid = new_user_id()
    await onboard(bot, uid)
    user_id = (await ident_of(uid)).user_id
    await run(bot, msg(uid, "/delete"))
    await run(bot, tap(uid, "del:y"))
    assert await ident_of(uid) is None
    async with SessionLocal() as db:
        assert await db.get(User, user_id) is None
        assert await db.scalar(select(func.count()).select_from(Consent).where(Consent.user_id == user_id)) == 0
    assert "Deleted" in bot.texts()[-1]


# ======================================================================= rendering
def test_render_splits_escapes_and_keeps_scripts():
    long = ("**Bold start** " + "word " * 1500).strip()
    parts = R.split(R.md_to_html(long))
    assert len(parts) > 1 and all(len(p) <= 4096 for p in parts)
    assert parts[0].startswith("<b>Bold start</b>") and parts[0].count("<b>") == parts[0].count("</b>")
    assert R.md_to_html("<script> & 5 < 6") == "&lt;script&gt; &amp; 5 &lt; 6"
    urdu = "بخار اور سر درد"
    out = R.answer_messages({"reply": urdu}, "ur")
    assert urdu in out[0][0] and "108" in out[-1][0]  # the disclaimer is always present
    bn = R.answer_messages({"reply": "জ্বর হলে বিশ্রাম নিন"}, "bn")
    assert "জ্বর" in bn[0][0] and "চিকিৎসকের" in bn[-1][0]
    rx = R.rx_readout({"medications": [{"name": "Dolo", "strength": "650"}]}, "ur", rtl=True)
    assert "\u2066Dolo 650\u2069" in rx


def test_follow_up_question_gets_quick_replies():
    out = R.answer_messages({"reply": "Okay.", "clinical": {"followup_question": {
        "question": "Do you have a cough?", "answer_type": "yes_no"}}}, "en")
    assert out[-1][0] == "<b>Do you have a cough?</b>"
    assert [b["callback_data"] for b in out[-1][1]["inline_keyboard"][0]] == ["qr:y", "qr:n"]
    assert "not a diagnosis" not in "\n".join(t for t, _ in out)  # the disclaimer comes with the final answer


async def test_client_calls_bot_api_and_never_logs_token(caplog):
    from app.channels.telegram.client import TelegramError
    RealBot = Bot  # the real client, imported before the fixture swapped the module's Bot

    caplog.set_level(logging.DEBUG)
    with respx.mock(base_url="https://api.telegram.org") as mock:
        route = mock.post("/botSECRET123/sendMessage").mock(
            return_value=httpx.Response(200, json={"ok": True, "result": {"message_id": 7}}))
        mock.post("/botSECRET123/getFile").mock(
            return_value=httpx.Response(200, json={"ok": True, "result": {"file_path": "photos/a.jpg", "file_size": 3}}))
        mock.get("/file/botSECRET123/photos/a.jpg").mock(return_value=httpx.Response(200, content=b"abc"))
        b = RealBot(token="SECRET123", base="https://api.telegram.org")
        r = await b.send_message(1, "hi <b>x</b>")
        assert r["message_id"] == 7 and json.loads(route.calls[0].request.content)["parse_mode"] == "HTML"
        assert await b.download("F") == b"abc"
        mock.post("/botSECRET123/sendChatAction").mock(side_effect=httpx.ConnectError("down"))
        with pytest.raises(TelegramError) as e:
            await b.send_chat_action(1)
        assert "SECRET123" not in str(e.value)
    assert "SECRET123" not in "\n".join(r.getMessage() for r in caplog.records)


async def test_readers_take_bytes(monkeypatch):
    """The app's /reports/parse and the bot share read_report(bytes); with no model at all it says so."""
    from app.llm.providers import ProviderUnavailable
    from app.routers.reports import read_report

    with pytest.raises(ProviderUnavailable):
        await read_report(png(), "image/png")


async def test_init_db_creates_channel_tables():
    await init_db()
    async with SessionLocal() as db:
        assert await db.scalar(select(func.count()).select_from(ChannelIdentity)) is not None
