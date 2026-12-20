"""The Health tab's pure rules (Daily and Records), as the Health concept video lays them out. No database here, so
each rule is tested offline (tests/test_health_tab.py); app/routers/health_tab.py loads the rows and calls these.

Daily
- a number's tile: its newest reading, a word for where it stands (Normal, High, Low, or for weight Steady / Going
  up / Going down) and the last few readings for the small line;
- a number's page: every reading in the last year on one chart, lab and clinic readings marked apart from home
  checks, the normal band, and how much it has moved since the first reading on the chart ("Up 21% since June").

Records
- a paper's row: what it is and where it came from ("Lab report · City Diagnostics"), the date and what was read
  ("16 results"), and one word on it ("4 outside range", "3 medicines", "No problems seen", "Check and save");
- a lab report's readout: the results grouped by what they test (blood sugar, cholesterol...), each with its
  normal range, a bar with the range and where the value sits, and how far outside the range it is ("27% above").
  Groups with every result in range collapse to one line each ("Kidney · 3").
"""
from __future__ import annotations

import calendar
import re
from datetime import date, datetime
from typing import Any

# ---------------------------------------------------------------- dates
_MONTHS = {m.lower(): i for i, m in enumerate(calendar.month_abbr) if m} | {
    m.lower(): i for i, m in enumerate(calendar.month_name) if m}


def printed_date(text: Any, *, today: date) -> date | None:
    """The date printed on a report ("18/12/2026", "18-Dec-2026", "2026-12-18", "Dec 18, 2026"), read day first as
    Indian reports print it. None for anything unreadable or later than today."""
    s = str(text or "").strip()
    if not s:
        return None
    out: date | None = None
    try:
        out = date.fromisoformat(s[:10])
    except ValueError:
        pass
    if out is None and (m := re.search(r"(\d{1,2})[./\-\s](\d{1,2})[./\-\s](\d{2,4})", s)):
        d, mo, y = (int(x) for x in m.groups())
        y = y + 2000 if y < 100 else y
        try:
            out = date(y, mo, d)
        except ValueError:
            out = None
    if out is None and (m := re.search(r"(\d{1,2})[\s\-./]*([A-Za-z]{3,9})[\s\-.,/]*(\d{2,4})", s)):
        d, mon, y = m.groups()
        if (mo := _MONTHS.get(mon.lower())):
            y_ = int(y) + 2000 if int(y) < 100 else int(y)
            try:
                out = date(y_, mo, int(d))
            except ValueError:
                out = None
    if out is None and (m := re.search(r"([A-Za-z]{3,9})\s+(\d{1,2}),?\s+(\d{4})", s)):
        mon, d, y = m.groups()
        if (mo := _MONTHS.get(mon.lower())):
            try:
                out = date(int(y), mo, int(d))
            except ValueError:
                out = None
    if out is None or out > today or out.year < 1990:
        return None
    return out


def clean_lab_name(text: Any) -> str | None:
    """The lab's name as printed, tidied: 'CITY DIAGNOSTICS PVT. LTD.' -> 'City Diagnostics'."""
    s = " ".join(str(text or "").split())
    if not s or len(s) < 3:
        return None
    s = re.sub(r"[,.]?\s*\b(pvt\.?|private|ltd\.?|limited|llp|inc\.?)\b\.?", "", s, flags=re.I).strip(" ,.-")
    if s.isupper():
        s = " ".join(w if len(w) <= 3 and w.isalpha() and w in ("MRI", "CT", "ECG", "PET") else w.capitalize() for w in s.split())
    return s[:80] or None


def short_day(d: date | datetime, *, today: date, year: bool = False) -> str:
    """'18 Dec', or '18 Dec 2025' when it is not this year (or year=True)."""
    d = d.date() if isinstance(d, datetime) else d
    s = f"{d.day} {calendar.month_abbr[d.month]}"
    return f"{s} {d.year}" if year or d.year != today.year else s


def point_label(d: date | datetime, *, today: date, last: bool) -> str:
    """A reading's label on a short series: the newest with its day ('18 Dec'), earlier ones by month ('Jun')."""
    d = d.date() if isinstance(d, datetime) else d
    if last:
        return short_day(d, today=today)
    return calendar.month_abbr[d.month] + ("" if d.year == today.year else f" {d.year % 100:02d}")


def month_word(d: date | datetime, *, today: date) -> str:
    """'June', or 'June 2025' when it is not this year."""
    d = d.date() if isinstance(d, datetime) else d
    return calendar.month_name[d.month] + ("" if d.year == today.year else f" {d.year}")


# ---------------------------------------------------------------- numbers
STEADY_SHARE = 0.015   # weight within 1.5% of the readings before it counts as steady


def tile_status(key: str, values: list[float], status: str | None) -> str:
    """One word for a number's tile. values: oldest first. status: H / L / N from its range, None when it has none.
    Returns normal | high | low | steady | up | down."""
    if status == "H":
        return "high"
    if status == "L":
        return "low"
    if status == "N":
        return "normal"
    if len(values) < 2:
        return "steady"
    before = values[:-1][-3:]
    base = sum(before) / len(before)
    if not base:
        return "steady"
    move = (values[-1] - base) / abs(base)
    return "steady" if abs(move) < STEADY_SHARE else "up" if move > 0 else "down"


def change_since(first: float, last: float) -> dict | None:
    """How far a number moved between the first and the newest reading on its chart, in whole percent."""
    if not first:
        return None
    pct = round((last - first) / abs(first) * 100)
    if pct == 0:
        return {"direction": "same", "pct": 0}
    return {"direction": "up" if pct > 0 else "down", "pct": abs(pct)}


def chart_scale(values: list[float], lo: float | None, hi: float | None) -> dict:
    """A y axis that holds every value and the normal band, on round steps (60, 80 ... 140)."""
    pts = [v for v in values if v is not None] + [x for x in (lo, hi) if x is not None]
    if not pts:
        return {"min": 0, "max": 1, "step": 1}
    a, b = min(pts), max(pts)
    span = max(b - a, abs(b) * 0.1, 1e-6)
    raw = span / 4
    mag = 10 ** len(str(int(raw))) / 10 if raw >= 1 else 0.1
    step = next(s * mag for s in (1, 2, 2.5, 5, 10) if s * mag >= raw)
    import math
    y0 = math.floor((a - step * 0.4) / step) * step
    y1 = math.ceil((b + step * 0.4) / step) * step
    if y0 < 0 <= a:
        y0 = 0
    return {"min": round(y0, 6), "max": round(y1, 6), "step": round(step, 6)}


ASK = {
    "glucose_f": ("Why is it going up?", "What should I eat?", "Is my medicine working?"),
    "glucose_pp": ("Why is it going up?", "What should I eat?", "Is my medicine working?"),
    "hba1c": ("What does this number mean?", "What should I eat?", "Is my medicine working?"),
    "bp": ("Is my blood pressure okay?", "What lowers blood pressure?", "Is my medicine working?"),
    "weight": ("Is my weight healthy?", "How can I lose weight safely?", "Why is my weight changing?"),
    "hr": ("Is my pulse normal?", "What changes my pulse?", "When should I worry about my pulse?"),
}


def ask_questions(key: str, label: str, status: str, *, has_medicines: bool = True) -> list[str]:
    """Three short questions to ask about a number (they open the chat with the question). "Is my medicine working?"
    is only for someone who has a medicine saved."""
    if key in ASK:
        q = [x if has_medicines or x != "Is my medicine working?" else "When should I see a doctor?" for x in ASK[key]]
        if status not in ("high", "up") and q[0].startswith("Why is it going up"):
            q[0] = f"Is my {label.lower()} okay?"
        return q
    return [f"What does my {label.lower()} mean?", f"How can I improve my {label.lower()}?", "When should I test again?"]


# ---------------------------------------------------------------- lab readout
PANELS: list[tuple[str, str, str]] = [
    ("sugar", "Blood sugar", r"glucose|sugar|hba1c|a1c|glycated|glycosylated|\bfbs\b|\bppbs\b|\brbs\b"),
    ("cholesterol", "Cholesterol", r"cholesterol|\bldl\b|\bhdl\b|\bvldl\b|triglycer|lipid|\bchol\b"),
    ("kidney", "Kidney", r"creatinine|urea|\bbun\b|uric|egfr|sodium|potassium|chloride|\bna\b|\bk\b"),
    ("liver", "Liver", r"bilirubin|sgot|sgpt|\bast\b|\balt\b|alkaline|\balp\b|albumin|globulin|protein|\bggt\b|gamma"),
    ("thyroid", "Thyroid", r"\btsh\b|\bt3\b|\bt4\b|thyro"),
    ("blood_count", "Blood count", r"h(a)?emoglobin|\bhb\b|\bhgb\b|\bwbc\b|\brbc\b|platelet|\bplt\b|h(a)?ematocrit|\bpcv\b|\bhct\b|"
     r"\bmcv\b|\bmch\b|\bmchc\b|\brdw\b|neutrophil|lymphocyte|monocyte|eosinophil|basophil|\besr\b|\btlc\b|\bdlc\b|leucocyte|leukocyte|"
     r"red (blood )?cell|white (blood )?cell|corpuscular|cell count"),
    ("vitamins", "Vitamins and iron", r"vitamin|\bb12\b|\bd3\b|25.?oh|ferritin|\biron\b|\btibc\b|folate|folic|calcium"),
    ("urine", "Urine", r"urine|urinary|\bpus\b|ketone|specific gravity"),
]
PANEL_NAME = {k: n for k, n, _ in PANELS} | {"other": "Other tests"}


def panel_of(test_name: str) -> str:
    n = (test_name or "").lower()
    if "urine" in n:
        return "urine"
    for key, _, rx in PANELS:
        if re.search(rx, n):
            return key
    return "other"


def range_text(lo: float | None, hi: float | None) -> str | None:
    def f(x: float) -> str:
        return f"{x:g}"
    if lo is not None and hi is not None and lo > 0:
        return f"Normal {f(lo)} to {f(hi)}"
    if hi is not None:
        return f"Normal under {f(hi)}"
    if lo is not None:
        return f"Normal over {f(lo)}"
    return None


def readout_row(v: dict) -> dict:
    """One result for the readout: its range in words, a bar (0..1 positions of the range and the value) and how far
    outside the range it is. v: test_name, value, value_text, unit, ref_low, ref_high, flag."""
    name, val = v.get("test_name") or v.get("name") or "", v.get("value")
    lo, hi = v.get("ref_low"), v.get("ref_high")
    lo = None if lo is not None and hi is not None and lo <= 0 else lo   # "0 to 200" reads as "under 200"
    out = None
    if val is not None:
        if hi is not None and val > hi:
            out = "H"
        elif lo is not None and val < lo:
            out = "L"
    if out is None and v.get("flag") in ("H", "L") and val is None:
        out = v["flag"]
    tag, pct = "In range", None
    if out == "H" and hi:
        pct = round((val - hi) / hi * 100)
        tag = f"{max(pct, 1)}% above"
    elif out == "L" and lo:
        pct = round((lo - val) / lo * 100)
        tag = f"{max(pct, 1)}% below"
    elif out:
        tag = "Above range" if out == "H" else "Below range"
    elif val is None or (lo is None and hi is None):
        tag = None
    bar = None
    if val is not None and (lo is not None or hi is not None):
        a = lo if lo is not None else 0.0
        b = hi if hi is not None else (lo * 2 if lo else 1.0)
        w = max(b - a, 1e-9)
        s0 = a - w * 0.5 if lo is not None else 0.0
        s1 = b + w * 0.6
        if val > s1:
            s1 = val + w * 0.1
        if val < s0:
            s0 = val - w * 0.1

        def pos(x: float) -> float:
            return round(min(1.0, max(0.0, (x - s0) / (s1 - s0))), 4)
        bar = {"lo": pos(a), "hi": pos(b) if hi is not None else 1.0, "value": pos(val)}
    return {"name": name, "value": val, "value_text": v.get("value_text") or (f"{val:g}" if val is not None else None),
            "unit": v.get("unit"), "range": range_text(lo, hi), "out": out, "tag": tag, "pct": pct, "bar": bar,
            "panel": panel_of(name)}


def readout(values: list[dict]) -> dict:
    """The readout of one lab report: groups with results outside the range first (each group's every result
    shown), then the groups with everything in range as one line each."""
    rows = [readout_row(v) for v in values if (v.get("test_name") or v.get("name"))]
    order = ["sugar", "cholesterol", "blood_count", "kidney", "liver", "thyroid", "vitamins", "urine", "other"]
    groups: dict[str, list[dict]] = {}
    for r in rows:
        groups.setdefault(r["panel"], []).append(r)
    shown, collapsed = [], []
    for k in sorted(groups, key=order.index):
        g = groups[k]
        n_out = sum(1 for r in g if r["out"])
        if n_out:
            shown.append({"key": k, "name": PANEL_NAME[k], "outside": n_out, "count": len(g),
                          "rows": sorted(g, key=lambda r: (r["out"] is None,))})
        else:
            collapsed.append({"key": k, "name": PANEL_NAME[k], "count": len(g),
                              "checked": sum(1 for r in g if r["range"])})
    outside = sum(1 for r in rows if r["out"])
    return {"count": len(rows), "outside": outside, "in_range": sum(1 for r in rows if r["range"] and not r["out"]),
            "groups": shown, "all_in_range": collapsed}


# ---------------------------------------------------------------- papers
SCAN_KINDS = {"xray", "ct", "mri", "skin", "other", "scan", "ultrasound", "ecg"}
MODALITY_WORD = {"chest_xray": "Chest X-ray", "other_xray": "X-ray", "skin": "Skin photo", "eye_fundus": "Eye scan",
                 "ct": "CT scan", "mri": "MRI scan", "ultrasound": "Ultrasound", "ecg": "ECG"}


def paper_kind(doc_kind: str, in_rx: bool) -> str:
    if in_rx or doc_kind == "prescription":
        return "prescription"
    if doc_kind in SCAN_KINDS:
        return "scan"
    return "lab"


def paper_row(*, kind: str, doc_title: str | None, day: date, today: date, values: int = 0, abnormal: int = 0,
              reviewed: bool = True, medicines: int | None = None, doctor: str | None = None,
              scan: dict | None = None) -> dict:
    """What a paper's row says. kind: lab | prescription | scan."""
    when = short_day(day, today=today, year=True)
    if kind == "prescription":
        n = medicines or 0
        what = f"{n} medicine{'' if n == 1 else 's'}" if medicines is not None else None
        return {"kind": kind, "title": "Prescription", "place": doctor or doc_title,
                "sub": " · ".join(x for x in (when, what) if x),
                "status": {"text": what, "tone": "neutral"} if what else None}
    if kind == "scan":
        word = MODALITY_WORD.get((scan or {}).get("modality") or "", "X-ray or scan")
        st = None
        if scan:
            # never "No problems seen" in green: the reader misses fractures, so a clear read is not an all-clear
            st = ({"text": "Read by AI. Show a doctor", "tone": "neutral"} if scan.get("none_found")
                  else {"text": f"{scan.get('findings') or 1} thing{'' if (scan.get('findings') or 1) == 1 else 's'} to show a doctor", "tone": "warn"})
        return {"kind": kind, "title": word, "place": doc_title, "sub": when, "status": st}
    sub = " · ".join(x for x in (when, f"{values} result{'' if values == 1 else 's'}" if values else None) if x)
    if values and not reviewed:
        st = {"text": "Check and save", "tone": "accent"}
    elif abnormal:
        st = {"text": f"{abnormal} outside range", "tone": "warn"}
    elif values:
        st = {"text": "All in range", "tone": "ok"}
    else:
        st = {"text": "Not read yet", "tone": "neutral"}
    return {"kind": kind, "title": "Lab report", "place": doc_title, "sub": sub, "status": st}


# ---------------------------------------------------------------- visit sheet
def when_words(frequency: Any, timing: str | None) -> str | None:
    """How a medicine is taken, in a few words: 'After breakfast and dinner', 'Every morning', 'Before breakfast'."""
    if not isinstance(frequency, dict):
        return {"before_food": "Before food", "after_food": "After food", "bedtime": "At bedtime"}.get(timing or "")
    slots = [s for s in ("morning", "afternoon", "night") if float(frequency.get(s) or 0) > 0]
    meals = {"morning": "breakfast", "afternoon": "lunch", "night": "dinner"}
    parts = {"morning": "morning", "afternoon": "afternoon", "night": "night"}

    def join(xs: list[str]) -> str:
        return xs[0] if len(xs) == 1 else ", ".join(xs[:-1]) + " and " + xs[-1]
    if timing == "bedtime" and slots == ["night"]:
        return "At bedtime"
    if slots and timing in ("before_food", "empty_stomach"):
        return "Before " + join([meals[s] for s in slots])
    if slots and timing == "after_food":
        return "After " + join([meals[s] for s in slots])
    if len(slots) == 1:
        return f"Every {parts[slots[0]]}"
    if slots:
        return f"{len(slots) if len(slots) != 2 else 'Twice'}{' times' if len(slots) > 2 else ''} a day".replace("3 times", "Three times")
    pd = frequency.get("per_day")
    if isinstance(pd, (int, float)) and pd:
        return "Once a day" if pd == 1 else f"{pd:g} times a day"
    return None


def _esc(s: Any) -> str:
    import html
    return html.escape(str(s if s is not None else ""))


def _day_txt(iso: Any, today: date) -> str:
    try:
        return short_day(date.fromisoformat(str(iso)[:10]), today=today, year=True)
    except ValueError:
        return _esc(iso)


def visit_sheet_html(s: dict, *, today: date) -> str:
    """The doctor visit sheet as simple HTML for a one-page PDF: medicines, latest numbers, what is getting worse,
    allergies and conditions, and questions to ask. s: /me/visit-summary."""
    def num(r: dict) -> str:
        v = r.get("value")
        out = f"{v:g}" if isinstance(v, (int, float)) else _esc(v)
        if r.get("value2") is not None:
            out += f"/{r['value2']:g}"
        return out
    p = s.get("patient") or {}
    who = ", ".join(x for x in (_esc(p.get("name")), f"{p['age']} years" if p.get("age") else "", _esc(p.get("sex") or "")) if x)
    parts = [f"<h1>Doctor visit sheet</h1><p class='m'>{who + ' · ' if who else ''}Made from my own records on "
             f"{short_day(today, today=today, year=True)}</p>"]
    if s.get("medicines"):
        rows = "".join(f"<li><b>{_esc(m['name'])}</b>{' · ' + _esc(m['how']) if m.get('how') else ''}"
                       f"{' · from ' + _esc((m.get('from') or {}).get('doctor')) if (m.get('from') or {}).get('doctor') else ''}</li>"
                       for m in s["medicines"])
        parts.append(f"<h2>Medicines now</h2><ul>{rows}</ul>")
    if s.get("readings"):
        rows = "".join(f"<tr><td>{_esc(r['label'])}</td><td><b>{num(r['latest'])}</b> {_esc(r['unit'])}</td>"
                       f"<td>{_day_txt(r['latest'].get('at'), today)}</td><td>{'outside range' if r['latest'].get('status') in ('H', 'L') else ''}</td></tr>"
                       for r in s["readings"][:10])
        parts.append(f"<h2>Latest numbers</h2><table>{rows}</table>")
    if s.get("worsening"):
        rows = "".join(f"<li><b>{_esc(w['label'])}</b>: {' → '.join(num(x) for x in w['points'])} {_esc(w['unit'])}, over the last 3 reports</li>"
                       for w in s["worsening"])
        parts.append(f"<h2>Getting worse</h2><ul>{rows}</ul>")
    ac = [f"{_esc(a)} allergy" for a in s.get("allergies") or []] + [_esc(c) for c in s.get("conditions") or []]
    if ac:
        parts.append(f"<h2>Allergies and conditions</h2><p>{', '.join(ac)}</p>")
    qs = list(dict.fromkeys((s.get("my_questions") or []) + (s.get("questions_to_ask") or [])))[:6]
    if qs:
        parts.append("<h2>Questions to ask</h2><ul>" + "".join(f"<li>{_esc(q)}</li>" for q in qs) + "</ul>")
    parts.append(f"<p class='n'>{_esc(s.get('note') or '')}</p>")
    return "".join(parts)


VISIT_CSS = """
* { font-family: sans-serif; color: #17233a; }
h1 { font-size: 20px; margin: 0 0 2px; color: #1f6f74; }
h2 { font-size: 11px; letter-spacing: 1px; text-transform: uppercase; color: #1f6f74; margin: 14px 0 4px; }
p, li, td { font-size: 11px; line-height: 1.45; }
.m { color: #5b6878; margin: 0; } .n { color: #7a8696; font-size: 9px; margin-top: 16px; }
ul { margin: 0; padding-left: 14px; } table { border-collapse: collapse; } td { padding: 2px 14px 2px 0; }
"""
