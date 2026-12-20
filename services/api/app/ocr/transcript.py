"""Two-step prescription reading, step 2: turn a VLM's plain-text transcription into medicine lines.

Small vision models (Qwen3-VL-4B, Qwen2.5-VL-3B, MedGemma-4B) transcribe handwriting far better in plain text
than under a forced JSON schema — with JSON, Qwen3-VL returned empty lists on most handwritten pages; in plain
text it transcribed them in ~2 s. So the model only transcribes, and this module does the structuring.
"""
from __future__ import annotations

import re

TRANSCRIBE_PROMPT = """This is an Indian doctor's prescription (printed and/or handwritten).
Transcribe every MEDICINE line exactly as written — the medicine name, strength, dose, how often and how long —
one medicine per line, starting each line with "MED: ".
Medicine lines usually start with Tab, Cap, Syp, Inj, Susp, Drops, Sachet, Oint or a number.
Then write one line starting "TESTS: " with any tests/investigations written (or "none"),
and one line starting "DIAGNOSIS: " with the diagnosis if written (or "none").
Do not add anything that is not written on the page.{ocr_hint}"""

# ---------------------------------------------------------------- Gemini: one structured read (app/llm/gemini_vision.py)
# A large hosted model follows a schema without the empty-list failure of the small local readers, so it reads
# each medicine's parts directly. Every field is copied as written; the app's own parsers still turn the line
# into doses/day and days (abbreviations.py), so the meaning of "1-0-1" or "BD" never depends on the model.
RX_SYSTEM = ("You transcribe Indian doctors' prescriptions for a patient app. Accuracy matters more than "
             "completeness: never guess a medicine name you cannot read, never add anything not written.")
RX_PROMPT = """Read this prescription (printed and/or handwritten, may mix English with Indian languages).

medicines: only the medicines the doctor is prescribing now - lines that start with Tab, Cap, Syp, Inj, Susp, Drops,
Oint, Sachet, Cream, Gel, Rx or a number. NOT: tests/investigations, advice (diet, rest, exercise), the clinic's
letterhead, printed adverts or logos, medicine names in the history or allergy section, or crossed-out lines.
For each one, copy as written:
- as_written: the whole line (name, strength, dose, how often, when, how long)
- name: the medicine's name without Tab/Cap/Syp prefix and without the dose schedule (keep suffixes like D, DSR, XL, 625, Forte)
- form: tablet, capsule, syrup, injection, drops, ointment, cream, gel, sachet, suspension, inhaler or other
- strength: e.g. "500 mg", "60K", "5 ml" ("" if not written)
- frequency: as written, e.g. "1-0-1", "BD", "TDS", "OD", "SOS", "once a week" ("" if not written)
- timing: e.g. "after food", "before breakfast", "at night" ("" if not written)
- duration: e.g. "5 days", "1 month", "x 10d" ("" if not written)
- legibility: clear, partly (some letters guessed) or unclear (the name itself is uncertain)
- other_readings: when legibility is partly or unclear, up to 2 other ways the name could be read, most likely
  first, spelled as letters you see (do not invent a medicine to fit); [] when the name is clear
- box_2d: where this medicine's lines are on the page, as [ymin, xmin, ymax, xmax] scaled 0-1000, covering the
  whole order (name, dose and schedule lines)
tests: tests or investigations advised. diagnosis: the diagnosis or complaint if written.
advice: non-medicine instructions. follow_up: when to come back, as written.
doctor_name, clinic, date: as printed or written ("" if absent). doctor_box_2d: where the doctor's name and clinic are,
as [ymin, xmin, ymax, xmax] scaled 0-1000 ([] if absent).
is_prescription: false if this page is not a prescription at all."""
_STR = {"type": "STRING"}
RX_SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "is_prescription": {"type": "BOOLEAN"},
        "medicines": {"type": "ARRAY", "items": {"type": "OBJECT", "properties": {
            "as_written": _STR, "name": _STR, "form": _STR, "strength": _STR, "frequency": _STR, "timing": _STR,
            "duration": _STR, "legibility": {"type": "STRING", "enum": ["clear", "partly", "unclear"]},
            "other_readings": {"type": "ARRAY", "items": _STR},
            "box_2d": {"type": "ARRAY", "items": {"type": "INTEGER"}}},
            "required": ["as_written", "name", "legibility"],
            "propertyOrdering": ["as_written", "name", "form", "strength", "frequency", "timing", "duration", "legibility",
                                 "other_readings", "box_2d"]}},
        "tests": {"type": "ARRAY", "items": _STR}, "diagnosis": {"type": "ARRAY", "items": _STR},
        "advice": {"type": "ARRAY", "items": _STR}, "follow_up": _STR,
        "doctor_name": _STR, "clinic": _STR, "date": _STR,
        "doctor_box_2d": {"type": "ARRAY", "items": {"type": "INTEGER"}},
    },
    "required": ["is_prescription", "medicines"],
    "propertyOrdering": ["is_prescription", "doctor_name", "clinic", "date", "doctor_box_2d", "diagnosis", "medicines", "tests",
                         "advice", "follow_up"],
}


def page_box(v: object) -> list[float] | None:
    """A model's [ymin, xmin, ymax, xmax] on a 0-1000 scale -> [x, y, w, h] as shares of the page (0..1), for the
    screen to outline the line on the photo. None when it is missing or not a box."""
    if not isinstance(v, (list, tuple)) or len(v) != 4:
        return None
    try:
        y0, x0, y1, x1 = (min(1000.0, max(0.0, float(a))) for a in v)
    except (TypeError, ValueError):
        return None
    if y1 - y0 < 5 or x1 - x0 < 5:
        return None
    return [round(x0 / 1000, 4), round(y0 / 1000, 4), round((x1 - x0) / 1000, 4), round((y1 - y0) / 1000, 4)]


def from_structured(raw: dict) -> dict:
    """Gemini's structured read -> the same {"medicines": [{"line", "name", ...}], "tests", "diagnosis"} the
    transcript parser gives, plus the extra fields. Lines that are clearly not medicine orders are still dropped."""
    meds, seen = [], set()
    for m in (raw or {}).get("medicines") or []:
        line = fix_shorthand(re.sub(r"\s+", " ", str(m.get("as_written") or "")).strip())
        name = re.sub(r"\s+", " ", str(m.get("name") or "")).strip(" .,:;-")
        name = _FORM_PREFIX.sub("", name, count=1).strip() or name
        if not name or len(re.sub(r"[^A-Za-z]", "", name)) < 2 or _NO_MED.match(name) or _ADVICE.match(name) or _ADVICE.match(line):
            continue
        k = re.sub(r"\W", "", name.lower())
        if k in seen:
            continue
        seen.add(k)
        # the schedule pieces are joined back onto the line so abbreviations.py reads them even when the model
        # split them off the line it copied
        extra = " ".join(str(m.get(f) or "") for f in ("frequency", "timing", "duration") if m.get(f)
                         and str(m.get(f)).lower() not in line.lower())
        meds.append({"line": f"{line} {extra}".strip() or name, "name": name,
                     "form": str(m.get("form") or ""), "strength": str(m.get("strength") or "").strip(),
                     "legibility": m.get("legibility") or "clear",
                     "other_readings": [re.sub(r"\s+", " ", str(x)).strip(" .,:;-") for x in (m.get("other_readings") or [])
                                        if str(x).strip()][:2],
                     "box": page_box(m.get("box_2d"))})
    clean = lambda xs: [str(x).strip() for x in (xs or []) if str(x).strip() and str(x).strip().lower() not in ("none", "nil", "-")]  # noqa: E731
    return {"medicines": meds[:20], "tests": clean(raw.get("tests"))[:12], "diagnosis": clean(raw.get("diagnosis"))[:6],
            "advice": clean(raw.get("advice"))[:10], "follow_up": str(raw.get("follow_up") or "").strip(),
            "doctor": {"name": str(raw.get("doctor_name") or "").strip(), "qualification": "",
                       "clinic": str(raw.get("clinic") or "").strip()},
            "date": str(raw.get("date") or "").strip(), "is_prescription": raw.get("is_prescription", True),
            "doctor_box": page_box(raw.get("doctor_box_2d"))}


# Longest alternatives first so "Syrup" is not cut to "up" by "Syr".
_FORMS_ALT = (r"tablets?|tabs?|capsules?|caps?|syrup|syr|syp|injection|inj|suspension|susp|sachet|ointment|oint|"
              r"drops?|gel|cream|lotion|tb|t|c")
_NUMBERING = r"(?:\d{1,2}\s*[.)/]\s*|[-•*·]\s*)?"
_FORM_PREFIX = re.compile(rf"(?i)^\s*{_NUMBERING}(?:(?:{_FORMS_ALT})\b\.?\s*)?")
_MED_START = re.compile(rf"(?i)^\s*{_NUMBERING}(?:{_FORMS_ALT})\b")
_ADVICE = re.compile(rf"(?i)^\s*{_NUMBERING}(adv|advice|rest|diet|review|follow|plenty|avoid|admit|"
                     r"nebuli[sz]e|ice|warm|cbc|tests?|investigations?|diagnosis|dx|c/o|o/e|bp|pulse)\b")

# What a model writes in the medicines list when the page has none (a page of tests only): never a medicine
_NO_MED = re.compile(r"(?i)^(none|nil|null|n/?a|not (?:written|mentioned|specified|applicable|available)|no (?:medicines?|medications?).*)$")

_STOP_WORD = re.compile(r"(?i)^(one|two|three|half|once|twice|thrice|daily|at|before|after|with|for|every|"
                        r"tabs?|caps?|ml|od|bd|tds|qid|hs|sos|stat|x|iv|im|sc|po|if|in|each|per|then|morning|night|"
                        r"weekly|monthly|alternate|days?|weeks?|months?|till|until|apply|local|l/a)$")
_NUM = re.compile(r"^\d+(?:\.\d+)?$")
_NUM_UNIT = re.compile(r"(?i)^\d+(?:\.\d+)?(?:mg|mcg|gm|g|ml|iu|%)$")
_UNIT = re.compile(r"(?i)^(mg|mcg|gm|g|ml|iu|%)$")

# Frequent VLM misreads of handwritten Rx shorthand
_SHORTHAND_FIXES = [
    (re.compile(r"(?<![\w.])(?:505|5o5|s0s|50s|5os)(?![\w.])", re.I), "SOS"),
    (re.compile(r"(?<![\w.])(?:8D|B0)(?![\w.])"), "BD"),
    (re.compile(r"(?<![\w.])0D(?![\w.])", re.I), "OD"),
    (re.compile(r"(?<![\w.])(?:TD5|T0S)(?![\w.])", re.I), "TDS"),
    (re.compile(r"(?<![\w.])H5(?![\w.])"), "HS"),
]


def fix_shorthand(line: str) -> str:
    for pat, rep in _SHORTHAND_FIXES:
        line = pat.sub(rep, line)
    return line


def medicine_name(line: str) -> str:
    """'Tab. Celin 500 mg 1 BD' -> 'Celin 500 mg';  'Tab. Montair FX 1 OD' -> 'Montair FX';
    'Syrup Allegra: Fexofenadine(30 mg)' -> 'Allegra';  'Cap Uprise D3 60K weekly' -> 'Uprise D3 60K'."""
    body = _FORM_PREFIX.sub("", line, count=1).strip()
    body = re.split(r"[:(;,]|\s[-–—]\s|\s[xX]\s*\d", body, maxsplit=1)[0].strip()
    toks = body.split()
    name: list[str] = []
    i = 0
    while i < len(toks):
        t = toks[i]
        if _STOP_WORD.match(t) or _NUM.match(t) or _NUM_UNIT.match(t) or re.match(r"^\d+-\d+", t):
            break
        name.append(t)
        i += 1
    if not name or not re.match(r"[A-Za-z]", name[0]):
        return ""
    strength = ""
    if i < len(toks):
        t = toks[i]
        if _NUM_UNIT.match(t):
            strength = t
        elif _NUM.match(t) and i + 1 < len(toks) and _UNIT.match(toks[i + 1]):
            strength = f"{t} {toks[i + 1]}"
        elif _NUM.match(t) and float(t) >= 10:  # bare "40", "500", "650" — not dose counts like "1" or "2"
            strength = t
    return " ".join([*name, strength]).strip(" .")


def _key(line: str) -> str:
    return re.sub(r"\W", "", re.sub(rf"^\s*{_NUMBERING}", "", line).lower())


def parse_transcript(text: str) -> dict:
    meds, tests, diagnosis, seen = [], [], [], set()
    for raw in (text or "").splitlines():
        line = raw.strip().strip("`").strip()
        if not line:
            continue
        upper = line.upper()
        if upper.startswith("TESTS:"):
            v = line[6:].strip()
            if v and v.lower() not in ("none", "nil", "-"):
                tests += [t.strip() for t in re.split(r"[,;]", v) if t.strip()]
            continue
        if upper.startswith("DIAGNOSIS:"):
            v = line[10:].strip()
            if v and v.lower() not in ("none", "nil", "-"):
                diagnosis.append(v)
            continue
        if upper.startswith("MED:"):
            line = line[4:].strip()
        elif not _MED_START.match(line):
            continue  # unlabelled prose — only accept lines that look like medicine orders
        if not line or _ADVICE.match(line):
            continue
        line = fix_shorthand(line)
        name = medicine_name(line)
        if not name or len(re.sub(r"[^A-Za-z]", "", name)) < 2 or _NO_MED.match(name):
            continue
        k = _key(line)
        if k in seen:  # models sometimes repeat a line verbatim
            continue
        seen.add(k)
        meds.append({"line": line, "name": name})
    return {"medicines": meds[:15], "tests": tests[:12], "diagnosis": diagnosis[:6]}
