"""One function per kind of Telegram update. Each calls the same code the app's routes call (as Python functions,
not over HTTP), so consents, safety checks, encryption and records behave as in the app.

Nothing here writes a file: photos, PDFs and voice notes are downloaded into memory, read, and dropped. Only the
extracted data is kept, and only after the person taps Save."""
from __future__ import annotations

import asyncio
import json
import logging
import unicodedata
from datetime import date, timedelta

from fastapi import HTTPException
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.channels.models import ChannelIdentity, ChannelJob
from app.channels.telegram import identity as idn
from app.channels.telegram import render as R
from app.channels.telegram.client import Bot, TelegramError
from app.channels.telegram.texts import LANG_NAMES, t
from app.config import get_settings
from app.langs import LANG_CODES, RTL
from app.models import ChatSession, User
from app.models import _now as utcnow
from app.security.auth import CurrentUser
from app.security.consent import active_purposes

log = logging.getLogger("sushrut.telegram")

READOUT_HOURS = 24
MAX_FILE = 15 * 1024 * 1024  # as the app's upload route
MAX_VOICE_S = 120
HISTORY: dict[str, list[dict]] = {}  # chats without "Save my history": the consultation lives only in memory
HISTORY_TURNS = 12
CLOUD_PURPOSES = ["cloud_llm_deidentified", "cloud_speech"]


class Ctx:
    """Everything a handler needs for one update."""

    def __init__(self, db: AsyncSession, bot: Bot, ident: ChannelIdentity, chat: int, update: dict):
        self.db, self.bot, self.ident, self.chat, self.update = db, bot, ident, chat, update
        self.lang = ident.lang or "en"
        self._purposes: set[str] | None = None

    async def purposes(self, fresh: bool = False) -> set[str]:
        if self._purposes is None or fresh:
            self._purposes = await active_purposes(self.db, self.ident.user_id)
        return self._purposes

    async def ready(self) -> bool:
        """Agreed to the notice and said they are 18 or older."""
        return "core_service" in await self.purposes() and self.ident.adult is True

    async def send(self, text: str, markup: dict | None = None) -> dict | None:
        try:
            return await self.bot.send_message(self.chat, text, reply_markup=markup)
        except TelegramError as e:
            if e.status == 400 and "parse" in e.description.lower():  # bad HTML: send as plain text instead
                return await self.bot.send_message(self.chat, R.esc(text), reply_markup=markup, parse_mode=None)
            raise

    async def typing(self) -> None:
        try:
            await self.bot.send_chat_action(self.chat, "typing")
        except TelegramError:
            pass

    async def cu(self) -> CurrentUser:
        return await idn.current(self.db, self.ident)


# ======================================================================= entry point
async def handle_update(db: AsyncSession, bot: Bot, update: dict, age_s: float = 0.0) -> None:
    if "my_chat_member" in update:
        m = update["my_chat_member"]
        chat = m.get("chat") or {}
        if chat.get("type") in ("group", "supergroup", "channel") and \
                (m.get("new_chat_member") or {}).get("status") in ("member", "administrator"):
            await _leave_group(bot, chat["id"], (m.get("from") or {}).get("language_code"))
        return
    msg = update.get("message") or update.get("edited_message")
    cq = update.get("callback_query")
    src = msg or (cq or {}).get("message")
    if src is None:
        return
    chat = src.get("chat") or {}
    if chat.get("type") != "private":
        if msg is not None:
            await _leave_group(bot, chat["id"], (msg.get("from") or {}).get("language_code"))
        return
    who = (msg or cq).get("from") or {}
    if not who.get("id") or who.get("is_bot"):
        return
    ident, _created = await idn.get_or_create(db, who["id"], chat["id"], _hint(who.get("language_code")))
    ctx = Ctx(db, bot, ident, chat["id"], update)
    if age_s > 20:  # the server was asleep: Telegram held the message while it woke
        await ctx.send(t("sorry_wait", ctx.lang))
        await ctx.typing()
    try:
        if cq is not None:
            await on_callback(ctx, cq)
        else:
            await on_message(ctx, msg)
    finally:
        await db.commit()


def _hint(code: str | None) -> str | None:
    c = (code or "").split("-")[0].lower()
    return c if c in LANG_CODES else None


async def _leave_group(bot: Bot, chat_id: int, code: str | None) -> None:
    try:
        await bot.send_message(chat_id, t("group", _hint(code) or "en"))
        await bot.leave_chat(chat_id)
    except TelegramError as e:
        log.info("leaving group failed: %s", e.status)


# ======================================================================= messages
async def on_message(ctx: Ctx, msg: dict) -> None:
    text = (msg.get("text") or "").strip()
    if text.startswith("/"):
        cmd, _, arg = text[1:].partition(" ")
        cmd = cmd.split("@", 1)[0].lower()
        await on_command(ctx, cmd, arg.strip())
        return
    if ctx.ident.lang is None:
        await ask_language(ctx)
        if text:  # an emergency typed before choosing a language still gets the numbers
            await _red_flag_only(ctx, text)
        return
    if msg.get("location"):
        await on_location(ctx, msg["location"])
        return
    if not await ctx.ready():
        if text:
            if not await _red_flag_only(ctx, text):
                await ctx.send(t("need_consent", ctx.lang))
                await send_notice(ctx)
        else:
            await ctx.send(t("need_consent", ctx.lang))
        return
    if text:
        await on_text(ctx, text)
    elif msg.get("voice") or msg.get("audio"):
        await on_voice(ctx, msg.get("voice") or msg["audio"])
    elif msg.get("photo"):
        best = max(msg["photo"], key=lambda p: (p.get("file_size") or 0, p.get("width", 0) * p.get("height", 0)))
        await on_file(ctx, best["file_id"], "image/jpeg", best.get("file_size") or 0)
    elif msg.get("document"):
        d = msg["document"]
        mime = d.get("mime_type") or ""
        if mime in ("image/jpeg", "image/png", "image/webp", "application/pdf"):
            await on_file(ctx, d["file_id"], mime, d.get("file_size") or 0)
        else:
            await ctx.send(t("photo_bad", ctx.lang))
    else:
        await ctx.send(t("unsupported", ctx.lang))


async def _red_flag_only(ctx: Ctx, text: str) -> bool:
    """Without consent the bot answers nothing but emergencies: the rule check runs on the text (no AI, nothing
    stored) and the numbers go out at once."""
    from app.safety import red_flags

    rf = red_flags.check(text, ctx.lang)
    if rf.triggered:
        await ctx.send(R.emergency_text(ctx.lang, rf.as_dict()), R.location_keyboard(ctx.lang))
        return True
    return False


# ======================================================================= commands
async def on_command(ctx: Ctx, cmd: str, arg: str) -> None:
    if cmd == "start":
        await cmd_start(ctx, arg)
        return
    if cmd == "emergency":
        await ctx.send(R.emergency_text(ctx.lang), R.location_keyboard(ctx.lang))
        return
    if cmd == "language":
        await ask_language(ctx)
        return
    if cmd == "privacy":
        await cmd_privacy(ctx)
        return
    if cmd == "stop":
        await cmd_stop(ctx)
        return
    if cmd == "delete":
        await cmd_delete(ctx)
        return
    if cmd == "link":
        await cmd_link(ctx)
        return
    if ctx.ident.lang is None:
        await ask_language(ctx)
        return
    if not await ctx.ready():
        await ctx.send(t("need_consent", ctx.lang))
        await send_notice(ctx)
        return
    handlers = {"new": cmd_new, "medicine": cmd_medicine, "today": cmd_today, "reminders": cmd_reminders,
                "refills": cmd_refills, "visit": cmd_visit, "who": cmd_who, "help": cmd_help}
    h = handlers.get(cmd)
    if h is None:
        await ctx.send(t("unsupported", ctx.lang))
        return
    await h(ctx, arg)


async def cmd_help(ctx: Ctx, _arg: str = "") -> None:
    await ctx.send(t("ready", ctx.lang))


async def cmd_start(ctx: Ctx, arg: str) -> None:
    if arg:
        await start_link(ctx, arg)
        return
    if ctx.ident.status == "stopped":
        ctx.ident.status = "active"
    if ctx.ident.lang is None:
        await ask_language(ctx)
    elif "core_service" not in await ctx.purposes():
        await send_notice(ctx)
    elif ctx.ident.adult is None:
        await ask_adult(ctx)
    elif ctx.ident.adult is False:
        await ctx.send(t("under18", ctx.lang))
    else:
        await ctx.send(t("ready", ctx.lang))


async def ask_language(ctx: Ctx) -> None:
    order = list(LANG_CODES)
    hint = ctx.ident.lang or None
    if hint in order:
        order.remove(hint)
        order.insert(0, hint)
    rows, row = [], []
    for code in order:
        row.append((LANG_NAMES[code], f"lang:{code}"))
        if len(row) == 3:
            rows.append(row)
            row = []
    if row:
        rows.append(row)
    await ctx.send(t("choose_lang", ctx.ident.lang or "en"), R.kb(rows))


async def send_notice(ctx: Ctx) -> None:
    await ctx.send(t("notice", ctx.lang), R.kb([[(t("btn_agree", ctx.lang), "cs:core")]]))


async def ask_adult(ctx: Ctx) -> None:
    await ctx.send(t("ask_adult", ctx.lang), R.kb([[(t("btn_adult_yes", ctx.lang), "age:y"),
                                                     (t("btn_adult_no", ctx.lang), "age:n")]]))


def _optional_markup(ctx: Ctx, purposes: set[str]) -> dict:
    hist = "✅ " if "history_storage" in purposes else "▫️ "
    cloud = "✅ " if all(p in purposes for p in CLOUD_PURPOSES) else "▫️ "
    return R.kb([[(hist + t("btn_history", ctx.lang), "cs:hist")],
                 [(cloud + t("btn_cloud", ctx.lang), "cs:cloud")],
                 [(t("btn_done", ctx.lang), "cs:done")]])


async def cmd_new(ctx: Ctx, _arg: str = "") -> None:
    idn.update_state(ctx.ident, sid=None)
    HISTORY.pop(ctx.ident.id, None)
    await ctx.send(t("new_chat", ctx.lang))


# ======================================================================= consultation
async def on_text(ctx: Ctx, text: str, *, from_voice: bool = False) -> None:
    from app.security.ratelimit import limiter
    from app.security.settings import get_settings_row

    if limiter.check(f"tg:{ctx.ident.id}", "/api/v1/chat/sessions/tg/messages", "POST") is not None:
        await ctx.send(t("too_fast", ctx.lang))
        return
    await _maybe_offer_language(ctx, text)
    cu = await ctx.cu()
    sos_on = bool(getattr(await get_settings_row(ctx.db, cu.account_id), "sos_enabled", True))
    sent_flag = False
    if sos_on:  # emergencies go out before the model is even asked
        from app.safety import red_flags
        rf = red_flags.check(text, ctx.lang)
        if rf.triggered:
            await ctx.send(R.emergency_text(ctx.lang, rf.as_dict()), R.location_keyboard(ctx.lang))
            sent_flag = True
    if get_settings().llm_backend == "gemini":
        from app.llm.gemini_host import wake_relay
        await wake_relay()
    await ctx.typing()
    payload = await consult(ctx, cu, text)
    if payload is None:
        return
    if payload.get("_error"):
        await ctx.send(t("model_down", ctx.lang))
        return
    if payload.get("_red_flag") and not sent_flag:
        await ctx.send(R.emergency_text(ctx.lang, payload["_red_flag"]), R.location_keyboard(ctx.lang))
    head = await idn.profile_name(ctx.db, cu)
    msgs = R.answer_messages(payload, ctx.lang)
    if head and msgs:
        msgs[0] = (t("remind_for", ctx.lang, name=R.esc(head)) + "\n\n" + msgs[0][0], msgs[0][1])
    for text_out, markup in msgs:
        await ctx.send(text_out, markup)


async def _session_for(ctx: Ctx, cu: CurrentUser) -> str:
    st = idn.get_state(ctx.ident)
    sid = st.get("sid")
    if sid:
        s = await ctx.db.get(ChatSession, sid)
        if s is not None and s.user_id == cu.id:
            return sid
    s = ChatSession(user_id=cu.id, lang=ctx.lang, channel="text")
    ctx.db.add(s)
    await ctx.db.flush()
    idn.update_state(ctx.ident, sid=s.id)
    await ctx.db.commit()
    return s.id


async def consult(ctx: Ctx, cu: CurrentUser, text: str) -> dict | None:
    """One turn through the app's own chat route (POST /chat/sessions/{sid}/messages), read as its event stream.
    Returns the "answer" payload, with "_red_flag" when the route raised one and "_error" when no model answered."""
    from app.routers import chat as chat_router

    sid = await _session_for(ctx, cu)
    store = "history_storage" in await ctx.purposes(fresh=True)
    history = [] if store else HISTORY.get(ctx.ident.id, [])
    body = chat_router.MessageIn(text=text[:4000], lang=ctx.lang if ctx.lang in LANG_CODES else "en",
                                 history=[chat_router.HistoryItem(**h) for h in history[-HISTORY_TURNS:]])
    try:
        resp = await chat_router.post_message(sid, body, cu=cu, db=ctx.db)
    except HTTPException as e:
        log.info("chat route refused: %s", e.status_code)
        return {"_error": True}
    out: dict = {}
    red: dict | None = None
    buf = ""
    async for chunk in resp.body_iterator:
        buf += chunk if isinstance(chunk, str) else chunk.decode()
        while "\n\n" in buf:
            block, buf = buf.split("\n\n", 1)
            ev, data = _parse_sse(block)
            if ev == "answer":
                out = data
            elif ev == "red_flag":
                red = data
            elif ev == "error":
                return {"_error": True, **data}
    if not out:
        return {"_error": True}
    if red:
        out["_red_flag"] = red
    if not store:
        h = HISTORY.setdefault(ctx.ident.id, [])
        h += [{"role": "user", "content": text[:4000]}, {"role": "assistant", "content": (out.get("reply") or "")[:8000]}]
        del h[:-HISTORY_TURNS * 2]
    return out


def _parse_sse(block: str) -> tuple[str | None, dict]:
    ev, data = None, ""
    for line in block.split("\n"):
        if line.startswith("event: "):
            ev = line[7:].strip()
        elif line.startswith("data: "):
            data += line[6:]
    if ev is None:
        return None, {}
    try:
        return ev, json.loads(data) if data else {}
    except ValueError:
        return ev, {}


_SCRIPTS = {"hi": "DEVANAGARI", "mr": "DEVANAGARI", "bn": "BENGALI", "as": "BENGALI", "ta": "TAMIL", "te": "TELUGU",
            "gu": "GUJARATI", "kn": "KANNADA", "ml": "MALAYALAM", "or": "ORIYA", "pa": "GURMUKHI", "ur": "ARABIC"}


def script_of(text: str) -> str | None:
    counts: dict[str, int] = {}
    for ch in text:
        if ch.isalpha():
            try:
                name = unicodedata.name(ch).split(" ")[0]
            except ValueError:
                continue
            counts[name] = counts.get(name, 0) + 1
    if not counts:
        return None
    top = max(counts, key=counts.get)
    return top if counts[top] >= 3 else None


async def _maybe_offer_language(ctx: Ctx, text: str) -> None:
    """Two messages in a row in another script: offer to switch (one tap). Shared scripts (Hindi and Marathi,
    Bengali and Assamese) are not guessed between; Latin text never triggers it."""
    sc = script_of(text)
    if sc is None or sc == "LATIN" or _SCRIPTS.get(ctx.lang) == sc:
        idn.update_state(ctx.ident, other_script=None)
        return
    st = idn.get_state(ctx.ident)
    if st.get("other_script") != sc:
        idn.update_state(ctx.ident, other_script=sc)
        return
    cands = [c for c, s in _SCRIPTS.items() if s == sc]
    if len(cands) != 1:
        return
    idn.update_state(ctx.ident, other_script=None)
    new = cands[0]
    await ctx.send(t("keep_lang", ctx.lang, name=LANG_NAMES[new]),
                   R.kb([[(t("btn_yes", ctx.lang), f"kl:{new}"), (t("btn_no", ctx.lang), "kl:no")]]))


# ======================================================================= voice
async def on_voice(ctx: Ctx, v: dict) -> None:
    if (v.get("duration") or 0) > MAX_VOICE_S:
        await ctx.send(t("voice_long", ctx.lang))
        return
    if (v.get("file_size") or 0) > 20 * 1024 * 1024:
        await ctx.send(t("voice_long", ctx.lang))
        return
    if "cloud_speech" not in await ctx.purposes() and not _local_speech():
        idn.update_state(ctx.ident, voice={"file_id": v["file_id"], "mime": v.get("mime_type") or "audio/ogg",
                                           "at": utcnow().isoformat()})
        await ctx.send(t("voice_consent", ctx.lang), R.kb([[(t("btn_turn_on", ctx.lang), "vc:on"),
                                                             (t("btn_not_now", ctx.lang), "vc:no")]]))
        return
    await transcribe_and_confirm(ctx, v["file_id"], v.get("mime_type") or "audio/ogg")


def _local_speech() -> bool:
    try:
        import faster_whisper  # noqa: F401
        return get_settings().llm_backend != "gemini"
    except ImportError:
        return False


async def transcribe_and_confirm(ctx: Ctx, file_id: str, mime: str) -> None:
    import io

    from starlette.datastructures import Headers, UploadFile

    from app.routers import voice as voice_router

    await ctx.typing()
    try:
        audio = await ctx.bot.download(file_id, max_bytes=20 * 1024 * 1024)
    except TelegramError:
        await ctx.send(t("voice_retry", ctx.lang))
        return
    cu = await ctx.cu()
    up = UploadFile(file=io.BytesIO(audio), filename="voice.ogg", headers=Headers({"content-type": mime}))
    try:
        res = await voice_router.stt(file=up, lang=ctx.lang, ui=ctx.lang, engine="local", cu=cu, db=ctx.db)
    except HTTPException:
        res = None
    finally:
        del audio, up  # the audio is not kept
    heard = ((res or {}).get("text") or "").strip()
    if not heard:
        await ctx.send(t("voice_none", ctx.lang))
        return
    from app.safety import red_flags
    rf = red_flags.check(heard, ctx.lang)
    if rf.triggered:  # an emergency skips the "I heard" check and is answered at once
        await on_text(ctx, heard, from_voice=True)
        return
    idn.update_state(ctx.ident, heard=heard[:4000])
    await ctx.send(t("heard", ctx.lang, text=R.esc(heard[:1500])),
                   R.kb([[(t("btn_correct", ctx.lang), "v:ok"), (t("btn_retry", ctx.lang), "v:re")]]))


# ======================================================================= photos and PDFs
def _gemini_reads() -> bool:
    from app.llm import gemini_vision as gv
    return gv.available()


async def on_file(ctx: Ctx, file_id: str, mime: str, size: int) -> None:
    if size and size > MAX_FILE:
        await ctx.send(t("photo_bad", ctx.lang))
        return
    if _gemini_reads():
        from app.llm.gemini_host import wake_relay
        await wake_relay()  # the relay starts waking while the person answers
    # Telegram's file id points at the copy Telegram keeps in this chat; it is not the file and expires with it
    idn.update_state(ctx.ident, photo={"file_id": file_id, "mime": mime, "at": utcnow().isoformat()})
    cu = await ctx.cu()
    head = await idn.profile_name(ctx.db, cu)
    pre = (t("photo_for", ctx.lang, name=R.esc(head)) + "\n") if head else ""
    await ctx.send(pre + t("photo_kind", ctx.lang), R.kb([[(t("btn_rx", ctx.lang), "ph:rx"),
                                                            (t("btn_lab", ctx.lang), "ph:lab")]]))


async def photo_kind_chosen(ctx: Ctx, kind: str) -> None:
    st = idn.get_state(ctx.ident)
    photo = st.get("photo")
    if not photo or idn.expired(photo.get("at"), READOUT_HOURS):
        await ctx.send(t("photo_gone", ctx.lang))
        return
    photo["kind"] = kind
    idn.update_state(ctx.ident, photo=photo)
    if _gemini_reads() and "cloud_llm_full" not in await ctx.purposes():
        cu = await ctx.cu()
        head = await idn.profile_name(ctx.db, cu)
        pre = (t("photo_for", ctx.lang, name=R.esc(head)) + "\n\n") if head else ""
        await ctx.send(pre + t("photo_consent", ctx.lang),
                       R.kb([[(t("btn_photo_yes", ctx.lang), "pc:y")], [(t("btn_photo_no", ctx.lang), "pc:n")]]))
        return
    await read_photo(ctx)


async def read_photo(ctx: Ctx) -> None:
    from app.llm.providers import ProviderUnavailable, full_cloud_allowed
    from app.routers.documents import ALLOWED, _sniff, _strip_exif

    st = idn.get_state(ctx.ident)
    photo = st.get("photo") or {}
    idn.update_state(ctx.ident, photo=None)
    if not photo.get("file_id"):
        await ctx.send(t("photo_gone", ctx.lang))
        return
    if _gemini_reads() and "cloud_llm_full" not in await ctx.purposes(fresh=True):
        await ctx.send(t("photo_declined", ctx.lang))  # never sent to Gemini without the consent
        return
    await ctx.send(t("reading", ctx.lang))
    await ctx.typing()
    try:
        data = await ctx.bot.download(photo["file_id"], max_bytes=MAX_FILE)
    except TelegramError:
        await ctx.send(t("photo_gone", ctx.lang))
        return
    mime = _sniff(data)
    if mime not in ALLOWED:
        await ctx.send(t("photo_bad", ctx.lang))
        return
    cu = await ctx.cu()
    try:
        data = await asyncio.to_thread(_strip_exif, data, mime)
        if mime == "image/webp":
            mime = "image/png"
        full_cloud_allowed.set("cloud_llm_full" in await ctx.purposes())
        if photo.get("kind") == "lab":
            from app.routers.reports import read_report
            from app.security.settings import get_settings_row

            pref = (await get_settings_row(ctx.db, cu.account_id)).model_pref or "balanced"
            results, _model, _tr, is_report = await read_report(data, mime, pref)
            extracted = {"kind": "lab", "results": [r.as_dict() for r in results], "is_report": is_report}
            text = R.lab_readout(extracted["results"], ctx.lang)
            empty = not extracted["results"]
        else:
            from app.routers.prescriptions import read_prescription
            parsed = await read_prescription(ctx.db, cu, data, mime)
            parsed.pop("raw_ocr", None)  # the transcript of the page is not kept either
            extracted = {"kind": "rx", "parsed": parsed}
            text = R.rx_readout(parsed, ctx.lang, rtl=ctx.lang in RTL)
            empty = not parsed.get("medications")
    except ProviderUnavailable:
        await ctx.send(t("read_failed", ctx.lang))
        return
    except Exception:  # noqa: BLE001
        log.exception("telegram reader failed")
        await ctx.send(t("read_failed", ctx.lang))
        return
    finally:
        data = b""  # the bytes are released as soon as the reader returns
    if empty:
        await ctx.send(text)
        return
    extracted["profile_id"] = cu.id
    job = ChannelJob(kind="readout", identity_id=ctx.ident.id, status="held",
                     expires_at=utcnow() + timedelta(hours=READOUT_HOURS))
    ctx.db.add(job)
    await ctx.db.flush()
    job.payload_enc = cu.cipher.enc_bytes(json.dumps(extracted, ensure_ascii=False, default=str).encode())
    await ctx.db.commit()
    for i, chunk in enumerate(R.split(text)):
        last = i == len(R.split(text)) - 1
        await ctx.send(chunk, R.kb([[(t("btn_save", ctx.lang), f"ro:s:{job.id}"),
                                     (t("btn_discard", ctx.lang), f"ro:d:{job.id}")]]) if last else None)


async def readout_action(ctx: Ctx, action: str, job_id: str, cq: dict) -> None:
    job = await ctx.db.get(ChannelJob, job_id)
    msg = cq.get("message") or {}
    if job is None or job.identity_id != ctx.ident.id or job.kind != "readout" or \
            (job.expires_at and job.expires_at < utcnow()):
        if job is not None and job.identity_id == ctx.ident.id:
            await ctx.db.delete(job)
        await _drop_buttons(ctx, msg)
        await ctx.send(t("expired", ctx.lang))
        return
    if action == "d":
        await ctx.db.delete(job)
        await _drop_buttons(ctx, msg)
        await ctx.send(t("discarded", ctx.lang))
        return
    if "history_storage" not in await ctx.purposes(fresh=True):
        await ctx.send(t("need_history", ctx.lang), R.kb([[(t("btn_history", ctx.lang), "pv:on:hs")]]))
        return
    cu = await ctx.cu()
    try:
        extracted = json.loads(cu.cipher.dec_bytes(job.payload_enc))
    except Exception:  # noqa: BLE001  (the active profile changed since the reading: its key does not open it)
        await ctx.send(t("expired", ctx.lang))
        return
    if extracted.get("profile_id") not in (None, cu.id):
        await ctx.send(t("expired", ctx.lang))
        return
    if extracted["kind"] == "rx":
        n = await save_prescription(ctx.db, cu, extracted["parsed"])
        done = t("saved_rx", ctx.lang, n=n)
    else:
        n = await save_lab(ctx.db, cu, extracted["results"])
        done = t("saved_lab", ctx.lang, n=n)
    await ctx.db.delete(job)
    await ctx.db.commit()
    await _drop_buttons(ctx, msg)
    await ctx.send(done)
    if extracted["kind"] == "rx" and n and not ctx.ident.reminders_on:
        await ctx.send(t("offer_reminders", ctx.lang), R.kb([[(t("btn_yes", ctx.lang), "rm:on"),
                                                               (t("btn_no", ctx.lang), "rm:no")]]))


async def save_prescription(db: AsyncSession, cu: CurrentUser, parsed: dict) -> int:
    """The app's confirm handler, on a Prescription row made from the extracted data (no document behind it)."""
    from app.models import Prescription
    from app.ocr.pipeline import PIPELINE_VERSION
    from app.routers.prescriptions import confirm_rx

    rx = Prescription(user_id=cu.id, document_id=None, pipeline_version=PIPELINE_VERSION,
                      parsed_enc=cu.cipher.enc(json.dumps(parsed, ensure_ascii=False, default=str)))
    db.add(rx)
    await db.commit()
    await confirm_rx(rx.id, cu=cu, db=db)
    return len(parsed.get("medications") or [])


async def save_lab(db: AsyncSession, cu: CurrentUser, results: list[dict]) -> int:
    """The same rows the app's /reports/{id}/confirm writes, without a Document (document_id stays empty)."""
    from app.models import LabResult

    for r in results:
        db.add(LabResult(user_id=cu.id, document_id=None, test_name=(r.get("test_name") or "?")[:120],
                         loinc_code=r.get("loinc_code"), value=r.get("value"), value_text=r.get("value_text"),
                         unit=r.get("unit"), ref_low=r.get("ref_low"), ref_high=r.get("ref_high"), flag=r.get("flag")))
    await db.commit()
    return len(results)


async def _drop_buttons(ctx: Ctx, msg: dict) -> None:
    if msg.get("message_id"):
        try:
            await ctx.bot.edit_reply_markup(ctx.chat, msg["message_id"])
        except TelegramError:
            pass


# ======================================================================= location
async def on_location(ctx: Ctx, loc: dict) -> None:
    """Nearest hospitals: the app's /emergency/nearby (rounds to about 100 m). Works without consent, as emergency
    help must; the location is not stored."""
    from app.routers import emergency

    await ctx.typing()
    cu = await ctx.cu()
    try:
        res = await emergency.nearby(lat=float(loc["latitude"]), lon=float(loc["longitude"]), cu=cu, db=ctx.db)
    except HTTPException:
        res = {"places": []}
    lines = [t("nearby_head", ctx.lang)]
    for p in (res.get("places") or [])[:5]:
        dist = f"{p['distance_km']:.1f} km" if isinstance(p.get("distance_km"), (int, float)) else ""
        dial = p.get("dial") or ""
        lines.append(f"• <b>{R.esc(p.get('name') or '?')}</b> {R.esc(dist)}" + (f"\n  📞 {R.esc(dial)}" if dial else ""))
    if len(lines) == 1:
        lines.append(t("nearby_none", ctx.lang))
    await ctx.send("\n".join(lines), {"remove_keyboard": True})


# ======================================================================= medicines, doses, refills, visit
async def cmd_medicine(ctx: Ctx, arg: str) -> None:
    from app.medicine import service
    from app.models import Product

    q = arg.strip()
    if len(q) < 2:
        await ctx.send(t("medicine_usage", ctx.lang))
        return
    results = await service.search(ctx.db, q[:120], limit=5)
    alts = None
    if results:
        p = await ctx.db.get(Product, results[0]["id"])
        if p is not None:
            alts = await service.alternatives(ctx.db, p)
    await ctx.send(R.medicine_text(results, alts, ctx.lang))


async def cmd_today(ctx: Ctx, _arg: str = "") -> None:
    from app.routers import records

    cu = await ctx.cu()
    data = await records.doses(day=None, cu=cu, db=ctx.db)
    items = data.get("items") or []
    if not items:
        await ctx.send(t("today_none", ctx.lang))
        return
    day = data["day"].strftime("%Y%m%d") if isinstance(data["day"], date) else str(data["day"]).replace("-", "")
    p = data["progress"]
    await ctx.send(t("today_head", ctx.lang, done=p["done"], total=p["total"]))
    for it in items:
        mark = {"taken": "✅ ", "skipped": "⏭️ "}.get(it.get("status") or "", "")
        when = R.slot_name(it["slot"], ctx.lang) + (f" {it['time']}" if it.get("time") else "")
        text = f"{mark}<b>{R.esc(it['name'])}</b> · {R.esc(when)}"
        markup = None if it.get("status") else dose_buttons(ctx.lang, it["medication_id"], it["slot"], day)
        await ctx.send(text, markup)


def dose_buttons(lang: str, med_id: str, slot: str, day: str, snooze: bool = False) -> dict:
    code = R.SLOT_CODE.get(slot, "x")
    row = [(t("btn_taken", lang), f"d:t:{med_id}:{code}:{day}"), (t("btn_skip", lang), f"d:s:{med_id}:{code}:{day}")]
    rows = [row]
    if snooze:
        rows.append([(t("btn_snooze", lang), f"d:z:{med_id}:{code}:{day}")])
    return R.kb(rows)


async def dose_action(ctx: Ctx, action: str, med_id: str, code: str, day: str, cq: dict) -> None:
    from app.routers import records

    slot = R.CODE_SLOT.get(code, "as_needed")
    try:
        d = date(int(day[:4]), int(day[4:6]), int(day[6:8]))
    except (ValueError, IndexError):
        return
    msg = cq.get("message") or {}
    if action == "z":
        st = idn.get_state(ctx.ident)
        sn = [s for s in st.get("snooze", []) if s.get("day") == day]
        sn.append({"slot": slot, "day": day, "after": (utcnow() + timedelta(minutes=30)).isoformat()})
        idn.update_state(ctx.ident, snooze=sn[-10:])
        await _drop_buttons(ctx, msg)
        await ctx.send(t("snoozed", ctx.lang))
        return
    cu = await ctx.cu()
    status = "taken" if action == "t" else "skipped"
    await records.log_dose(records.DoseIn(medication_id=med_id, slot=slot, status=status, day=d), cu=cu, db=ctx.db)
    await _drop_buttons(ctx, msg)
    await ctx.send(t("marked_taken" if status == "taken" else "marked_skipped", ctx.lang))


async def cmd_refills(ctx: Ctx, _arg: str = "") -> None:
    from app.routers import today

    cu = await ctx.cu()
    rows = await today.refills(days=3, cu=cu, db=ctx.db)
    await ctx.send(refill_text(rows, ctx.lang) or t("refills_none", ctx.lang))


def refill_text(rows: list[dict], lang: str) -> str:
    if not rows:
        return ""
    lines = [t("refills_head", lang)]
    for r in rows:
        line = f"• <b>{R.esc(r['name'])}</b>: {t('days_left', lang, n=r['days_left'])}"
        c = r.get("cheapest")
        if c and c.get("per_unit_inr"):
            tag = f" ({t('ja', lang)})" if c.get("is_janaushadhi") else ""
            line += f"\n  {t('same_salt', lang)}: {R.esc(c['name'])}{tag}, {t('per_unit', lang, p=R._money(c['per_unit_inr']))}"
        lines.append(line)
    lines.append("<i>" + R.esc(t("ask_pharmacist", lang)) + "</i>")
    return "\n".join(lines)


async def cmd_visit(ctx: Ctx, _arg: str = "") -> None:
    """The visit sheet as a message: the app's /me/visit-summary data in the app's own spoken summary. A PDF is not
    made here, because the server's PDF library does not shape Indian scripts correctly (see routers/visit.py)."""
    from app.routers import visit

    cu = await ctx.cu()
    data = await visit.visit_summary(days=90, cu=cu, db=ctx.db)
    lines = [t("visit_head", ctx.lang)]
    pat = data.get("patient") or {}
    if pat.get("name"):
        lines.append(R.esc(pat["name"]) + (f", {pat['age']}" if pat.get("age") else ""))
    meds = data.get("medicines") or []
    if meds:
        lines.append("\n💊 " + R.esc("; ".join(" ".join(x for x in (m["name"], m.get("dose") or "") if x) for m in meds)))
    if data.get("allergies"):
        lines.append("⚠️ " + R.esc(", ".join(data["allergies"])))
    if data.get("conditions"):
        lines.append("🩺 " + R.esc(", ".join(data["conditions"])))
    for a in (data.get("abnormal_labs") or [])[:8]:
        lines.append(f"🧪 {R.esc(a['test'])}: <b>{R.esc(a['value'])}</b> {R.esc(a.get('unit') or '')}"
                     + (" ⬆️" if a.get("flag") == "H" else " ⬇️"))
    for q in (data.get("questions_to_ask") or [])[:5]:
        lines.append("❓ " + R.esc(q if isinstance(q, str) else q.get("text", "")))
    if len(lines) == 1 and data.get("spoken"):
        lines.append(R.esc(data["spoken"]))
    lines.append("\n<i>" + R.esc(t("visit_note", ctx.lang)) + "</i>")
    for chunk in R.split("\n".join(lines)):
        await ctx.send(chunk)


# ======================================================================= reminders settings
def bot_times() -> list[str]:
    return [x.strip() for x in get_settings().telegram_reminder_times.split(",") if x.strip()]


def slot_times(ident: ChannelIdentity, app_times: dict | None = None) -> dict[str, str]:
    """morning / afternoon / night -> one of the bot's fixed times: the chat's own pick, else the nearest fixed time
    to the app's reminder time for that slot."""
    fixed = bot_times()
    out: dict[str, str] = {}
    app_times = app_times or {"morning": "08:00", "afternoon": "14:00", "night": "21:00"}
    for slot in ("morning", "afternoon", "night"):
        own = (ident.reminder_times or {}).get(slot)
        if own in fixed:
            out[slot] = own
            continue
        want = _mins(app_times.get(slot) or {"morning": "08:00", "afternoon": "14:00", "night": "21:00"}[slot])
        out[slot] = min(fixed, key=lambda x: abs(_mins(x) - want)) if fixed else app_times.get(slot, "")
    return out


def _mins(hhmm: str) -> int:
    try:
        h, m = hhmm.split(":")
        return int(h) * 60 + int(m)
    except ValueError:
        return 0


async def cmd_reminders(ctx: Ctx, _arg: str = "") -> None:
    from app.security.settings import get_settings_row

    cu = await ctx.cu()
    srow = await get_settings_row(ctx.db, cu.account_id)
    times = slot_times(ctx.ident, srow.reminder_times)
    state = t("on" if ctx.ident.reminders_on else "off", ctx.lang)
    btn = ("btn_reminders_off", "rm:off") if ctx.ident.reminders_on else ("btn_reminders_on", "rm:on")
    await ctx.send(t("reminders_status", ctx.lang, state=state, m=times["morning"], a=times["afternoon"], n=times["night"]),
                   R.kb([[(t(btn[0], ctx.lang), btn[1])], [(t("btn_change_times", ctx.lang), "rm:times")]]))


async def ask_time(ctx: Ctx, slot: str) -> None:
    fixed = bot_times()
    lo, hi = {"morning": (0, 12 * 60), "afternoon": (12 * 60, 17 * 60), "night": (17 * 60, 24 * 60)}[slot]
    opts = [x for x in fixed if lo <= _mins(x) < hi] or fixed
    rows = [[(x, f"rt:{R.SLOT_CODE[slot]}:{x.replace(':', '')}") for x in opts[i:i + 4]] for i in range(0, len(opts), 4)]
    await ctx.send(t("pick_time", ctx.lang, slot=t(f"slot_{slot}", ctx.lang)), R.kb(rows))


# ======================================================================= /who, /link, /stop, /delete, /privacy
async def cmd_who(ctx: Ctx, _arg: str = "") -> None:
    people = await idn.members(ctx.db, ctx.ident.user_id)
    if not people:
        await ctx.send(t("who_none", ctx.lang))
        return
    rows = [[(("✅ " if not ctx.ident.profile_id else "") + t("who_self", ctx.lang), "who:self")]]
    for mid, name in people:
        rows.append([(("✅ " if ctx.ident.profile_id == mid else "") + name, f"who:{mid}")])
    await ctx.send(t("who_head", ctx.lang), R.kb(rows))


async def cmd_link(ctx: Ctx, _arg: str = "") -> None:
    if idn.is_linked(ctx.ident):
        await ctx.send(t("link_is", ctx.lang, email=R.esc(await idn.account_email(ctx.db, ctx.ident.user_id))))
    else:
        await ctx.send(t("link_none", ctx.lang))


async def start_link(ctx: Ctx, token: str) -> None:
    if ctx.ident.lang is None:
        ctx.ident.lang = ctx.lang
    row = await idn.check_link_token(ctx.db, token[:64])
    if row is None:
        await ctx.send(t("link_bad", ctx.lang))
        return
    idn.update_state(ctx.ident, link={"th": idn.token_hash(token[:64]), "at": utcnow().isoformat()})
    email = await idn.account_email(ctx.db, row.account_id)
    await ctx.send(t("link_confirm", ctx.lang, email=R.esc(email)),
                   R.kb([[(t("btn_link", ctx.lang), "lk:y"), (t("btn_cancel", ctx.lang), "lk:n")]]))


async def link_action(ctx: Ctx, action: str) -> None:
    from app.channels.models import ChannelLinkToken
    from app.security import accounts

    st = idn.get_state(ctx.ident)
    pending = st.get("link") or {}
    if action == "n":
        idn.update_state(ctx.ident, link=None)
        await ctx.send(t("link_cancelled", ctx.lang))
        return
    row = await ctx.db.get(ChannelLinkToken, pending.get("th") or "")
    if row is None or row.used_at is not None or row.expires_at < utcnow():
        idn.update_state(ctx.ident, link=None)
        await ctx.send(t("link_bad", ctx.lang))
        return
    guest = await ctx.db.get(User, ctx.ident.user_id)
    if action == "y" and guest is not None and guest.is_guest and guest.id != row.account_id:
        n = await accounts.records_count(ctx.db, guest)
        if n:
            await ctx.send(t("link_move", ctx.lang, n=n), R.kb([[(t("btn_move", ctx.lang), "lk:mv")],
                                                                [(t("btn_leave", ctx.lang), "lk:er")]]))
            return
    replaced = await idn.link(ctx.db, ctx.ident, row, move=(action == "mv"))
    idn.update_state(ctx.ident, link=None, sid=None)
    HISTORY.pop(ctx.ident.id, None)
    await ctx.db.commit()
    ctx._purposes = None
    await ctx.send(t("linked_ok", ctx.lang))
    for other in replaced:
        HISTORY.pop(other.id, None)
        try:
            await ctx.bot.send_message(idn.chat_id(other), t("link_replaced", other.lang or "en"))
        except TelegramError:
            pass
    if "core_service" not in await ctx.purposes(fresh=True):
        await send_notice(ctx)
    elif ctx.ident.adult is None:
        await ask_adult(ctx)


async def cmd_stop(ctx: Ctx, _arg: str = "") -> None:
    if idn.is_linked(ctx.ident):
        await idn.unlink(ctx.db, ctx.ident)
    ctx.ident.reminders_on = False
    ctx.ident.status = "stopped"
    idn.update_state(ctx.ident, sid=None)
    HISTORY.pop(ctx.ident.id, None)
    await ctx.db.execute(delete(ChannelJob).where(ChannelJob.identity_id == ctx.ident.id,
                                                  ChannelJob.kind.in_(("reminder", "refill"))))
    await ctx.send(t("stopped", ctx.lang))


async def cmd_delete(ctx: Ctx, _arg: str = "") -> None:
    if idn.is_linked(ctx.ident):
        await ctx.send(t("delete_linked", ctx.lang))
        return
    await ctx.send(t("delete_confirm", ctx.lang), R.kb([[(t("btn_delete", ctx.lang), "del:y")],
                                                         [(t("btn_cancel", ctx.lang), "del:n")]]))


async def delete_guest(ctx: Ctx) -> None:
    """A guest chat's data, crypto-shredded exactly as DELETE /me does; the identity row goes with the user."""
    from app.db import scope_to
    from app.models import HouseholdMember
    from app.routers.profile import erase_user

    if idn.is_linked(ctx.ident):
        await ctx.send(t("delete_linked", ctx.lang))
        return
    aid = ctx.ident.user_id
    lang = ctx.lang
    HISTORY.pop(ctx.ident.id, None)
    members = list(await ctx.db.scalars(select(HouseholdMember.member_id).where(HouseholdMember.user_id == aid)))
    for mid in members:
        await scope_to(ctx.db, mid, aid)
        await erase_user(ctx.db, mid, aid)
    await scope_to(ctx.db, aid)
    await ctx.db.execute(delete(ChannelIdentity).where(ChannelIdentity.id == ctx.ident.id))
    await erase_user(ctx.db, aid, aid)
    await ctx.db.commit()
    await ctx.bot.send_message(ctx.chat, t("deleted", lang))


PURPOSE_CODES = {"hs": "history_storage", "cl": "cloud", "gf": "cloud_llm_full", "cv": "cloud_voice"}


async def cmd_privacy(ctx: Ctx, _arg: str = "") -> None:
    s = get_settings()
    p = await ctx.purposes(fresh=True)
    on, off = t("on", ctx.lang), t("off", ctx.lang)
    cloud = all(x in p for x in CLOUD_PURPOSES)
    lines = [t("privacy_head", ctx.lang),
             f"• {t('btn_agree', ctx.lang)}: {on if 'core_service' in p else off}",
             f"• {t('btn_history', ctx.lang)}: {on if 'history_storage' in p else off}",
             f"• {t('btn_cloud', ctx.lang)}: {on if cloud else off}",
             f"• {t('privacy_photos', ctx.lang)}: {on if 'cloud_llm_full' in p else off}"]
    contact = s.grievance_officer_email or "(not set yet)"
    lines.append("\n" + t("privacy_contact", ctx.lang, email=R.esc(contact)))
    if s.telegram_privacy_url:
        lines.append(t("privacy_full", ctx.lang, url=R.esc(s.telegram_privacy_url)))
    rows = []
    for code, label, active in (("hs", t("btn_history", ctx.lang), "history_storage" in p),
                                ("cl", t("btn_cloud", ctx.lang), cloud),
                                ("gf", t("privacy_photos", ctx.lang), "cloud_llm_full" in p)):
        rows.append([(t("turn_off" if active else "turn_on", ctx.lang, what=label), f"pv:{'off' if active else 'on'}:{code}")])
    if "core_service" in p:
        rows.append([(t("turn_off", ctx.lang, what=t("btn_agree", ctx.lang)), "pv:off:cs")])
    await ctx.send("\n".join(lines), R.kb(rows))


async def privacy_action(ctx: Ctx, on: bool, code: str) -> None:
    if code == "cs":
        targets = ["core_service"]
    elif code == "cl":
        targets = CLOUD_PURPOSES
    else:
        targets = [PURPOSE_CODES.get(code, "")]
    targets = [x for x in targets if x]
    if not targets:
        return
    if on:
        if code == "gf":  # the photo consent is given only on its own wording
            await ctx.send(t("photo_consent", ctx.lang),
                           R.kb([[(t("btn_photo_yes", ctx.lang), "pc:y")], [(t("btn_photo_no", ctx.lang), "pc:n")]]))
            return
        await idn.grant(ctx.db, ctx.ident.user_id, targets)
    else:
        for p in targets:
            await idn.withdraw(ctx.db, ctx.ident.user_id, p)
        if "history_storage" in targets:
            HISTORY.pop(ctx.ident.id, None)
    await ctx.db.commit()
    ctx._purposes = None
    await ctx.send(t("updated", ctx.lang))


# ======================================================================= button taps
async def on_callback(ctx: Ctx, cq: dict) -> None:
    data = cq.get("data") or ""
    try:
        await ctx.bot.answer_callback_query(cq["id"])
    except TelegramError:
        pass
    head, _, rest = data.partition(":")
    msg = cq.get("message") or {}

    if head == "lang" and rest in LANG_CODES:
        ctx.ident.lang = ctx.lang = rest
        u = await ctx.db.get(User, ctx.ident.user_id)
        if u is not None and u.is_guest:
            u.preferred_lang = rest
        await _drop_buttons(ctx, msg)
        if "core_service" not in await ctx.purposes():
            await send_notice(ctx)
        elif ctx.ident.adult is None:
            await ask_adult(ctx)
        else:
            await ctx.send(t("lang_set", ctx.lang))
        return
    if head == "kl":
        await _drop_buttons(ctx, msg)
        if rest in LANG_CODES:
            ctx.ident.lang = ctx.lang = rest
            await ctx.send(t("lang_set", ctx.lang))
        return
    if head == "cs":
        await consent_tap(ctx, rest, msg)
        return
    if head == "age":
        ctx.ident.adult = rest == "y"
        await _drop_buttons(ctx, msg)
        if ctx.ident.adult:
            p = await ctx.purposes(fresh=True)
            await ctx.send(t("optional", ctx.lang), _optional_markup(ctx, p))
        else:
            await ctx.send(t("under18", ctx.lang))
        return
    if head == "lk":
        await _drop_buttons(ctx, msg)
        await link_action(ctx, rest)
        return
    if head == "del":
        await _drop_buttons(ctx, msg)
        if rest == "y":
            await delete_guest(ctx)
        else:
            await ctx.send(t("cancelled", ctx.lang))
        return
    if head == "pv":
        onoff, _, code = rest.partition(":")
        await _drop_buttons(ctx, msg)
        await privacy_action(ctx, onoff == "on", code)
        return
    if head == "pc":  # the photo consent
        await _drop_buttons(ctx, msg)
        if rest == "y":
            await idn.grant(ctx.db, ctx.ident.user_id, ["cloud_llm_full"])
            await ctx.db.commit()
            ctx._purposes = None
            if (idn.get_state(ctx.ident).get("photo") or {}).get("kind"):
                await read_photo(ctx)
            else:
                await ctx.send(t("updated", ctx.lang))
        else:
            idn.update_state(ctx.ident, photo=None)  # dropped at once
            await ctx.send(t("photo_declined", ctx.lang))
        return
    if head == "vc":
        await _drop_buttons(ctx, msg)
        st = idn.get_state(ctx.ident)
        v = st.get("voice")
        idn.update_state(ctx.ident, voice=None)
        if rest == "on":
            await idn.grant(ctx.db, ctx.ident.user_id, ["cloud_speech"])
            await ctx.db.commit()
            ctx._purposes = None
            if v and not idn.expired(v.get("at"), 1):
                await transcribe_and_confirm(ctx, v["file_id"], v.get("mime") or "audio/ogg")
        else:
            await ctx.send(t("voice_retry", ctx.lang))
        return

    # everything below needs the notice agreed and an adult
    if not await ctx.ready():
        await ctx.send(t("need_consent", ctx.lang))
        return
    if head == "qr":
        await _drop_buttons(ctx, msg)
        await on_text(ctx, t("btn_yes" if rest == "y" else "btn_no", ctx.lang))
    elif head == "v":
        await _drop_buttons(ctx, msg)
        heard = idn.get_state(ctx.ident).get("heard")
        idn.update_state(ctx.ident, heard=None)
        if rest == "ok" and heard:
            await on_text(ctx, heard, from_voice=True)
        else:
            await ctx.send(t("voice_retry", ctx.lang))
    elif head == "ph":
        await _drop_buttons(ctx, msg)
        await photo_kind_chosen(ctx, "lab" if rest == "lab" else "rx")
    elif head == "ro":
        action, _, job_id = rest.partition(":")
        await readout_action(ctx, action, job_id, cq)
    elif head == "d":
        parts = rest.split(":")
        if len(parts) == 4:
            await dose_action(ctx, parts[0], parts[1], parts[2], parts[3], cq)
    elif head == "rm":
        await _drop_buttons(ctx, msg)
        if rest == "on":
            ctx.ident.reminders_on = True
            await ctx.send(t("reminders_on", ctx.lang))
            await cmd_reminders(ctx)
        elif rest == "off":
            ctx.ident.reminders_on = False
            await ctx.send(t("reminders_off", ctx.lang))
        elif rest == "times":
            await ask_time(ctx, "morning")
    elif head == "rt":
        code, _, hhmm = rest.partition(":")
        slot = R.CODE_SLOT.get(code)
        val = f"{hhmm[:2]}:{hhmm[2:]}"
        if slot in ("morning", "afternoon", "night") and val in bot_times():
            ctx.ident.reminder_times = {**(ctx.ident.reminder_times or {}), slot: val}
            await _drop_buttons(ctx, msg)
            nxt = {"morning": "afternoon", "afternoon": "night"}.get(slot)
            if nxt:
                await ask_time(ctx, nxt)
            else:
                await cmd_reminders(ctx)
    elif head == "who":
        await _drop_buttons(ctx, msg)
        if rest == "self":
            ctx.ident.profile_id = None
            name = t("who_self", ctx.lang)
        else:
            people = dict(await idn.members(ctx.db, ctx.ident.user_id))
            if rest not in people:
                return
            ctx.ident.profile_id = rest
            name = people[rest]
        idn.update_state(ctx.ident, sid=None)
        HISTORY.pop(ctx.ident.id, None)
        await ctx.send(t("who_set", ctx.lang, name=R.esc(name)))


async def consent_tap(ctx: Ctx, which: str, msg: dict) -> None:
    if which == "core":
        await idn.grant(ctx.db, ctx.ident.user_id, ["core_service"])
        await ctx.db.commit()
        ctx._purposes = None
        await _drop_buttons(ctx, msg)
        if ctx.ident.adult is None:
            await ask_adult(ctx)
        elif ctx.ident.adult:
            await ctx.send(t("optional", ctx.lang), _optional_markup(ctx, await ctx.purposes(fresh=True)))
        else:
            await ctx.send(t("under18", ctx.lang))
        return
    if which in ("hist", "cloud"):
        p = await ctx.purposes(fresh=True)
        targets = ["history_storage"] if which == "hist" else CLOUD_PURPOSES
        if all(x in p for x in targets):
            for x in targets:
                await idn.withdraw(ctx.db, ctx.ident.user_id, x)
        else:
            await idn.grant(ctx.db, ctx.ident.user_id, targets)
        await ctx.db.commit()
        p = await ctx.purposes(fresh=True)
        if msg.get("message_id"):
            try:
                await ctx.bot.edit_reply_markup(ctx.chat, msg["message_id"], _optional_markup(ctx, p))
            except TelegramError:
                pass
        return
    if which == "done":
        await _drop_buttons(ctx, msg)
        await ctx.send(t("ready", ctx.lang))


async def send_reminder(db: AsyncSession, bot: Bot, ident: ChannelIdentity, payload: dict) -> None:
    """A reminder job from the tick: one message per profile with each medicine and Taken / Skip / Snooze."""
    lang = ident.lang or "en"
    chat = idn.chat_id(ident)
    head = t("remind_msg", lang, slot=R.slot_name(payload["slot"], lang))
    if payload.get("late"):
        head += " " + t("sent_late", lang)
    if payload.get("name"):
        head += "\n" + t("remind_for", lang, name=R.esc(payload["name"]))
    await bot.send_message(chat, head)
    for it in payload.get("items", []):
        await bot.send_message(chat, f"💊 <b>{R.esc(it['name'])}</b>",
                               reply_markup=dose_buttons(lang, it["medication_id"], payload["slot"], payload["day"],
                                                         snooze=True))


async def send_refills(db: AsyncSession, bot: Bot, ident: ChannelIdentity, payload: dict) -> None:
    lang = ident.lang or "en"
    text = refill_text(payload.get("rows") or [], lang)
    if text:
        if payload.get("name"):
            text = t("remind_for", lang, name=R.esc(payload["name"])) + "\n" + text
        await bot.send_message(idn.chat_id(ident), text)

