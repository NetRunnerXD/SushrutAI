"""Questions about the person's own readings, answered from their record.

"What was my sugar?", "and before that?", "the highest one", "was it better in March?", "same for my BP",
"what did the doctor give me last time?", "when did I start metformin?".

The parsing and card building here are pure (no database), so they are tested on their own. load_points(),
load_prescriptions() and lookup() read the rows. The result is a card the chat draws under the answer and a
fact sheet the model must answer from, so the numbers and dates in the reply are the record's own.

The card carries a "focus": which reading (or prescription) the answer was about and what was asked. The next
turn reads it back, from the client or from the stored history, so "before that" steps one reading older.
"""
from __future__ import annotations

import calendar
import re
from dataclasses import dataclass, field
from datetime import date, datetime
from typing import Any

from app.clinical.labs import default_range, loinc_for

MAX_POINTS = 24  # readings on a card; the model sees the same list

# key -> label, unit, LOINC codes, vital types, default range (used when the row has none)
MEASURES: dict[str, dict[str, Any]] = {
    "glucose_f": {"label": "Fasting sugar", "unit": "mg/dL", "loinc": ("1558-6",), "vitals": ("glucose_f",)},
    "glucose_pp": {"label": "Sugar after meals", "unit": "mg/dL", "loinc": ("1521-4",), "vitals": ("glucose_pp",),
                   "range": (None, 140)},
    "glucose_r": {"label": "Random sugar", "unit": "mg/dL", "loinc": ("2345-7",), "vitals": ("glucose_r",),
                  "range": (None, 140)},
    "hba1c": {"label": "HbA1c", "unit": "%", "loinc": ("4548-4",), "vitals": ()},
    "bp": {"label": "Blood pressure", "unit": "mmHg", "loinc": (), "vitals": ("bp_sys", "bp_dia"),
           "range": (90, 120), "range2": (60, 80)},
    "hr": {"label": "Pulse", "unit": "bpm", "loinc": (), "vitals": ("hr",), "range": (60, 100)},
    "spo2": {"label": "Oxygen level", "unit": "%", "loinc": (), "vitals": ("spo2",), "range": (95, 100)},
    "temp": {"label": "Temperature", "unit": "°C", "loinc": (), "vitals": ("temp",), "range": (36.1, 37.2)},
    "weight": {"label": "Weight", "unit": "kg", "loinc": (), "vitals": ("weight",)},
    "hb": {"label": "Haemoglobin", "unit": "g/dL", "loinc": ("718-7",), "vitals": ()},
    "chol": {"label": "Total cholesterol", "unit": "mg/dL", "loinc": ("2093-3",), "vitals": ()},
    "ldl": {"label": "LDL cholesterol", "unit": "mg/dL", "loinc": ("13457-7",), "vitals": ()},
    "hdl": {"label": "HDL cholesterol", "unit": "mg/dL", "loinc": ("2085-9",), "vitals": ()},
    "tg": {"label": "Triglycerides", "unit": "mg/dL", "loinc": ("2571-8",), "vitals": ()},
    "tsh": {"label": "TSH", "unit": "mIU/L", "loinc": ("3016-3",), "vitals": ()},
    "creat": {"label": "Creatinine", "unit": "mg/dL", "loinc": ("2160-0",), "vitals": ()},
    "uric": {"label": "Uric acid", "unit": "mg/dL", "loinc": ("3084-1",), "vitals": ()},
    "vitd": {"label": "Vitamin D", "unit": "ng/mL", "loinc": ("1989-3",), "vitals": ()},
    "b12": {"label": "Vitamin B12", "unit": "pg/mL", "loinc": ("2132-9",), "vitals": ()},
    "plt": {"label": "Platelets", "unit": "10³/µL", "loinc": ("777-3",), "vitals": ()},
}
SUGARS = ("glucose_f", "glucose_pp", "glucose_r", "hba1c")

# Order matters: the narrower name is tried first (HbA1c before haemoglobin, LDL before cholesterol).
_MEASURE_WORDS: list[tuple[str, re.Pattern[str]]] = [(k, re.compile(p, re.I)) for k, p in [
    ("hba1c", r"\bhba1c\b|\ba1c\b|glycated|glycosylated|three.?month sugar|3.?month sugar|average sugar"),
    ("glucose_f", r"fasting\b.{0,20}\b(sugar|glucose)|\b(sugar|glucose)\b.{0,20}\b(fasting|empty stomach)|\bfbs\b|\bfpg\b"),
    ("glucose_pp", r"(post.?prandial|\bpp\b|\bppbs\b|after (food|meals?|eating|lunch|dinner|breakfast))\W+(\w+\W+){0,3}?(sugar|glucose)"
                   r"|\b(sugar|glucose)\b.{0,20}\b(after (food|meals?|eating|lunch|dinner|breakfast)|post.?prandial|\bpp\b)|\bppbs\b"),
    ("glucose_r", r"random\b.{0,12}\b(sugar|glucose)|\brbs\b"),
    ("bp", r"\bbp\b|blood pressure|pressure (reading|level|value)"),
    ("hr", r"\bpulse\b|heart ?rate|\bhr\b|heartbeat"),
    ("spo2", r"\bspo2\b|oxygen (level|saturation|reading)|\bo2 (level|sat)|saturation"),
    ("temp", r"temperature|\btemp\b|fever reading"),
    ("weight", r"\bweight\b|\bweigh\b|how heavy"),
    ("ldl", r"\bldl\b|bad cholesterol"),
    ("hdl", r"\bhdl\b|good cholesterol"),
    ("tg", r"triglyceride|\btgs?\b"),
    ("chol", r"cholesterol|lipid"),
    ("hb", r"ha?emoglobin|\bhb\b|\bhgb\b"),
    ("tsh", r"\btsh\b|thyroid"),
    ("creat", r"creatinine|kidney (test|function|value)"),
    ("uric", r"uric acid"),
    ("vitd", r"vitamin ?d\b|vit ?d\b|\bd3\b"),
    ("b12", r"\bb.?12\b"),
    ("plt", r"platelet"),
]]
_SUGAR_ANY = re.compile(r"\b(blood )?(sugar|glucose|diabetes (reading|level|value|test))\b", re.I)

_PERSONAL = re.compile(r"\bmy\b|\bmine\b|\bi (had|got|have|did|was)\b|\bdid i\b|\bwas i\b|\bam i\b|\bme\b", re.I)
_RECORD_WORD = re.compile(r"reading|report|result|record", re.I)
_PREV = re.compile(r"before (that|this|it|then)|\bbefore\s*\??\s*$|\bprevious\b|\bprior\b|one before|time before|"
                   r"\bearlier (one|reading|value|report|result|time)?\b|older one|go back|\band before\b|preceding", re.I)
_NEXT = re.compile(r"after (that|this|it)|next one|\bnewer\b|one after|time after|more recent one|\bthe next\b", re.I)
_FIRST = re.compile(r"\b(very )?first\b|\boldest\b|\bearliest\b", re.I)
_HIGH = re.compile(r"highest|maximum|\bmax\b|\bpeak\b", re.I)
_LOW = re.compile(r"lowest|minimum|\bmin\b", re.I)
_ALL = re.compile(r"\blast \d{1,2}\b|last (few|several|two|three|four|five|six)\b|\ball\b|\bevery\b|history|trend|over time|\bgraph\b|\bchart\b|\blist\b|how (has|have|did) .{0,30}chang|"
                  r"over the (last|past)|so far|track", re.I)
_LATEST = re.compile(r"\blatest\b|\blast\b|\brecent\b|\bcurrent\b|\bnow\b|\btoday\b|\bnewest\b", re.I)
_COMPARE = re.compile(r"compar|\bbetter\b|\bworse\b|improv|\bvs\.?\b|versus|than (in|on|last|before|that)|"
                      r"changed since|difference|gone (up|down)|went (up|down)|(has|did|is) it (increas|decreas|go)|"
                      r"(higher|lower) than", re.I)
_SAME = re.compile(r"\bsame\b|\balso\b|\btoo\b|what about|how about|\band (my|the)\b", re.I)
_RX = re.compile(r"prescri|doctor (give|gave|write|wrote|prescribed|told)|medicines? (did|was i|were) (i )?(given|get|got)|medicines? (the doctor|from (the|my) (doctor|visit))|"
                 r"last (visit|consultation)|\bdoctor'?s? (note|slip|paper)\b", re.I)
_MED_START = re.compile(r"when (did|have) i (start|begin|began|started)|since when (am|have) i (been )?(taking|on)|"
                        r"how long (have|am) i (been )?(taking|on)", re.I)
_MONTHS = {m.lower(): i for i, m in enumerate(calendar.month_name) if m}
_MONTHS.update({m.lower(): i for i, m in enumerate(calendar.month_abbr) if m})
_MONTH = re.compile(r"\b(" + "|".join(sorted(_MONTHS, key=len, reverse=True)) + r")\b\.?(?:\s+(\d{4}))?", re.I)
_ASKY = re.compile(r"\?|\bwhat\b|\bwhen\b|\bshow\b|how (much|high|low|has|have|was|is)|\btell me\b|\bwhich\b|"
                   r"\bfind\b|look up|\bcheck\b|\bsee\b|\bgive me\b|^(is|was|are|were|did|has|have)\b", re.I)
# advice wanted, not a reading ("how do I lower my BP?", "what should I eat for my sugar?")
_ADVICE = re.compile(r"should i|what (to|can i|should i|do i) (eat|do|take|avoid|drink)|how (to|can i|do i|should i) (reduce|lower|"
                     r"increase|raise|control|manage|bring|keep|improve|check|measure)|\bdiet\b|(what|which) foods?|foods? (to|for)|\bexercise\b|"
                     r"\bwhy\b|\bcause|\bsymptom", re.I)
# general knowledge unless it is about their own value ("what is a normal sugar?" but "is my sugar normal?")
_NORMALQ = re.compile(r"\bnormal\b|\bmean(s|ing)?\b|\bdangerous\b|\bsafe\b|\bideal\b|\bgood\b", re.I)
# a value the person is telling, not asking about ("my sugar was 180 today")
_TOLD_VALUE = re.compile(r"\b(?!20\d\d\b)\d{2,3}(?:\.\d+)?(?:\s*/\s*\d{2,3})?\b(?!\s*(days?|weeks?|months?|years?|times?)\b)")
_LAST_MONTH = re.compile(r"last month|previous month", re.I)
_YEAR = re.compile(r"\b(?:in|from|of)\s+(20\d\d)\b")


@dataclass
class Ask:
    """What the message asks of the record, read from its English text."""
    measure: str | None = None  # a MEASURES key; "sugar" when only "sugar" was said
    op: str = "latest"  # latest | prev | next | first | highest | lowest | all | compare
    month: tuple[int, int | None] | None = None  # (month, year or None)
    year: int | None = None
    rx: bool = False
    med_start: bool = False
    follow_up: bool = False  # leans on the last card ("before that", "same for BP")


def find_measure(text: str) -> str | None:
    for key, pat in _MEASURE_WORDS:
        if pat.search(text):
            return key
    return "sugar" if _SUGAR_ANY.search(text) else None


def parse(text: str, *, today: date | None = None) -> Ask:
    t = (text or "").strip()
    a = Ask(measure=find_measure(t))
    a.rx = bool(_RX.search(t))
    a.med_start = bool(_MED_START.search(t))
    if m := _MONTH.search(t):
        word = m.group(1).lower()
        if not (word == "may" and not re.search(r"\b(in|of|during|since|from|than|on) may\b", t, re.I)):
            a.month = (_MONTHS[word], int(m.group(2)) if m.group(2) else None)
    elif _LAST_MONTH.search(t):
        d = today or date.today()
        a.month = (12, d.year - 1) if d.month == 1 else (d.month - 1, d.year)
    if y := _YEAR.search(t):
        a.year = int(y.group(1))
    elif re.search(r"\blast year\b|\bprevious year\b", t, re.I):
        a.year = (today or date.today()).year - 1
    if _PREV.search(t):
        a.op = "prev"
    elif _NEXT.search(t):
        a.op = "next"
    elif _HIGH.search(t):
        a.op = "highest"
    elif _LOW.search(t):
        a.op = "lowest"
    elif _COMPARE.search(t):
        a.op = "compare"
    elif _ALL.search(t):
        a.op = "all"
    elif _FIRST.search(t):
        a.op = "first"
    a.follow_up = a.op in ("prev", "next") or bool(_SAME.search(t)) or len(t.split()) <= 5
    return a


def wants_lookup(text: str, a: Ask, focus: dict | None) -> bool:
    """True when the message is about the person's own records, not health in general ("what is normal sugar")."""
    if a.med_start:
        return True
    if a.rx and (_PERSONAL.search(text) or (focus or {}).get("kind") == "rx"):
        return True
    if a.measure:
        if _TOLD_VALUE.search(text) and a.op == "latest" and not a.month:
            return False  # a reading being reported is saved by the health memory, not looked up
        plain = a.op == "latest" and not a.month
        if a.op in ("latest", "compare") and not a.month and _ADVICE.search(text):
            return False
        if plain and _NORMALQ.search(text) and not _PERSONAL.search(text):
            return False
        mine = bool(_PERSONAL.search(text) or _RECORD_WORD.search(text))
        asked = bool(_ASKY.search(text) or a.op != "latest" or a.month)
        return (mine and asked) or bool(focus and a.follow_up and focus.get("kind") != "none")
    # no measure named: only a follow-up on the last card counts ("and before that?", "the highest?", "in March?")
    return bool(focus and focus.get("kind") in ("reading", "compare", "series", "rx")
                and (a.op != "latest" or a.month or _LATEST.search(text)) and len(text.split()) <= 12)


@dataclass
class Point:
    at: datetime
    value: float
    source: str  # lab | home | clinic
    value2: float | None = None  # diastolic, for BP
    unit: str | None = None
    lo: float | None = None
    hi: float | None = None
    flag: str | None = None
    doc_id: str | None = None
    title: str | None = None
    ids: tuple[str, ...] = ()  # the saved home readings behind it (two for a blood pressure), to correct or delete


def _status(p: Point, rng: tuple | None, rng2: tuple | None = None) -> str:
    if p.flag in ("H", "L"):
        return p.flag
    lo, hi = (p.lo, p.hi) if (p.lo is not None or p.hi is not None) else (rng or (None, None))
    out = "N"
    if hi is not None and p.value > hi:
        out = "H"
    elif lo is not None and p.value < lo:
        out = "L"
    if p.value2 is not None and rng2:
        if rng2[1] is not None and p.value2 > rng2[1]:
            out = "H"
        elif out == "N" and rng2[0] is not None and p.value2 < rng2[0]:
            out = "L"
    return out


def _num(v: float) -> str:
    return f"{v:.1f}".rstrip("0").rstrip(".") if v != int(v) else str(int(v))


def _val(p: Point) -> str:
    return f"{_num(p.value)}/{_num(p.value2)}" if p.value2 is not None else _num(p.value)


def _day(d: datetime) -> str:
    return f"{d.day} {calendar.month_abbr[d.month]} {d.year}"


def measure_range(key: str) -> tuple | None:
    m = MEASURES[key]
    if "range" in m:
        return m["range"]
    for code in m["loinc"]:
        if r := default_range(code):
            return r
    return None


_SOURCE = {"lab": "lab report", "home": "home reading", "clinic": "clinic reading", "estimate": "the person's own estimate"}
_STATUS = {"H": "above the normal range", "L": "below the normal range", "N": "in the normal range"}


def _pick(points: list[Point], a: Ask, focus: dict | None) -> tuple[str, int, int | None, str | None]:
    """-> (card kind, selected index, compared index, edge) over newest-first points."""
    n = len(points)
    cur = 0
    if focus and focus.get("at") and focus.get("measure") == a.measure:
        at = str(focus["at"])[:10]
        older = [i for i, p in enumerate(points) if p.at.date().isoformat() <= at]
        cur = older[0] if older else n - 1
    if a.month:
        mo, yr = a.month
        yr = yr or a.year
        hits = [i for i, p in enumerate(points) if p.at.month == mo and (yr is None or p.at.year == yr)]
        if not hits:
            return "reading", cur, None, "no_month"
        if a.op == "compare":
            base = cur if focus and focus.get("measure") == a.measure else 0
            if base == hits[0]:
                base = 0
            return ("compare", base, hits[0], None) if base != hits[0] else ("reading", base, None, None)
        return "reading", hits[0], None, None
    if a.year and not a.month:
        hits = [i for i, p in enumerate(points) if p.at.year == a.year]
        if not hits:
            return "reading", cur, None, "no_year"
        if a.op == "compare":
            return ("compare", 0, hits[0], None) if hits[0] != 0 else ("reading", 0, None, None)
        return "reading", hits[0], None, None
    if a.op == "prev":
        if cur + 1 >= n:
            return "reading", cur, None, "oldest"
        return "reading", cur + 1, None, None
    if a.op == "next":
        if cur == 0:
            return "reading", 0, None, "newest"
        return "reading", cur - 1, None, None
    if a.op == "first":
        return "reading", n - 1, None, None
    if a.op in ("highest", "lowest"):
        vals = [p.value for p in points]
        target = max(vals) if a.op == "highest" else min(vals)
        return "reading", vals.index(target), None, None
    if a.op == "all":
        return "series", 0, None, None
    if a.op == "compare":
        if n < 2:
            return "reading", 0, None, "oldest"
        return "compare", cur, min(cur + 1, n - 1), None
    return "reading", 0, None, None


def reading_card(key: str, points: list[Point], a: Ask, focus: dict | None) -> tuple[dict, str]:
    """A card for one measure and the facts the model answers from. points: newest first."""
    m = MEASURES[key]
    rng, rng2 = measure_range(key), m.get("range2")
    label, unit = m["label"], (points[0].unit if points and points[0].unit else m["unit"])
    if not points:
        card = {"kind": "none", "measure": key, "label": label, "unit": unit,
                "focus": {"kind": "none", "measure": key, "op": a.op}}
        ctx = (f"RECORD LOOKUP: the person asked about their {label.lower()}. Their record has no {label.lower()} "
               f"readings at all. Say so plainly in one or two sentences, and suggest adding a reading or uploading "
               f"a lab report. Do not invent a value.")
        return card, ctx
    points = points[:MAX_POINTS]
    kind, idx, cmp_idx, edge = _pick(points, a, focus)
    out_points = [{"at": p.at.date().isoformat(), "value": p.value, **({"value2": p.value2} if p.value2 is not None else {}),
                   "source": p.source, "status": _status(p, rng, rng2),
                   **({"doc_id": p.doc_id} if p.doc_id else {}), **({"title": p.title} if p.title else {})}
                  for p in points]
    sel = points[idx]
    card: dict[str, Any] = {"kind": kind, "measure": key, "label": label, "unit": unit,
                            "range": list(rng) if rng else None, "points": out_points, "index": idx}
    if rng2:
        card["range2"] = list(rng2)
    if cmp_idx is not None:
        card["compare_index"] = cmp_idx
    if edge:
        card["edge"] = edge
    card["focus"] = {"kind": kind, "measure": key, "at": sel.at.date().isoformat(), "op": a.op}

    lines = [f"RECORD LOOKUP (from the person's own health record; use these exact numbers and dates, never others):",
             f"Measure: {label} ({unit})" + (f", normal range {_range_txt(rng, rng2)}" if rng else "") + ".",
             f"{len(points)} readings, newest first:"]
    for i, p in enumerate(points):
        lines.append(f"{i + 1}. {_day(p.at)}: {_val(p)} {unit}, {_SOURCE.get(p.source, p.source)}"
                     + (f" ({p.title})" if p.title else "") + f", {_STATUS[_status(p, rng, rng2)]}")
    pos = f"#{idx + 1}, {_day(sel.at)}: {_val(sel)} {unit}"
    if edge == "oldest":
        lines.append(f"The person asked for the reading before {pos}. That is the oldest reading on record: there is "
                     f"nothing before it. Say so, and give that oldest reading again.")
    elif edge == "newest":
        lines.append(f"The person asked for a newer reading than {pos}, but it is already the newest on record. Say so.")
    elif edge == "no_month":
        mo, yr = a.month or (1, None)
        lines.append(f"The person asked about {calendar.month_name[mo]}{' ' + str(yr) if yr else ''}. There is no "
                     f"reading from then. Say so, and name the readings closest to that month.")
    elif edge == "no_year":
        lines.append(f"The person asked about {a.year}. There is no reading from that year. Say so.")
    elif kind == "compare" and cmp_idx is not None:
        old = points[cmp_idx]
        diff = sel.value - old.value
        lines.append(f"The person wants to compare {pos} with #{cmp_idx + 1}, {_day(old.at)}: {_val(old)} {unit}. "
                     f"The change is {'+' if diff >= 0 else ''}{_num(round(diff, 1))} {unit}. Say whether it went up or "
                     f"down and whether that is in a better direction for this measure.")
    elif kind == "series":
        lines.append("The person wants their history. Sum it up in two or three sentences: the newest value, the "
                     "highest and lowest, and the overall direction. The app shows every reading on a chart.")
    else:
        lines.append(f"The reading the person is asking about is {pos}.")
        if idx + 1 < len(points):
            prev = points[idx + 1]
            lines.append(f"The reading before it was {_day(prev.at)}: {_val(prev)} {unit}.")
    lines.append("Answer in one to three short sentences: the value, its date and where it came from, and what it "
                 "means against the normal range. Do not list every reading: the app shows them on a card under your "
                 "answer. Do not diagnose.")
    return card, "\n".join(lines)


def _range_txt(rng: tuple | None, rng2: tuple | None) -> str:
    def one(r: tuple) -> str:
        lo, hi = r
        if lo is not None and hi is not None:
            return f"{_num(lo)}–{_num(hi)}"
        return f"under {_num(hi)}" if hi is not None else f"over {_num(lo)}"
    return one(rng) + (f" over {one(rng2)}" if rng2 else "") if rng else ""


def ask_card(options: list[dict]) -> tuple[dict, str]:
    """Several kinds of sugar reading on record and the question did not say which."""
    card = {"kind": "ask", "measure": "sugar", "label": "Sugar", "options": options,
            "focus": {"kind": "ask", "measure": "sugar"}}
    names = ", ".join(o["label"].lower() for o in options)
    ctx = (f"RECORD LOOKUP: the person asked about their sugar, and their record has more than one kind of sugar "
           f"reading: {names}. Ask in one short sentence which one they mean. Do not give any value yet: the app "
           f"shows the choices under your question.")
    return card, ctx


@dataclass
class RxRow:
    id: str
    at: datetime
    parsed: dict = field(default_factory=dict)
    doc_id: str | None = None


def _rx_meds(parsed: dict) -> list[dict]:
    out = []
    for m in (parsed.get("medications") or [])[:12]:
        if not isinstance(m, dict):
            continue
        name = " ".join(str(x) for x in (m.get("name"), m.get("strength")) if x) or "Medicine"
        freq = m.get("frequency") or {}
        how = (freq.get("label") if isinstance(freq, dict) else None) or m.get("frequency_raw") or ""
        timing = str(m.get("timing") or "").replace("_", " ")
        out.append({"name": name, "how": " · ".join(x for x in (how, timing) if x),
                    **({"days": m["duration_days"]} if m.get("duration_days") else {})})
    return out


def rx_card(rows: list[RxRow], a: Ask, focus: dict | None, brief_for: Any = None) -> tuple[dict, str]:
    """rows: confirmed prescriptions, newest first."""
    if not rows:
        return ({"kind": "none", "measure": "rx", "label": "Prescriptions", "focus": {"kind": "none", "measure": "rx"}},
                "RECORD LOOKUP: the person asked about a prescription, and their record has no checked prescriptions. "
                "Say so plainly and suggest uploading a photo of one. Do not invent medicines.")
    n, cur = len(rows), 0
    if focus and focus.get("kind") == "rx" and focus.get("id"):
        cur = next((i for i, r in enumerate(rows) if r.id == focus["id"]), 0)
    edge = None
    if a.op == "prev":
        idx = cur + 1 if cur + 1 < n else cur
        edge = "oldest" if cur + 1 >= n else None
    elif a.op == "next":
        idx, edge = (cur - 1, None) if cur > 0 else (0, "newest")
    elif a.op == "first":
        idx = n - 1
    elif a.month:
        mo, yr = a.month
        hits = [i for i, r in enumerate(rows) if r.at.month == mo and (yr is None or r.at.year == yr)]
        idx, edge = (hits[0], None) if hits else (cur, "no_month")
    else:
        idx = 0
    r = rows[idx]
    p = r.parsed
    doc = p.get("doctor") if isinstance(p.get("doctor"), dict) else {}
    dx = p.get("diagnosis")
    dx = ", ".join(map(str, dx)) if isinstance(dx, list) else (str(dx) if dx else "")
    card = {"kind": "rx", "measure": "rx", "label": "Prescription",
            "rx": {"id": r.id, "date": str(p.get("date") or r.at.date().isoformat())[:20],
                   "doctor": (doc or {}).get("name") or "", "clinic": (doc or {}).get("clinic") or "",
                   "diagnosis": dx, "meds": _rx_meds(p), **({"doc_id": r.doc_id} if r.doc_id else {})},
            "index": idx, "total": n, "focus": {"kind": "rx", "measure": "rx", "id": r.id, "op": a.op}}
    if edge:
        card["edge"] = edge
    lines = [f"RECORD LOOKUP (from the person's own checked prescriptions; use only these facts):",
             f"They have {n} prescriptions on record. This is #{idx + 1} counting from the newest."]
    if edge == "oldest":
        lines.append("The person asked for the one before, but this is already the oldest. Say so.")
    elif edge == "newest":
        lines.append("The person asked for a newer one, but this is already the newest. Say so.")
    elif edge == "no_month":
        lines.append("There is no prescription from the month they named. Say so.")
    brief = ""
    if brief_for is not None:
        try:
            brief = brief_for(r)
        except Exception:  # noqa: BLE001 — the short list below still holds the facts
            brief = ""
    lines.append(brief or f"Dated {card['rx']['date']}. Medicines: "
                 + "; ".join(f"{m['name']} ({m['how'] or 'as written'})" for m in card["rx"]["meds"]))
    lines.append("Answer in two or three sentences: the date, who wrote it if known, and the medicines with how to "
                 "take them. The app shows the full prescription on a card under your answer.")
    return card, "\n".join(lines)


def focus_from_history(history: list[dict] | None) -> dict | None:
    """The newest card's focus in the conversation so far (stored history keeps each answer's structured)."""
    for h in reversed(history or []):
        if h.get("role") != "assistant":
            continue
        st = h.get("structured")
        rec = st.get("record") if isinstance(st, dict) else None
        if isinstance(rec, dict) and isinstance(rec.get("focus"), dict):
            return rec["focus"]
        return None  # the last answer had no card: an old focus no longer applies
    return None


def clean_focus(f: Any) -> dict | None:
    """A focus sent by the client: only known keys and short values (it is the person's own screen state)."""
    if not isinstance(f, dict):
        return None
    out: dict[str, str] = {}
    for k in ("kind", "measure", "at", "op", "id"):
        v = f.get(k)
        if isinstance(v, str) and 0 < len(v) <= 40:
            out[k] = v
    if out.get("measure") not in (*MEASURES, "rx", "sugar", None):
        return None
    return out or None


@dataclass
class Lookup:
    card: dict
    context: str


# ---------------------------------------------------------------- database
async def load_points(db: Any, cu: Any, key: str) -> list[Point]:
    """Readings of one measure from lab results and logged vitals, merged newest first."""
    from sqlalchemy import or_, select

    from app.models import Document, LabResult, Vital

    m = MEASURES[key]
    pts: list[Point] = []
    if m["loinc"]:
        rows = list(await db.scalars(
            select(LabResult).where(LabResult.user_id == cu.id, LabResult.value.is_not(None),
                                    or_(LabResult.loinc_code.in_(m["loinc"]), LabResult.loinc_code.is_(None)))
            .order_by(LabResult.observed_at.desc()).limit(400)))
        rows = [r for r in rows if r.loinc_code in m["loinc"] or (not r.loinc_code and loinc_for(r.test_name)[0] in m["loinc"])]
        titles: dict[str, str] = {}
        doc_ids = {r.document_id for r in rows if r.document_id}
        if doc_ids:
            for d in await db.scalars(select(Document).where(Document.user_id == cu.id, Document.id.in_(doc_ids))):
                if d.title:
                    titles[d.id] = d.title
        pts += [Point(at=r.observed_at, value=float(r.value), source="lab", unit=r.unit, lo=r.ref_low, hi=r.ref_high,
                      flag=r.flag if r.flag in ("H", "L") else None, doc_id=r.document_id,
                      title=titles.get(r.document_id or "")) for r in rows]
    if m["vitals"]:
        vs = list(await db.scalars(select(Vital).where(Vital.user_id == cu.id, Vital.type.in_(m["vitals"]))
                                   .order_by(Vital.measured_at.desc()).limit(400)))
        def src(v: Any) -> str:
            if getattr(v, "is_estimate", False):
                return "estimate"
            return "lab" if v.source in ("lab", "report") else "clinic" if v.source in ("clinic", "doctor") else "home"
        if key == "bp":
            dia = [v for v in vs if v.type == "bp_dia"]
            for s in (v for v in vs if v.type == "bp_sys"):
                d = min(dia, key=lambda x: abs((x.measured_at - s.measured_at).total_seconds()), default=None)
                pair = d if d is not None and abs((d.measured_at - s.measured_at).total_seconds()) <= 600 else None
                pts.append(Point(at=s.measured_at, value=s.value, value2=pair.value if pair else None, source=src(s), unit="mmHg",
                                 ids=(s.id, pair.id) if pair else (s.id,)))
        else:
            unit = m["unit"]
            for v in vs:
                val = v.value
                if key == "temp" and ((v.unit or "").upper().endswith("F") or val > 45):
                    val = round((val - 32) * 5 / 9, 1)
                pts.append(Point(at=v.measured_at, value=val, source=src(v), unit=unit if key == "temp" else (v.unit or unit), ids=(v.id,)))
    # a lab value also saved as a vital on the same day is one reading
    seen: set[tuple] = set()
    out = []
    for p in sorted(pts, key=lambda p: p.at, reverse=True):
        k = (p.at.date(), round(p.value, 1))
        if k in seen:
            continue
        seen.add(k)
        out.append(p)
    return out


async def load_prescriptions(db: Any, cu: Any) -> list[RxRow]:
    import json

    from sqlalchemy import select

    from app.models import Prescription

    rows = await db.scalars(select(Prescription).where(Prescription.user_id == cu.id, Prescription.status == "confirmed")
                            .order_by(Prescription.created_at.desc()).limit(30))
    out = []
    for r in rows:
        try:
            parsed = json.loads(cu.cipher.dec(r.parsed_enc))
        except Exception:  # noqa: BLE001 — an unreadable row is skipped
            continue
        out.append(RxRow(id=r.id, at=r.created_at, parsed=parsed if isinstance(parsed, dict) else {}, doc_id=r.document_id))
    return out


async def _med_start(db: Any, cu: Any, text: str) -> Lookup | None:
    from sqlalchemy import select

    from app.models import Medication

    meds = list(await db.scalars(select(Medication).where(Medication.user_id == cu.id)))
    low = text.lower()
    for md in meds:
        try:
            name = cu.cipher.dec(md.name_enc)
        except Exception:  # noqa: BLE001
            continue
        first = (name or "").split()[0].lower() if name else ""
        if len(first) >= 4 and re.search(rf"\b{re.escape(first)}", low):
            card = {"kind": "med", "measure": "med", "label": "Medicine",
                    "med": {"name": name, "dose": md.dose or "", "start": md.start_date.isoformat() if md.start_date else None,
                            "status": md.status},
                    "focus": {"kind": "med", "measure": "med", "id": md.id}}
            when = f"started on {_day(datetime.combine(md.start_date, datetime.min.time()))}" if md.start_date \
                else "its start date is not in their record"
            ctx = (f"RECORD LOOKUP: the person's medicine list has {name}{' ' + md.dose if md.dose else ''}, "
                   f"{when}, now {md.status}. Answer in one or two sentences from these facts only.")
            return Lookup(card, ctx)
    return None


async def lookup(db: Any, cu: Any, english: str, *, focus: dict | None = None,
                 today: date | None = None) -> Lookup | None:
    """The record lookup for this message, or None when it is not a question about the person's own records."""
    if cu is None or not (english or "").strip():
        return None
    a = parse(english, today=today)
    if not wants_lookup(english, a, focus):
        return None
    if a.med_start:
        if res := await _med_start(db, cu, english):
            return res
        if not a.measure and not a.rx:
            return None
    if a.rx or (not a.measure and (focus or {}).get("kind") == "rx"):
        from app.speech.record_explain import prescription_brief

        rows = await load_prescriptions(db, cu)
        return Lookup(*rx_card(rows, a, focus, brief_for=lambda r: prescription_brief(r.parsed, when=r.at)))
    if not a.measure:
        a.measure = (focus or {}).get("measure")
        if a.measure not in MEASURES:
            return None
    elif focus and a.op == "latest" and _SAME.search(english) and focus.get("op") in ("highest", "lowest", "all", "first", "compare"):
        a.op = focus["op"]  # "same for my BP" after "the highest sugar": the highest BP
    if a.measure == "sugar":
        if (focus or {}).get("measure") in SUGARS:
            a.measure = focus["measure"]
        else:
            have = []
            for k in SUGARS:
                pts = await load_points(db, cu, k)
                if pts:
                    have.append((k, pts))
            if len(have) == 1:
                a.measure = have[0][0]
                return Lookup(*reading_card(a.measure, have[0][1], a, focus))
            if not have:
                return Lookup(*reading_card("glucose_f", [], a, None))
            return Lookup(*ask_card([{"measure": k, "label": MEASURES[k]["label"], "count": len(p),
                                      "last": p[0].at.date().isoformat()} for k, p in have]))
    if a.measure not in MEASURES:
        return None
    return Lookup(*reading_card(a.measure, await load_points(db, cu, a.measure), a, focus))
