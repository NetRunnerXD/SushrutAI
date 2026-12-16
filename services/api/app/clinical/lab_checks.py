"""Plausibility checks on lab values read from a report.

A reader can drop a decimal point, read "11.2" as "112", or put a value on the wrong row. These checks mark a value
that cannot be right so the person looks at it again against the report. They never change a value and never say
anything about health: a marked value is "please check this reading", not "this result is abnormal".

Four checks, each a short code on the row (`check`):
  implausible  — outside anything a living person can have, in any unit the test is reported in
  unit         — fits the test, but in a different unit from the one printed next to it
  indices      — haemoglobin, PCV, RBC, MCV, MCH and MCHC on one report do not agree with each other
  differential — the white cell percentages add up to well away from 100%

The phone has the same checks (apps/android/domain/clinical/.../LabChecks.kt); both are tested against
apps/android/domain/clinical/src/test/resources/golden/lab_checks.jsonl.
"""
from __future__ import annotations

import re

VERSION = "labcheck-1.0"

# (low, high, units the scale is printed in; None = any unit). Limits are wide on purpose: the far edge of what has
# been recorded in a living person, so only a misread lands outside them.
_S = tuple[float, float, frozenset[str] | None]


def _sc(lo: float, hi: float, *units: str) -> _S:
    return lo, hi, frozenset(units) if units else None


SCALES: dict[str, tuple[_S, ...]] = {
    "718-7": (_sc(2, 25, "g/dl"), _sc(20, 250, "g/l")),                       # haemoglobin
    "6690-2": (_sc(0.1, 500_000),),                                           # WBC, thousands or per µL
    "777-3": (_sc(0.01, 2_000_000),),                                         # platelets, lakhs, thousands or per µL
    "789-8": (_sc(0.5, 9),),                                                  # RBC, millions per µL
    "4544-3": (_sc(5, 75, "%"), _sc(0.05, 0.75, "l/l")),                      # PCV
    "787-2": (_sc(40, 160),),                                                 # MCV fL
    "785-6": (_sc(10, 60),),                                                  # MCH pg
    "786-4": (_sc(20, 45, "g/dl", "%"), _sc(200, 450, "g/l")),                # MCHC
    "770-8": (_sc(0, 100, "%"),), "736-9": (_sc(0, 100, "%"),), "713-8": (_sc(0, 100, "%"),),
    "5905-5": (_sc(0, 100, "%"),), "706-2": (_sc(0, 100, "%"),),
    "4537-7": (_sc(0, 160),),                                                 # ESR
    "1558-6": (_sc(10, 1500, "mg/dl"), _sc(0.5, 85, "mmol/l")),               # glucose fasting
    "1521-4": (_sc(10, 1500, "mg/dl"), _sc(0.5, 85, "mmol/l")),               # glucose after a meal
    "2345-7": (_sc(10, 1500, "mg/dl"), _sc(0.5, 85, "mmol/l")),               # glucose random
    "4548-4": (_sc(3, 20, "%"), _sc(9, 190, "mmol/mol")),                     # HbA1c
    "2160-0": (_sc(0.1, 25, "mg/dl"), _sc(8, 2200, "umol/l")),                # creatinine
    "3091-6": (_sc(2, 500, "mg/dl"), _sc(0.5, 80, "mmol/l")),                 # urea
    "3094-0": (_sc(1, 250, "mg/dl"), _sc(0.3, 90, "mmol/l")),                 # BUN
    "3084-1": (_sc(0.5, 25, "mg/dl"), _sc(30, 1500, "umol/l")),               # uric acid
    "2951-2": (_sc(100, 190, "mmol/l", "meq/l"),),                            # sodium
    "2823-3": (_sc(1.5, 10, "mmol/l", "meq/l"),),                             # potassium
    "2075-0": (_sc(60, 150, "mmol/l", "meq/l"),),                             # chloride
    "17861-6": (_sc(3, 20, "mg/dl"), _sc(0.8, 5, "mmol/l")),                  # calcium
    "1975-2": (_sc(0, 50, "mg/dl"), _sc(0, 850, "umol/l")),                   # bilirubin total
    "1968-7": (_sc(0, 40, "mg/dl"), _sc(0, 700, "umol/l")),                   # bilirubin direct
    "1742-6": (_sc(1, 20_000),), "1920-8": (_sc(1, 20_000),),                # ALT, AST
    "6768-6": (_sc(5, 5000),),                                                # ALP
    "1751-7": (_sc(0.5, 7, "g/dl"), _sc(5, 70, "g/l")),                       # albumin
    "2885-2": (_sc(2, 15, "g/dl"), _sc(20, 150, "g/l")),                      # total protein
    "2093-3": (_sc(30, 1000, "mg/dl"), _sc(0.8, 26, "mmol/l")),               # cholesterol
    "2085-9": (_sc(5, 200, "mg/dl"), _sc(0.1, 5.2, "mmol/l")),                # HDL
    "13457-7": (_sc(5, 800, "mg/dl"), _sc(0.1, 20, "mmol/l")),                # LDL
    "2571-8": (_sc(10, 10_000, "mg/dl"), _sc(0.1, 113, "mmol/l")),            # triglycerides
    "3016-3": (_sc(0, 500),),                                                 # TSH
    "1989-3": (_sc(1, 300, "ng/ml"), _sc(2, 750, "nmol/l")),                  # vitamin D
    "2132-9": (_sc(20, 5000, "pg/ml"), _sc(15, 3700, "pmol/l")),              # vitamin B12
    "1988-5": (_sc(0, 600, "mg/l"), _sc(0, 60, "mg/dl")),                     # CRP
}
DIFFERENTIAL = ("770-8", "736-9", "713-8", "5905-5", "706-2")
_ORDER = ("implausible", "unit", "indices", "differential")


def norm_unit(unit: str | None) -> str:
    u = (unit or "").lower().replace("µ", "u").replace("μ", "u").replace(" ", "")
    u = re.sub(r"gms?(?=/|%|$)", "g", u)
    u = re.sub(r"mcmol|micromol", "umol", u)
    u = re.sub(r"lit(re|er)s?$|ltr$", "l", u)
    return {"g%": "g/dl", "mg%": "mg/dl", "meq/litre": "meq/l"}.get(u, u)


def _within(v: float, s: _S) -> bool:
    return s[0] <= v <= s[1]


def value_check(code: str | None, value: float | None, unit: str | None) -> str | None:
    scales = SCALES.get(code or "")
    if not scales or value is None:
        return None
    u = norm_unit(unit)
    own = [s for s in scales if s[2] is not None and u in s[2]] if u else []
    if own:
        if any(_within(value, s) for s in own):
            return None
        return "unit" if any(_within(value, s) for s in scales) else "implausible"
    if u and all(s[2] is not None for s in scales):
        return None  # a unit this check does not know: no basis to judge
    return None if any(_within(value, s) for s in scales) else "implausible"


def _off(a: float, b: float, tol: float = 0.10) -> bool:
    return abs(a - b) > tol * max(abs(b), 1e-9)


def check_rows(rows: list[tuple[str | None, float | None, str | None]]) -> list[str | None]:
    """One code or None per (loinc_code, value, unit) row, in the same order."""
    out: list[set[str]] = [set() for _ in rows]
    for i, (code, value, unit) in enumerate(rows):
        c = value_check(code, value, unit)
        if c:
            out[i].add(c)

    def first(code: str, ok_units: tuple[str, ...], lo: float, hi: float) -> tuple[int, float] | None:
        for i, (c, v, u) in enumerate(rows):
            if c == code and v is not None and (not u or norm_unit(u) in ok_units) and lo <= v <= hi and not out[i]:
                return i, v
        return None

    hb = first("718-7", ("g/dl",), 2, 25)
    pcv = first("4544-3", ("%",), 5, 75)
    rbc = first("789-8", ("10^6/ul", "mill/cumm", "million/cumm", "10^6/mm3", "x10^6/ul", "10^12/l"), 0.5, 9)
    relations = []
    if hb and pcv:
        relations.append((first("786-4", ("g/dl", "%"), 20, 45), hb[1] / pcv[1] * 100, (hb, pcv)))
    if pcv and rbc:
        relations.append((first("787-2", ("fl",), 40, 160), pcv[1] / rbc[1] * 10, (pcv, rbc)))
    if hb and rbc:
        relations.append((first("785-6", ("pg",), 10, 60), hb[1] / rbc[1] * 10, (hb, rbc)))
    for printed, computed, inputs in relations:
        if printed and _off(computed, printed[1]):
            for i, _ in (printed, *inputs):
                out[i].add("indices")

    diff = {}
    for i, (c, v, u) in enumerate(rows):
        if c in DIFFERENTIAL and c not in diff and v is not None and norm_unit(u) in ("", "%") and not out[i]:
            diff[c] = (i, v)
    if len(diff) >= 4 and "770-8" in diff and "736-9" in diff:
        total = sum(v for _, v in diff.values())
        if not 95 <= total <= 105:
            for i, _ in diff.values():
                out[i].add("differential")
    return [next((c for c in _ORDER if c in s), None) for s in out]


def apply_checks(lines: list) -> list:
    """Set `check` on LabLines (app.clinical.labs) and return them."""
    for line, c in zip(lines, check_rows([(r.loinc_code, r.value, r.unit) for r in lines])):
        line.check = c
    return lines
