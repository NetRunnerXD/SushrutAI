"""The medical history report as a PDF a doctor can read in a minute.

Laid out as HTML + CSS and set with PyMuPDF's Story (tables, wrapping, page breaks), then a second pass draws the
running header and "Page x of y" footer on every page. Fonts are MuPDF's built-in ones (Nimbus Sans, Charis SIL, and
Noto fallbacks for Devanagari/₹/symbols), so nothing has to be installed on the server.

`render_report(ctx)` is pure (no database): `generate_medical_history_pdf` gathers the context.
"""
from __future__ import annotations

import html
import io
import re
from datetime import datetime, timedelta, timezone
from typing import Any

import pymupdf

# ---- page geometry (points; A4 = 595 x 842)
W, H = 595.0, 842.0
MX = 44.0                    # side margin
TOP, BOTTOM = 56.0, 58.0     # room for the running header / footer
BODY = pymupdf.Rect(MX, TOP, W - MX, H - BOTTOM)

# ---- colours: white paper, dark ink, one teal accent (the app's brand), red/amber only for findings
INK, MUTED, LINE, SOFT = "#16202A", "#5B6875", "#D9E0E6", "#F3F6F8"
ACCENT, ACCENT_SOFT = "#0E6F68", "#E5F2F0"
DANGER, DANGER_SOFT = "#B42318", "#FDECEA"
WARN, WARN_SOFT = "#A15C07", "#FEF3E2"

IST = timezone(timedelta(hours=5, minutes=30))

# vitals: label, unit, normal range (the same ranges the app shows)
VITALS: dict[str, tuple[str, str, float | None, float | None]] = {
    "bp_sys": ("Blood pressure, upper (systolic)", "mmHg", 90, 129),
    "bp_dia": ("Blood pressure, lower (diastolic)", "mmHg", 60, 84),
    "glucose_f": ("Fasting blood sugar", "mg/dL", 70, 99),
    "glucose_pp": ("Blood sugar after a meal", "mg/dL", 70, 139),
    "glucose_r": ("Random blood sugar", "mg/dL", 70, 139),
    "hr": ("Pulse", "bpm", 60, 100),
    "spo2": ("Oxygen saturation (SpO₂)", "%", 95, 100),
    "temp": ("Temperature", "°C", 36.1, 37.2),
    "rr": ("Breathing rate", "/min", 12, 20),
    "weight": ("Weight", "kg", None, None),
    "waist": ("Waist", "cm", None, None),
}
VITAL_ORDER = list(VITALS)

STATUS_WORDS = {
    "pending_clinician_review": "Awaiting doctor review",
    "reviewed": "Reviewed by a doctor",
    "completed": "Completed",
}

CSS = f"""
* {{ font-family: sans-serif; color: {INK}; }}
body {{ font-size: 9.5pt; line-height: 1.35; }}
p {{ margin: 0; }}
.brand {{ font-size: 9pt; font-weight: bold; color: {ACCENT}; letter-spacing: 0.4pt; }}
.title {{ font-family: serif; font-size: 22pt; font-weight: bold; margin: 2pt 0 2pt 0; }}
.meta {{ font-size: 8.5pt; color: {MUTED}; }}
table {{ border-collapse: collapse; width: 100%; }}
td, th {{ vertical-align: top; text-align: left; }}
.patient td {{ padding: 6pt 8pt; }}
.k {{ font-size: 7.5pt; color: {MUTED}; }}
.v {{ font-size: 10.5pt; font-weight: bold; }}
.glance td {{ padding: 8pt 9pt; border: 0.75pt solid {LINE}; }}
.num {{ font-size: 17pt; font-weight: bold; }}
.num-danger {{ font-size: 17pt; font-weight: bold; color: {DANGER}; }}
.num-ok {{ font-size: 17pt; font-weight: bold; color: {ACCENT}; }}
.alert td {{ padding: 8pt 10pt 8pt 13pt; }}
.alert-h {{ font-weight: bold; color: {DANGER}; font-size: 9pt; }}
h2 {{ font-size: 12pt; font-weight: bold; color: {ACCENT}; margin: 16pt 0 5pt 0; padding: 0 0 3pt 0;
      border-bottom: 1pt solid {ACCENT}; }}
h3 {{ font-size: 9.5pt; font-weight: bold; margin: 8pt 0 3pt 0; }}
.grid th {{ font-size: 7.5pt; font-weight: bold; color: {MUTED}; padding: 4pt 6pt; border-bottom: 0.75pt solid {LINE};
          }}
.grid td {{ padding: 4pt 6pt; border-bottom: 0.5pt solid {LINE}; }}
.r {{ text-align: right; }}
.mono {{ color: {MUTED}; }}
.tag-high {{ font-size: 7.5pt; font-weight: bold; color: {DANGER}; }}
.tag-low {{ font-size: 7.5pt; font-weight: bold; color: {WARN}; }}
.tag-ok {{ font-size: 7.5pt; color: {MUTED}; }}
.muted {{ color: {MUTED}; }}
.empty {{ color: {MUTED}; padding: 2pt 0; }}
.consult {{ padding: 8pt 0 8pt 0; border-bottom: 0.5pt solid {LINE}; }}
.consult p {{ margin-top: 2pt; }}
.when {{ font-size: 8pt; color: {MUTED}; }}
.cc {{ font-size: 10pt; font-weight: bold; }}
.note td {{ padding: 9pt 10pt; }}
.note p {{ font-size: 8pt; color: {MUTED}; }}
.note b {{ font-size: 8pt; }}
"""


def _e(v: Any) -> str:
    return html.escape("" if v is None else str(v))


def _num(v: Any) -> str:
    if isinstance(v, (int, float)):
        return f"{v:g}"
    return _e(v)


def _date(iso: str | None, with_time: bool = False) -> str:
    if not iso:
        return "—"
    try:
        d = datetime.fromisoformat(str(iso).replace("Z", "+00:00"))
    except ValueError:
        return _e(iso)
    if d.tzinfo is None:
        d = d.replace(tzinfo=timezone.utc)
    d = d.astimezone(IST)
    out = f"{d.day} {d.strftime('%b %Y')}"
    return f"{out}, {d.strftime('%I:%M %p').lstrip('0')}" if with_time else out


def _range(lo: Any, hi: Any) -> str:
    if lo is not None and hi is not None:
        return f"{_num(lo)}–{_num(hi)}"
    if lo is not None:
        return f"≥ {_num(lo)}"
    if hi is not None:
        return f"≤ {_num(hi)}"
    return "—"


def _status(v: Any, lo: Any, hi: Any, flag: str | None = None) -> str | None:
    if flag in ("H", "L"):
        return "high" if flag == "H" else "low"
    if not isinstance(v, (int, float)):
        return None
    if hi is not None and v > hi:
        return "high"
    if lo is not None and v < lo:
        return "low"
    return "normal" if (lo is not None or hi is not None) else None


def _tag(st: str | None) -> str:
    if st == "high":
        return '<span class="tag-high">↑ HIGH</span>'
    if st == "low":
        return '<span class="tag-low">↓ LOW</span>'
    if st == "normal":
        return '<span class="tag-ok">In range</span>'
    return '<span class="tag-ok">—</span>'


def _section(title: str, body: str) -> str:
    sid = "s-" + "".join(ch for ch in title.lower() if ch.isalnum())[:24]
    return f'<h2 id="{sid}">{_e(title)}</h2>{body}'


def _empty(text: str) -> str:
    return f'<p class="empty">{_e(text)}</p>'


def _html(ctx: dict[str, Any]) -> str:
    twin = ctx["twin"]
    demo = twin.get("demographics") or {}
    cur = twin.get("current_state") or {}
    hist = twin.get("historical_state") or {}
    allergies = twin.get("allergies") or []
    conds = cur.get("conditions") or []
    past_conds = hist.get("conditions") or []
    meds = cur.get("medications") or []
    vitals = cur.get("vitals") or {}
    labs = twin.get("lab_reports") or []
    symptoms = cur.get("symptoms") or []
    summaries = ctx.get("summaries") or []

    lab_status = [_status(l.get("value"), l.get("ref_low"), l.get("ref_high"), l.get("flag")) for l in labs]
    out_of_range = sum(1 for s in lab_status if s in ("high", "low"))

    def cell(k: str, v: Any) -> str:
        return f'<td><p class="k">{_e(k)}</p><p class="v">{_e(v) if v not in (None, "") else "—"}</p></td>'

    height = f"{_num(demo.get('height_cm'))} cm" if demo.get("height_cm") else None
    sex = {"m": "Male", "f": "Female", "male": "Male", "female": "Female"}.get(str(demo.get("sex") or "").lower(), demo.get("sex"))
    parts: list[str] = [
        '<p class="brand">SUSHRUTAI</p>',
        '<p class="title">Medical history report</p>',
        f'<p class="meta">Prepared {_e(ctx["generated"])} IST &#160;&#160;|&#160;&#160; Report {_e(ctx["ref"])}</p>',
        '<table class="patient" style="margin-top:10pt"><tr class="soft">',
        cell("Patient", ctx["patient"]), cell("Age", f"{demo['age']} years" if demo.get("age") is not None else None),
        cell("Sex", sex), cell("Blood group", demo.get("blood_group")), cell("Height", height),
        "</tr></table>",
    ]

    def tile(label: str, n: int | str, tone: str) -> str:
        return f'<td style="width:25%"><p class="{tone}">{n}</p><p class="k">{_e(label)}</p></td>'

    parts.append('<table class="glance" style="margin-top:8pt"><tr>'
                 + (tile("Known allergies", len(allergies), "num-danger") if allergies
                    else tile("No allergies recorded (not confirmed absent)", "—", "num"))
                 + tile("Active conditions", len(conds), "num")
                 + tile("Current medicines", len(meds), "num")
                 + tile("Lab results outside range", out_of_range, "num-danger" if out_of_range else "num-ok")
                 + "</tr></table>")

    if allergies:
        items = "; ".join(
            _e(a.get("substance")) + (f" ({_e(a.get('severity'))})" if a.get("severity") else "") for a in allergies)
        parts.append(f'<table class="alert" style="margin-top:8pt"><tr class="alert"><td><p class="alert-h">ALLERGIES</p>'
                     f'<p>{items}</p></td></tr></table>')

    # conditions
    body = ""
    if conds:
        body += '<table class="grid"><tr><th>Condition</th><th width="18%">Code</th><th width="22%">Status</th></tr>'
        for c in conds:
            code = c.get("icd10") or c.get("snomed_code") or "—"
            ver = (c.get("verification_status") or "").replace("_", " ") or "active"
            body += f"<tr><td><b>{_e(c.get('name'))}</b></td><td class='mono'>{_e(code)}</td><td>{_e(ver.capitalize())}</td></tr>"
        body += "</table>"
    else:
        body += _empty("No active conditions recorded.")
    if past_conds:
        body += "<h3>Past or resolved</h3><p>" + ", ".join(_e(c.get("name")) for c in past_conds) + "</p>"
    parts.append(_section("Conditions", body))

    # medicines
    if meds:
        body = '<table class="grid"><tr><th>Medicine</th><th width="30%">Dose</th><th width="20%">Since</th></tr>'
        for m in meds:
            body += (f"<tr><td><b>{_e(m.get('name'))}</b></td><td>{_e(m.get('dose') or 'Not recorded')}</td>"
                     f"<td>{_date(m.get('start_date'))}</td></tr>")
        body += "</table>"
    else:
        body = _empty("No current medicines recorded.")
    parts.append(_section("Current medicines", body))

    # vitals
    if vitals:
        body = ('<table class="grid"><tr><th>Measure</th><th class="r" width="16%">Latest</th>'
                '<th class="r" width="16%">Normal</th><th width="13%">Status</th><th width="15%">Measured</th>'
                '<th class="r" width="10%">Earlier</th></tr>')
        for vt in sorted(vitals, key=lambda k: VITAL_ORDER.index(k) if k in VITAL_ORDER else 99):
            v = vitals[vt]
            label, unit, lo, hi = VITALS.get(vt, (vt, v.get("unit") or "", None, None))
            st = _status(v.get("value"), lo, hi)
            n_prev = len((hist.get("vitals") or {}).get(vt, []))
            row_cls = f' class="{st}"' if st in ("high", "low") else ""
            body += (f"<tr{row_cls}><td>{_e(label)}</td><td class='r'><b>{_num(v.get('value'))}</b> "
                     f"<span class='muted'>{_e(v.get('unit') or unit)}</span></td><td class='r muted'>{_range(lo, hi)}</td>"
                     f"<td>{_tag(st)}</td><td>{_date(v.get('measured_at'))}</td><td class='r muted'>{n_prev or '—'}</td></tr>")
        body += "</table>"
    else:
        body = _empty("No vitals recorded.")
    parts.append(_section("Vital signs", body))

    # lab results, newest first; out-of-range rows tinted
    if labs:
        body = ('<table class="grid"><tr><th>Test</th><th class="r" width="18%">Result</th>'
                '<th class="r" width="17%">Reference</th><th width="12%">Flag</th><th width="15%">Date</th></tr>')
        for l, st in zip(labs[:30], lab_status):
            row_cls = f' class="{st}"' if st in ("high", "low") else ""
            body += (f"<tr{row_cls}><td>{_e(l.get('test_name'))}</td><td class='r'><b>{_num(l.get('value'))}</b> "
                     f"<span class='muted'>{_e(l.get('unit') or '')}</span></td>"
                     f"<td class='r muted'>{_range(l.get('ref_low'), l.get('ref_high'))}</td><td>{_tag(st)}</td>"
                     f"<td>{_date(l.get('observed_at'))}</td></tr>")
        body += "</table>"
        if len(labs) > 30:
            body += f'<p class="muted" style="margin-top:4pt">Showing the 30 most recent of {len(labs)} results.</p>'
    else:
        body = _empty("No laboratory results recorded.")
    parts.append(_section("Laboratory results", body))

    if symptoms:
        body = '<table class="grid"><tr><th>Symptom</th><th width="18%">Severity</th><th width="22%">Duration</th><th width="18%">Last reported</th></tr>'
        for s in symptoms[:15]:
            body += (f"<tr><td>{_e(s.get('name'))}</td><td>{_e((s.get('severity') or '—'))}</td>"
                     f"<td>{_e(s.get('duration_text') or '—')}</td><td>{_date(s.get('last_reported_at'))}</td></tr>")
        body += "</table>"
        parts.append(_section("Current symptoms", body))

    # consultations
    if summaries:
        body = ""
        for s in summaries[:8]:
            bits = []
            syms = ", ".join(_e(x) for x in (s.get("symptoms") or []))
            if syms:
                bits.append(f"<b>Symptoms:</b> {syms}")
            if s.get("duration") or s.get("severity"):
                bits.append(" &#160;".join(x for x in (
                    f"<b>Duration:</b> {_e(s.get('duration'))}" if s.get("duration") else "",
                    f"<b>Severity:</b> {_e(s.get('severity'))}" if s.get("severity") else "") if x))
            concerns = ", ".join(_e(c.get("condition")) for c in (s.get("possible_health_concerns") or [])[:4] if c.get("condition"))
            if concerns:
                bits.append(f"<b>Possible concerns (not confirmed):</b> {concerns}")
            tests = ", ".join(_e(x) for x in (s.get("suggested_investigations") or []) if x)
            if s.get("suggested_specialist") or tests:
                bits.append(" &#160;".join(x for x in (
                    f"<b>Specialist:</b> {_e(s.get('suggested_specialist'))}" if s.get("suggested_specialist") else "",
                    f"<b>Suggested tests:</b> {tests}" if tests else "") if x))
            status = STATUS_WORDS.get(s.get("doctor_consultation_status") or "", "")
            when = _date(s.get("date_and_time"), with_time=True) + (f" &#160;|&#160; {_e(status)}" if status else "")
            body += (f'<div class="consult"><p class="when">{when}</p><p class="cc">{_e(s.get("main_complaint") or "Consultation")}</p>'
                     + "".join(f"<p>{b}</p>" for b in bits) + "</div>")
    else:
        body = _empty("No consultations recorded.")
    parts.append(_section("Recent consultations with SushrutAI", body))

    parts.append(
        '<table class="note" style="margin-top:16pt"><tr class="soft"><td><p><b>About this report.</b> It brings together what the patient '
        'entered and the documents they uploaded to SushrutAI. Values read from photos and PDFs by software can contain '
        'errors, and "possible concerns" are not diagnoses. Please confirm anything clinically important against the '
        'original documents and your own examination.</p></td></tr></table>')
    return _mark_fills(f"<body>{''.join(parts)}</body>")


# Fills are drawn by render_report, not by CSS: MuPDF's Story repaints table backgrounds onto later pages. Rows that
# need one get an id ("fill-<tone>-<n>"), their positions are read back after layout, and the colour goes in under the text.
FILLS = {"soft": SOFT, "high": DANGER_SOFT, "low": WARN_SOFT, "alert": DANGER_SOFT}


def _mark_fills(doc: str) -> str:
    n = iter(range(1, 1_000_000))
    doc = re.sub(r"<tr><th", lambda m: f'<tr id="fill-soft-{next(n)}"><th', doc)
    return re.sub(r'<tr class="(soft|high|low|alert)">', lambda m: f'<tr id="fill-{m[1]}-{next(n)}">', doc)


def _rgb(hex_: str) -> tuple[float, float, float]:
    return tuple(int(hex_[i:i + 2], 16) / 255 for i in (1, 3, 5))  # type: ignore[return-value]


def _chrome(doc: pymupdf.Document, ctx: dict[str, Any]) -> None:
    """Running header (pages 2+) and footer (every page): who this is about, and where you are in it."""
    n = doc.page_count
    font, bold = pymupdf.Font("helv"), pymupdf.Font("hebo")
    accent, muted, line = _rgb(ACCENT), _rgb(MUTED), _rgb(LINE)
    for i, page in enumerate(doc):
        tw = pymupdf.TextWriter(page.rect)
        if i > 0:
            tw.append((MX, 34), "SUSHRUTAI", font=bold, fontsize=7.5)
            tw.append((MX + bold.text_length("SUSHRUTAI  ", 7.5), 34), f"Medical history report  |  {ctx['patient']}",
                      font=font, fontsize=7.5)
            page.draw_line((MX, 41), (W - MX, 41), color=line, width=0.6)
        tw.write_text(page, color=accent if i > 0 else muted)
        foot = pymupdf.TextWriter(page.rect)
        left = f"{ctx['patient']}  |  Report {ctx['ref']}  |  For information; confirm clinically"
        foot.append((MX, H - 30), left, font=font, fontsize=7)
        right = f"Page {i + 1} of {n}"
        foot.append((W - MX - font.text_length(right, 7), H - 30), right, font=font, fontsize=7)
        page.draw_line((MX, H - 42), (W - MX, H - 42), color=line, width=0.6)
        foot.write_text(page, color=muted)


def _layout(body: str, breaks: set[str]) -> tuple[bytes, set[str], list]:
    """Set the story into pages; also return the section headings that landed too near a page foot to keep their
    first rows with them (the caller moves those to the next page and sets it again)."""
    css = CSS + "".join(f"#{b} {{ page-break-before: always; }}" for b in breaks)
    story = pymupdf.Story(html=body, user_css=css)
    stranded: set[str] = set()
    fills: list[tuple[int, str, tuple[float, float, float, float]]] = []
    page_no = 0

    def seen(pos: Any) -> None:
        if not pos.open_close & 1 or not pos.id:
            return
        if pos.id.startswith("s-") and pos.rect[1] > BODY.y1 - 90:
            stranded.add(pos.id)
        elif pos.id.startswith("fill-"):
            fills.append((page_no, pos.id.split("-")[1], tuple(pos.rect)))

    buf = io.BytesIO()
    writer = pymupdf.DocumentWriter(buf)
    more = 1
    while more:
        dev = writer.begin_page(pymupdf.Rect(0, 0, W, H))
        more, _ = story.place(BODY)
        story.element_positions(seen)
        story.draw(dev)
        writer.end_page()
        page_no += 1
    writer.close()
    return buf.getvalue(), stranded, fills


def render_report(ctx: dict[str, Any]) -> bytes:
    """ctx: {"twin": build_digital_twin(...), "summaries": [...], "patient": str, "ref": str, "generated": str}."""
    body, breaks = _html(ctx), set()
    for _ in range(4):
        pdf, stranded, fills = _layout(body, breaks)
        if not stranded - breaks:
            break
        breaks |= stranded
    doc = pymupdf.open("pdf", pdf)
    for page_no, tone, r in fills:
        page = doc[page_no]
        if tone == "alert":  # drawn first: each underlay goes beneath the one before it
            page.draw_rect(pymupdf.Rect(r[0], r[1], r[0] + 3, r[3]), color=None, fill=_rgb(DANGER), width=0, overlay=False)
        page.draw_rect(pymupdf.Rect(r), color=None, fill=_rgb(FILLS[tone]), width=0, overlay=False)
    _chrome(doc, ctx)
    doc.set_metadata({"title": f"Medical history report - {ctx['patient']}", "author": "SushrutAI",
                      "subject": "Patient medical history summary", "creator": "SushrutAI"})
    out = doc.tobytes(garbage=3, deflate=True)
    doc.close()
    return out


def report_context(twin: dict[str, Any], summaries: list[dict[str, Any]], patient: str | None, patient_id: str) -> dict[str, Any]:
    now = datetime.now(timezone.utc)
    return {
        "twin": twin, "summaries": summaries,
        "patient": patient or "Account holder",
        "ref": f"SA-{re.sub(r'[^A-Za-z0-9]', '', patient_id)[:8].upper()}-{now.astimezone(IST).strftime('%y%m%d')}",
        "generated": _date(now.isoformat(), with_time=True),
    }
