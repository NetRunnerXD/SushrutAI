"""NPPA ceiling prices: the legal top price of each scheduled formulation under DPCO 2013.

The National Pharmaceutical Pricing Authority (NPPA) fixes a ceiling price per unit (one tablet, one capsule, one ml)
for every formulation on the National List of Essential Medicines, by Gazette notification. No one may sell a pack
above (ceiling x units) plus GST. The ceiling applies to every brand of that salt, strength and dose form, so it is a
price for brands that publish no MRP anywhere open.

Source files (services/api/catalogue/nppa/): `notifications.json` names each Gazette notification (official PDF
address, SHA-256, list, S.O. number, date in force) and `ceiling_prices.csv` holds the rows read from them. Gazette
notifications may be reproduced (Copyright Act 1957, s.52(1)(q)). The CSV is made with
`python -m app.pipelines.drugs nppa-parse` (needs `pdftotext` from poppler, and the PDFs in that folder) and loaded
with `python -m app.pipelines.drugs nppa`.

The PDF tables are read from `pdftotext -layout` text. A row whose cells wrap over several lines is printed with its
one-line cells (serial, unit, price) on the middle line, so the wrapped lines above and below that line are shared out
evenly: as many lines above the middle as below. Rows that still cannot be read into salts and strengths (vaccines,
"as licensed" rows, kits) are kept in the CSV with `usable=0` and a reason, and are not matched to medicines.

Pure Python (no database) so it can be tested offline.
"""
from __future__ import annotations

import csv
import hashlib
import json
import re
import statistics
import subprocess
from dataclasses import asdict, dataclass, field
from pathlib import Path

from app.medicine import cdci

SOURCE = "nppa"
CREDIT = "NPPA ceiling prices under DPCO 2013 (Gazette of India)"
LIST_URL = "https://nppa.gov.in/en/view_more?id=4"

_TAIL = re.compile(r"\s(?P<price>\d[\d,]*\.\d{1,2})\s+(?P<so>\d{3,5}\s*\(E\))(?:\s+(?P<date>\d{2}-\d{2}-\d{4}))?\s*$")
# the unit cell, just left of the price: "1 Tablet", "Each Pack", "Per 0.5 ml", "1000ml Glass", "Combi pack"
_UNIT_CELL = re.compile(r"(?:^|\s{2,})((?:1|Each|Per|Combi)\s+\S.{0,28}?|\d+\s*ml\b.{0,12}?)\s*$", re.IGNORECASE)
_HEAD = re.compile(r"^\s{0,3}(?P<sl>\d{1,3})(?=\s{2,}|\s*$)")
_NOISE = re.compile(r"GAZETTE OF INDIA|भाग|रािपत्र|राजपत्र|^\s*\d{1,3}\s*$|^\s*\[|^\s*Sl\.|^\s*No\.\s*$")
_LABEL = re.compile(r"\(\s*([A-H])\s*\)")
# words in the dose column that say what form it is, before the strength
_FORM_WORDS = [
    ("powder for injection", "INJ"), ("injection", "INJ"), ("infusion", "INJ"), ("eye drop", "EYE_DROPS"),
    ("eye ointment", "EYE_OINT"), ("ear drop", "EAR_DROPS"), ("drop", "DROPS"), ("dry syrup", "DRY_SYP"),
    ("oral liquid", "LIQUID"), ("syrup", "SYP"), ("suspension", "SUSP"), ("oral solution", "SOL"),
    ("capsule", "CAP"), ("tablet", "TAB"), ("cream", "CREAM"), ("ointment", "OINT"), ("gel", "GEL"),
    ("lotion", "LOTION"), ("suppository", "SUPP"), ("pessary", "PESSARY"), ("inhal", "INHALER"),
    ("respirator", "RESPULE"), ("nebul", "RESPULE"), ("solution", "SOL"), ("powder", "POWDER"),
    ("granules", "GRANULES"), ("sachet", "SACHET"), ("enema", "ENEMA"), ("patch", "PATCH"),
]
# Liquids by mouth: NPPA says "oral liquid", brands say syrup, suspension or solution. One ceiling covers them all.
ORAL_LIQUIDS = {"LIQUID", "SYP", "SUSP", "SOL", "DROPS"}
_RELEASE = [("sustained release", "SR"), ("extended release", "SR"), ("prolonged release", "SR"),
            ("modified release", "MR"), ("controlled release", "SR"), ("enteric coated", "DR"),
            ("gastro-resistant", "DR"), ("delayed release", "DR"), ("dispersible", "DT"), ("effervescent", "EFF")]


@dataclass
class CeilingRow:
    list_name: str               # "NLEM 2022" | "NLEM 2015"
    so_number: str               # "S.O. 1575(E)": the notification this list came from
    sl: int                      # serial number in its table
    medicine: str                # as printed: "Amoxicillin (A) + Clavulanic acid (B)"
    dose: str                    # as printed: "Tablet 500 mg (A) + 125 mg (B)"
    unit: str                    # "1 Tablet", "1 ML", "1 Vial"
    ceiling_inr: float           # per unit, GST not included
    effective_from: str          # ISO date
    source_url: str
    composition_key: str = ""
    form: str = ""
    releases: str = ""           # "IR" | "SR" | "DR/DT/IR" … ("/" when the row lists several)
    usable: int = 1
    reason: str = ""
    composition: list[dict] = field(default_factory=list)


# words the table breaks across lines without a hyphen
_JOINS = [(re.compile(r"\bgonado\s+tropin", re.IGNORECASE), "gonadotropin")]


def _clean(s: str) -> str:
    s = re.sub(r"\s+", " ", s.replace("\u00a0", " ")).strip(" -,")
    for pat, repl in _JOINS:
        s = pat.sub(repl, s)
    return s


def _cut(line: str, split: int) -> int:
    """Where the medicine cell ends and the dose cell starts on this line: the gap of 2+ spaces nearest the dose
    column; failing that, the word boundary just left of it (a long cell can run into the next column)."""
    best = None
    for m in re.finditer(r"\s{2,}", line):
        if (m.start() <= split + 3 and m.end() >= split - 10
                and (best is None or abs(m.end() - split) < abs(best - split))):
            best = m.end()
    if best is not None:
        return best
    k = min(split, len(line))
    while 0 < k < len(line) and not line[k - 1].isspace():
        k -= 1
    return k


def _cells(line: str, start: int, stop: int, split: int) -> tuple[str, str]:
    seg = line[:stop] if stop else line
    k = _cut(seg, split)
    return _clean(seg[start:k]) if k > start else "", _clean(seg[max(k, start):])


_DOSE_WORD = re.compile(r"tablet|capsule|coat|release|inject|oral|liquid|syrup|drop|cream|ointment|gel|powder|"
                        r"solution|suspension|dispers|sustain|modified|prolong|extend|delay|enteric|vial|bottle|"
                        r"lotion|inhal|spray|patch|suppos|enema|\bm?l\b|mg|mcg|iu\b", re.IGNORECASE)


def _unspill(med: str, dose: str, *, anchor: bool) -> tuple[str, str]:
    """Moves a piece of the medicine cell that the layout put in the dose column back: "(A)", "(2-", "gonado"."""
    m = re.match(r"(\(\s*[A-H]\s*\)|\(\d+-?|[a-z]{4,})(?=\s+[A-Z(]|$)", dose)
    if not m or _DOSE_WORD.search(m.group(1)):
        return med, dose
    lab = re.fullmatch(r"\(\s*([A-H])\s*\)", m.group(1))
    if lab and re.search(rf"\(\s*{lab.group(1)}\s*\)", med):  # the dose's own label for a salt named here
        return med, dose
    rest = dose[m.end():]
    if not anchor and (rest.strip() or not med):
        return med, dose
    return _clean(f"{med} {m.group(1)}"), _clean(rest)


def parse_table_text(text: str, *, list_name: str, so_number: str, effective_from: str,
                     source_url: str) -> list[CeilingRow]:
    """The English table of one NPPA ceiling-price notification (pdftotext -layout) -> rows, in order."""
    lines = text.splitlines()
    try:
        start = next(i for i, ln in enumerate(lines) if "(6a)" in ln)
    except StopIteration:
        return []
    end = next((i for i in range(start, len(lines)) if re.match(r"^\s*Notes?\s*[:.-]", lines[i])), len(lines))
    body = lines[start + 1:end]
    page = [("GAZETTE" in ln or "भाग" in ln) for ln in body]

    # anchors: lines with a serial number at the left and the price / S.O. columns at the right
    anchors: list[tuple[int, int, int, int | None]] = []   # (line, unit column, serial end, serial)
    for i, ln in enumerate(body):
        t = _TAIL.search(ln)
        if not t or page[i]:
            continue
        h = _HEAD.match(ln)
        left = ln[: t.start() + 1]
        u = _UNIT_CELL.search(left)
        unit_col = (u.start(1) if u else t.start() + 1)
        anchors.append((i, unit_col, h.end() if h else 0, int(h.group("sl")) if h else None))
    if not anchors:
        return []
    # where the dose column starts, per page: from anchor lines that show both a medicine and a dose cell
    page_no, n = [], 0
    for flag in page:
        n += flag
        page_no.append(n)
    splits: dict[int, list[int]] = {}
    for i, unit_col, s_end, sl in anchors:
        m = re.search(r"\S(\s{2,})\S", body[i][s_end:unit_col])
        if m and sl is not None:
            splits.setdefault(page_no[i], []).append(s_end + m.end(1))
    every = [x for v in splits.values() for x in v] or [30]

    def is_text(j: int) -> bool:
        return bool(body[j].strip()) and not page[j] and not _NOISE.search(body[j])

    rows: list[CeilingRow] = []
    prev_below = 0
    for k, (i, unit_col, s_end, sl) in enumerate(anchors):
        split = int(statistics.median(splits.get(page_no[i]) or every))
        lo = anchors[k - 1][0] + 1 if k else 0
        between = [j for j in range(lo, i) if is_text(j)]
        new_page = k == 0 or page_no[anchors[k - 1][0]] != page_no[i]
        if new_page:
            between = [j for j in between if page_no[j] == page_no[i]]
            above_n = len(between)
        else:
            above_n = max(0, len(between) - prev_below)
        above = between[len(between) - above_n:] if above_n else []
        nxt = anchors[k + 1][0] if k + 1 < len(anchors) else len(body)
        after = [j for j in range(i + 1, nxt) if is_text(j) and page_no[j] == page_no[i]]
        below = after[: len(above)]
        prev_below = len(below)

        meds, doses = [], []
        for j in above + [i] + below:
            ln = body[j]
            if j == i:
                a, b = _cells(ln, s_end, unit_col, split)
                mid = ln[s_end:unit_col]
                if mid.strip() and not re.search(r"\S\s{2,}\S", mid.strip()):  # one cell only: which column?
                    col = s_end + (len(mid) - len(mid.lstrip()))
                    a, b = (_clean(mid), "") if col < split - 3 else ("", _clean(mid))
            else:
                a, b = _cells(ln, 0, unit_col + 1, split)
            a, b = _unspill(a, b, anchor=j == i)
            meds.append(a)
            doses.append(b)
        t = _TAIL.search(body[i])
        unit = _clean(body[i][unit_col:t.start() + 1]) if unit_col <= t.start() else ""
        row = CeilingRow(list_name=list_name, so_number=so_number,
                         sl=sl if sl is not None else (rows[-1].sl + 1 if rows else 1),
                         medicine=_clean(" ".join(meds)), dose=_clean(" ".join(doses)), unit=unit,
                         ceiling_inr=float(t.group("price").replace(",", "")), effective_from=effective_from,
                         source_url=source_url)
        read_composition(row)
        rows.append(row)
    return rows


def form_of(dose: str) -> str:
    t = dose.lower()
    return next((code for words, code in _FORM_WORDS if words in t), "")


def releases_of(dose: str) -> str:
    t = dose.lower().replace("-", " ").replace("gastro resistant", "gastro-resistant")
    found = {code for words, code in _RELEASE if words in t}
    if "conventional" in t or not found:
        found.add("IR")
    return "/".join(sorted(found))


def read_composition(row: CeilingRow) -> None:
    """Fill composition, key, form and release from the printed medicine and dose cells (in place)."""
    med, dose = row.medicine, row.dose
    if not med or not dose:
        row.usable, row.reason = 0, "row not read"
        return
    if re.search(r"\bas licen[cs]ed\b|vaccine|immunoglobulin|antiserum|antivenom|insulin|kit\b|combi", f"{med} {dose}", re.IGNORECASE):
        row.usable, row.reason = 0, "no per-salt strength (biological, kit or 'as licensed')"
        return
    row.form = form_of(dose)
    row.releases = releases_of(dose)
    med = re.sub(r"^[^\[]*\[(.*)\][*\s]*$", r"\1", med)          # "Co-trimoxazole [Sulphamethoxazole (A) + ...]"
    med = re.sub(r"\b5\s*-?\s*amino\s*salicylic\s+acid\b", "mesalazine", med, flags=re.IGNORECASE)
    labels = _LABEL.findall(med)
    if labels:
        names = [n for n in re.split(r"\(\s*[A-H]\s*\)\s*\+?", med) if n.strip(" +")]
        names = [_clean(n.strip(" +")) for n in names][: len(labels)]
        strengths: dict[str, str] = {}
        for m in re.finditer(r"([\d.]+\s*[a-zA-Zµ%]+(?:\s*/\s*[\d.]*\s*m?l)?)\s*\(\s*([A-H])\s*\)", dose):
            strengths.setdefault(m.group(2), m.group(1))
        per = re.search(r"/\s*([\d.]*)\s*(ml)\b", dose, re.IGNORECASE)
        comp = []
        for lab, name in zip(labels, names):
            tok = strengths.get(lab)
            if not tok:
                row.usable, row.reason = 0, "strength for each salt not found"
                return
            if per and "/" not in tok:
                tok = f"{tok}/{per.group(1) or 1}{per.group(2)}"
            comp.append({"generic": cdci.generic_of(name.lower()), **cdci._strength(tok)})
    else:
        toks = re.findall(r"\d+(?:\.\d+)?\s*(?:mg|mcg|µg|g|gm|iu|%|units?)(?:\s*/\s*[\d.]*\s*(?:ml|g)\b)?", dose, re.IGNORECASE)
        if len(toks) != 1:
            row.usable, row.reason = 0, "no single strength" if not toks else "several strengths in one row"
            return
        comp = [{"generic": cdci.generic_of(re.sub(r"\(.*?\)", " ", med).lower().strip()), **cdci._strength(toks[0])}]
    if any(not c["generic"] or c.get("strength") is None for c in comp):
        row.usable, row.reason = 0, "salt or strength not read"
        return
    row.composition = comp
    row.composition_key = "+".join(sorted(cdci.ingredient_key(c) for c in comp))
    if not row.form:
        row.usable, row.reason = 0, "dose form not read"


def form_matches(ceiling_form: str, product_form: str | None) -> bool:
    if not ceiling_form or not product_form:
        return False
    p = product_form.upper()
    if ceiling_form == "LIQUID":
        return p in ORAL_LIQUIDS
    if ceiling_form == p:
        return True
    return {ceiling_form, p} <= {"TAB", "SL_TAB"} or {ceiling_form, p} <= {"DRY_SYP", "SUSP"}


def release_matches(releases: str, product_release: str | None) -> bool:
    allowed = set((releases or "IR").split("/"))
    r = (product_release or "IR").upper()
    if r in ("CHW", "ODT"):
        r = "IR"
    return r in allowed


CSV_FIELDS = ["list_name", "so_number", "sl", "medicine", "dose", "unit", "ceiling_inr", "effective_from",
              "source_url", "composition_key", "form", "releases", "usable", "reason"]


def write_csv(rows: list[CeilingRow], path: Path) -> None:
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=CSV_FIELDS)
        w.writeheader()
        for r in rows:
            d = asdict(r)
            w.writerow({k: d[k] for k in CSV_FIELDS})


def read_csv(path: Path) -> list[CeilingRow]:
    out = []
    with path.open(encoding="utf-8", newline="") as f:
        for d in csv.DictReader(f):
            r = CeilingRow(list_name=d["list_name"], so_number=d["so_number"], sl=int(d["sl"]), medicine=d["medicine"],
                           dose=d["dose"], unit=d["unit"], ceiling_inr=float(d["ceiling_inr"]),
                           effective_from=d["effective_from"], source_url=d["source_url"],
                           composition_key=d["composition_key"], form=d["form"], releases=d["releases"],
                           usable=int(d["usable"]), reason=d["reason"])
            read_composition(r)   # salts are read again, so names follow the current spelling table
            out.append(r)
    return out


def parse_notifications(folder: Path) -> list[CeilingRow]:
    """Every row of every notification in folder/notifications.json, read from its PDF (checked by SHA-256)."""
    rows: list[CeilingRow] = []
    for n in json.loads((folder / "notifications.json").read_text(encoding="utf-8")):
        pdf = folder / n["file"]
        if not pdf.exists():
            raise FileNotFoundError(f"{pdf.name}: download it from {n['source_url']}")
        digest = hashlib.sha256(pdf.read_bytes()).hexdigest()
        if digest != n["sha256"]:
            raise ValueError(f"{pdf.name}: SHA-256 {digest} is not the one recorded ({n['sha256']})")
        text = subprocess.run(["pdftotext", "-layout", str(pdf), "-"], check=True, capture_output=True,
                              text=True).stdout
        got = parse_table_text(text, list_name=n["list_name"], so_number=n["so_number"],
                               effective_from=n["effective_from"], source_url=n["source_url"])
        if n.get("rows") and len(got) != n["rows"]:
            raise ValueError(f"{pdf.name}: read {len(got)} rows, the table has {n['rows']}")
        rows += got
    return rows
