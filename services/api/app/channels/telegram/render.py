"""Results -> Telegram HTML text and inline keyboards, in the person's language.

Telegram HTML allows <b>, <i>, <a>, <code>; everything that came from a model, a record or the person is escaped
here. Messages stay under the 4,096-character limit: long answers are split at 3,500 characters, summary first."""
from __future__ import annotations

import html
import re

from app.channels.telegram.texts import S, t

SPLIT_AT = 3500


def esc(s: object) -> str:
    return html.escape(str(s if s is not None else ""), quote=False)


def md_to_html(text: str) -> str:
    """Model answers use light Markdown (**bold**, *italic*, bullets). Escape, then turn the bold/italic marks into
    Telegram HTML; anything else stays plain text."""
    s = esc(text or "")
    s = re.sub(r"\*\*(.+?)\*\*", r"<b>\1</b>", s, flags=re.S)
    s = re.sub(r"(?<![\w*])\*(?!\s)([^*\n]+?)\*(?!\w)", r"<i>\1</i>", s)
    s = re.sub(r"(?m)^\s*[-*]\s+", "• ", s)
    s = re.sub(r"(?m)^#{1,6}\s*", "", s)
    return s


def _isolate(s: str) -> str:
    """Keep a Latin medicine name or a number in its own left-to-right run inside Urdu (right-to-left) text."""
    return "\u2066" + s + "\u2069"


def split(text: str, limit: int = SPLIT_AT) -> list[str]:
    """Split at paragraph, then line, then sentence breaks; never inside an HTML tag."""
    text = text.strip()
    if len(text) <= limit:
        return [text] if text else []
    parts: list[str] = []
    while len(text) > limit:
        cut = -1
        for sep in ("\n\n", "\n", ". ", "। ", " "):
            cut = text.rfind(sep, 0, limit)
            if cut > limit // 3:
                cut += len(sep)
                break
        if cut <= 0:
            cut = limit
        head = text[:cut]
        # do not cut inside a tag: move the cut before an unclosed "<"
        lt, gt = head.rfind("<"), head.rfind(">")
        if lt > gt:
            head, cut = head[:lt], lt
        parts.append(_balance(head.strip()))
        text = _carry(head) + text[cut:].strip()
    if text.strip():
        parts.append(_balance(text.strip()))
    return parts


_TAG = re.compile(r"<(/?)(b|i|code)>")


def _open_tags(s: str) -> list[str]:
    stack: list[str] = []
    for close, name in _TAG.findall(s):
        if close:
            if stack and stack[-1] == name:
                stack.pop()
        else:
            stack.append(name)
    return stack


def _balance(s: str) -> str:
    return s + "".join(f"</{n}>" for n in reversed(_open_tags(s)))


def _carry(s: str) -> str:
    return "".join(f"<{n}>" for n in _open_tags(s))


def kb(rows: list[list[tuple[str, str]]]) -> dict:
    """Inline keyboard from rows of (label, callback data). Callback data must stay within 64 bytes."""
    out = []
    for row in rows:
        r = []
        for label, data in row:
            if len(data.encode()) > 64:
                raise ValueError(f"callback data too long: {data!r}")
            r.append({"text": label[:60], "callback_data": data})
        out.append(r)
    return {"inline_keyboard": out}


def location_keyboard(lang: str) -> dict:
    return {"keyboard": [[{"text": t("btn_location", lang), "request_location": True}]],
            "resize_keyboard": True, "one_time_keyboard": True}


def emergency_text(lang: str, red_flag: dict | None = None) -> str:
    """The red-flag messages (when a rule fired), then the numbers. Never empty."""
    lines: list[str] = []
    if red_flag and red_flag.get("triggered"):
        for m in red_flag.get("messages") or []:
            lines.append("⚠️ <b>" + esc(m) + "</b>")
    lines.append(t("emergency", lang))
    return "\n\n".join(lines)


# ------------------------------------------------------------------ consultation answers
def _followup(payload: dict) -> dict | None:
    clin = payload.get("clinical") if isinstance(payload.get("clinical"), dict) else {}
    fq = clin.get("followup_question") if isinstance(clin, dict) else None
    return fq if isinstance(fq, dict) and fq.get("question") else None


def answer_messages(payload: dict, lang: str) -> list[tuple[str, dict | None]]:
    """A chat "answer" payload -> [(text, reply_markup)]: the answer (split if long), the follow-up question with
    quick replies when the interview asks one, and the disclaimer at the end of a concluded answer."""
    out: list[tuple[str, dict | None]] = []
    reply = md_to_html(payload.get("reply") or "")
    fq = _followup(payload)
    structured = payload.get("structured") if isinstance(payload.get("structured"), dict) else {}
    extra: list[str] = []
    if not fq and structured:
        urg = structured.get("urgency") or ((structured.get("possible_conditions") or [{}])[0] or {}).get("urgency")
        spec = structured.get("specialist")
        if spec and esc(spec) not in reply:
            extra.append("👩‍⚕️ " + esc(spec))
        if urg == "emergency" and "108" not in reply:
            extra.append("🚑 <b>108 / 112</b>")
    body = reply + ("\n\n" + "\n".join(extra) if extra else "")
    chunks = split(body)
    for c in chunks:
        out.append((c, None))
    if fq:
        q = md_to_html(fq["question"])
        markup = None
        if fq.get("answer_type") == "yes_no":
            markup = kb([[(t("btn_yes", lang), "qr:y"), (t("btn_no", lang), "qr:n")]])
        if q and q not in reply:
            out.append((f"<b>{q}</b>", markup))
        elif markup and out:
            out[-1] = (out[-1][0], markup)
    else:
        disc = t("disclaimer", lang)
        if out and len(out[-1][0]) + len(disc) + 4 < SPLIT_AT:
            out[-1] = (out[-1][0] + "\n\n<i>" + esc(disc) + "</i>", out[-1][1])
        else:
            out.append(("<i>" + esc(disc) + "</i>", None))
    return out


# ------------------------------------------------------------------ readouts
def _slot_code(freq: dict | None) -> str:
    if not freq:
        return ""
    if freq.get("code"):
        return str(freq["code"])
    parts = [str(int(freq.get(s) or 0)) for s in ("morning", "afternoon", "night")]
    return "-".join(parts) if any(p != "0" for p in parts) else ""


def rx_readout(parsed: dict, lang: str, rtl: bool = False) -> str:
    meds = parsed.get("medications") or []
    if not meds:
        return t("nothing_read", lang)
    lines = [t("rx_head", lang)]
    for i, m in enumerate(meds, 1):
        name = " ".join(x for x in (m.get("name"), m.get("strength")) if x) or "?"
        name = _isolate(esc(name)) if rtl else esc(name)
        bits = []
        code = _slot_code(m.get("frequency") if isinstance(m.get("frequency"), dict) else None)
        if code:
            bits.append(esc(code))
        if m.get("duration_days"):
            bits.append(f"{int(m['duration_days'])} d")
        if m.get("timing"):
            bits.append(esc(str(m["timing"]).replace("_", " ")))
        line = f"{i}. <b>{name}</b>" + (" · " + " · ".join(bits) if bits else "")
        salts = m.get("composition") or m.get("salts")
        if isinstance(salts, list):
            salts = ", ".join(" ".join(str(x.get(k) or "") for k in ("generic", "strength")).strip()
                              if isinstance(x, dict) else str(x) for x in salts)
        if salts:
            line += f"\n   {esc(t('contains', lang))}: {esc(salts)}"
        price = m.get("price") or m.get("price_view") or {}
        ja = (price.get("janaushadhi") or price.get("ja")) if isinstance(price, dict) else None
        if isinstance(ja, dict) and ja.get("per_unit_inr"):
            line += f"\n   {esc(t('ja', lang))}: {t('per_unit', lang, p=_money(ja['per_unit_inr']))}"
        if m.get("needs_review"):
            line += " ❓"
        lines.append(line)
    for a in (parsed.get("alerts") or [])[:4]:
        lines.append("⚠️ " + esc(a.get("text", "") if isinstance(a, dict) else a))
    lines.append("<i>" + esc(t("check_paper", lang)) + "</i>")
    return "\n".join(lines)


def lab_readout(results: list[dict], lang: str) -> str:
    if not results:
        return t("nothing_read", lang)
    lines = [t("lab_head", lang)]
    for r in results[:40]:
        flag = {"H": " ⬆️", "L": " ⬇️"}.get(r.get("flag") or "", "")
        val = r.get("value_text") or (f"{r['value']:g}" if isinstance(r.get("value"), (int, float)) else "")
        rng = ""
        if r.get("ref_low") is not None and r.get("ref_high") is not None:
            rng = f" ({r['ref_low']:g}–{r['ref_high']:g})"
        lines.append(f"• {esc(r.get('display') or r.get('test_name'))}: <b>{esc(val)}</b> {esc(r.get('unit') or '')}{esc(rng)}{flag}")
    if len(results) > 40:
        lines.append(f"… +{len(results) - 40}")
    lines.append("<i>" + esc(t("check_paper", lang)) + "</i>")
    return "\n".join(lines)


def _money(v: float) -> str:
    return f"{v:.2f}".rstrip("0").rstrip(".")


# ------------------------------------------------------------------ medicine lookup
def medicine_text(results: list[dict], alts: dict | None, lang: str) -> str:
    if not results:
        return t("medicine_none", lang)
    top = results[0]
    lines = [f"<b>{esc(top.get('name'))}</b>"]
    if top.get("salts"):
        lines.append(f"{esc(t('contains', lang))}: {esc(top['salts'])}")
    unit = (top.get("price") or {}).get("per_unit_inr")
    if unit:
        lines.append(t("per_unit", lang, p=_money(unit)))
    if alts and alts.get("alternatives"):
        lines.append("")
        lines.append(f"<b>{esc(t('same_salt', lang))}</b>")
        for a in alts["alternatives"][:4]:
            u = (a.get("price") or {}).get("per_unit_inr")
            tag = f" ({esc(t('ja', lang))})" if a.get("is_janaushadhi") else ""
            lines.append(f"• {esc(a.get('name'))}{tag}" + (f": {t('per_unit', lang, p=_money(u))}" if u else ""))
        for w in (alts.get("warnings") or [])[:1]:
            lines.append("⚠️ " + esc(w))
    lines.append("")
    lines.append("<i>" + esc(t("ask_pharmacist", lang)) + "</i>")
    others = [r.get("name") for r in results[1:4] if r.get("name")]
    if others:
        lines.append("\n" + " · ".join(esc(o) for o in others))
    return "\n".join(lines)


def slot_name(slot: str, lang: str) -> str:
    return t(f"slot_{slot}", lang) if f"slot_{slot}" in S else slot


SLOT_CODE = {"morning": "m", "afternoon": "a", "night": "n", "as_needed": "x"}
CODE_SLOT = {v: k for k, v in SLOT_CODE.items()}
