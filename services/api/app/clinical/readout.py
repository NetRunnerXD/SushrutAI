"""The readout of a person's own checked record: a lab report or a prescription, laid out to be read on screen.

A lab report readout groups the values by panel (blood count, sugar, kidney, liver, ...), puts the values outside
their range first, and for each value says: where it sits on its range (for a bar), how far out it is, what the test
measures, and how it moved since the earlier results of the same test. A value the plausibility checks marked
(app/clinical/lab_checks.py) is shown as "check against the paper", never explained.

A prescription readout lists each medicine with its salts, when and how long to take it, and its price: the
government sources in app/medicine/prices.py (its own Jan Aushadhi MRP, the NPPA ceiling, or the same medicine at Jan
Aushadhi), or the MRP the person typed from their strip. Where the schedule and the duration are known it adds what
the course costs, and the total for the prescription.

Both readouts carry suggested questions, which the screen offers as one-tap questions about this record
(POST /records/ask). Nothing here names a diagnosis or a cause: a range only says whether a number is usual.

The pure functions (lab_readout, rx_readout, rx_price_facts) are tested without a database.
"""
from __future__ import annotations

import json
import re
from datetime import date, datetime
from typing import Any

from app.medicine import prices as pm

FAR_FACTOR = 2.0
TREND_SAME = 0.05

# panels, in the order a report usually prints them; a test goes in the first panel whose words it matches
PANELS: list[tuple[str, str, str]] = [
    ("blood_count", "Blood count", (r"h(a)?emoglobin|\bhb\b|wbc|leu[ck]ocyte|platelet|\brbc\b|erythrocyte|\bpcv\b|"
                                     r"h(a)?ematocrit|\bmcv\b|\bmch|\brdw\b|\bmpv\b|neutrophil|lymphocyte|"
                                     r"eosinophil|monocyte|basophil|\besr\b|sedimentation|\btlc\b|\bdlc\b")),
    ("sugar", "Blood sugar", r"glucose|sugar|hba1c|glycated|glycosylated|\bfbs\b|\bppbs\b|\brbs\b"),
    ("kidney", "Kidney", (r"creatinine|urea|\bbun\b|uric acid|egfr|\bgfr\b|sodium|potassium|chloride|"
                          r"bicarbonate|electrolyte")),
    ("liver", "Liver", (r"bilirubin|sgpt|sgot|\balt\b|\bast\b|alkaline phosphatase|\balp\b|\bggt\b|gamma|"
                        r"albumin|globulin|total protein|a/g ratio")),
    ("lipids", "Cholesterol and fats", r"cholesterol|\bhdl\b|\bldl\b|\bvldl\b|triglyceride|lipid"),
    ("thyroid", "Thyroid", r"\btsh\b|thyroid|\bt3\b|\bt4\b|thyroxine|triiodothyronine"),
    ("vitamins", "Vitamins and iron", r"vitamin|cobalamin|folate|ferritin|\biron\b|\btibc\b|transferrin"),
    ("minerals", "Minerals", r"calcium|phosphorus|magnesium"),
    ("inflammation", "Inflammation", r"\bcrp\b|c.reactive"),
    ("urine", "Urine", r"urine|urinary|pus cell|epithelial|cast|crystal|specific gravity"),
]
OTHER = ("other", "Other tests")

# What each common test measures, in plain words (the 13 in app.clinical.labs.LAB_EDUCATION are used as they are).
# Only what the test measures: what a value means for a person is for their doctor.
MEASURES: dict[str, str] = {
    "789-8": "The number of red blood cells, which carry oxygen.",
    "4544-3": "How much of the blood's volume is red blood cells.",
    "787-2": "The average size of the red blood cells.",
    "785-6": "The average amount of haemoglobin in each red blood cell.",
    "786-4": "How concentrated the haemoglobin is inside the red blood cells.",
    "788-0": "How much the red blood cells vary in size.",
    "32623-1": "The average size of the platelets.",
    "751-8": "The number of neutrophils, the white blood cells that first respond to bacteria.",
    "731-0": "The number of lymphocytes, the white blood cells that respond to viruses and make antibodies.",
    "742-7": "The number of monocytes, white blood cells that clear germs and damaged cells.",
    "711-2": "The number of eosinophils, white blood cells involved in allergies and some infections.",
    "770-8": "The share of white blood cells that are neutrophils.",
    "736-9": "The share of white blood cells that are lymphocytes.",
    "713-8": "The share of white blood cells that are eosinophils.",
    "5905-5": "The share of white blood cells that are monocytes.",
    "706-2": "The share of white blood cells that are basophils.",
    "4537-7": "How fast red blood cells settle in a tube, a general sign of inflammation.",
    "1521-4": "Blood sugar about two hours after a meal.",
    "2345-7": "Blood sugar at any time of day, with or without a recent meal.",
    "3094-0": "Urea nitrogen in the blood, a waste product the kidneys clear.",
    "3091-6": "Urea in the blood, a waste product of protein that the kidneys clear.",
    "3084-1": "Uric acid in the blood, a waste product the kidneys clear.",
    "62238-1": "An estimate of how well the kidneys filter the blood, worked out from creatinine.",
    "2951-2": "Sodium, a salt that keeps the body's water balance.",
    "2823-3": "Potassium, a salt the heart and muscles need to work normally.",
    "2075-0": "Chloride, a salt that works with sodium to keep the body's water balance.",
    "17861-6": "Calcium in the blood, needed for bones, nerves and muscles.",
    "1975-2": "Bilirubin, a yellow pigment from old red blood cells that the liver clears.",
    "1968-7": "The part of bilirubin the liver has already processed.",
    "1920-8": "AST (SGOT), an enzyme found in the liver, heart and muscles.",
    "6768-6": "Alkaline phosphatase, an enzyme from the liver, bile ducts and bones.",
    "2324-2": "GGT, an enzyme from the liver and bile ducts.",
    "1751-7": "Albumin, the main protein in blood, made by the liver.",
    "2885-2": "All the protein in the blood: albumin and globulins.",
    "2085-9": "HDL cholesterol, the kind that carries cholesterol away from the arteries.",
    "3024-7": "Free T4, the thyroid hormone not bound to proteins.",
    "3051-0": "Free T3, the active thyroid hormone not bound to proteins.",
    "3026-2": "Total T4, a thyroid hormone.",
    "3053-6": "Total T3, a thyroid hormone.",
    "2276-4": "Ferritin, the body's stored iron.",
    "2498-4": "Iron in the blood.",
    "2500-7": "How much iron the blood can carry.",
    "1988-5": "CRP, a protein the liver makes when there is inflammation.",
    "2857-1": "PSA, a protein made by the prostate.",
}


def _f(x: float | None) -> str:
    return "" if x is None else f"{x:g}"


def panel_of(name: str) -> tuple[str, str]:
    for pid, label, pat in PANELS:
        if re.search(pat, name or "", re.IGNORECASE):
            return pid, label
    return OTHER


def status_of(value: float | None, ref_low: float | None, ref_high: float | None, flag: str | None) -> str:
    """'high' | 'low' | 'normal' | 'no_range' | 'no_value'. The report's own H/L flag wins over the range."""
    f = (flag or "").upper()[:1]
    if f == "H":
        return "high"
    if f == "L":
        return "low"
    if value is None:
        return "no_value"
    if ref_high is not None and value > ref_high:
        return "high"
    if ref_low is not None and value < ref_low:
        return "low"
    if ref_low is None and ref_high is None:
        return "no_range"
    return "normal"


def bar_position(value: float | None, ref_low: float | None, ref_high: float | None) -> float | None:
    """Where the value sits on a bar whose middle half is the normal range (0..1, clamped). None without a range."""
    if value is None:
        return None
    if ref_low is not None and ref_high is not None and ref_high > ref_low:
        p = 0.25 + 0.5 * (value - ref_low) / (ref_high - ref_low)
    elif ref_high is not None and ref_high > 0:      # "up to X": the normal part is the left three quarters
        p = 0.75 * value / ref_high
    elif ref_low is not None and ref_low > 0:        # "X or more": the normal part is the right three quarters
        p = 0.25 * value / ref_low if value < ref_low else 0.25 + 0.5 * min(1.0, (value - ref_low) / ref_low)
    else:
        return None
    return round(min(1.0, max(0.0, p)), 3)


def how_far(status: str, value: float | None, ref_low: float | None, ref_high: float | None) -> tuple[int | None, bool]:
    """-> (percent outside the nearest limit, far outside: at least double the top or at most half the bottom)."""
    if value is None:
        return None, False
    if status == "high" and ref_high:
        return round((value - ref_high) / abs(ref_high) * 100), value >= FAR_FACTOR * ref_high
    if status == "low" and ref_low:
        return round((ref_low - value) / abs(ref_low) * 100), value <= ref_low / FAR_FACTOR
    return None, False


def trend_of(value: float | None, earlier: list[dict]) -> str | None:
    last = next((e["value"] for e in reversed(earlier) if e.get("value") is not None), None)
    if value is None or last in (None, 0):
        return None
    change = (value - last) / abs(last)
    return "same" if abs(change) <= TREND_SAME else "up" if change > 0 else "down"


def _iso(d: Any) -> str | None:
    if isinstance(d, (datetime, date)):
        return d.isoformat()
    return str(d) if d else None


def lab_value(name: str, loinc: str | None, value: float | None, value_text: str | None, unit: str | None,
              ref_low: float | None, ref_high: float | None, flag: str | None, check: str | None,
              earlier: list[dict]) -> dict:
    from app.clinical.labs import LAB_EDUCATION

    st = "check" if check else status_of(value, ref_low, ref_high, flag)
    pct, far = how_far(st, value, ref_low, ref_high)
    edu = LAB_EDUCATION.get(loinc or "") or {}
    measures = edu.get("measures") or MEASURES.get(loinc or "")
    can_mean = (edu.get("high") if st == "high" else edu.get("low") if st == "low" else None)
    pid, plabel = panel_of(name)
    return {
        "name": name, "loinc": loinc, "value": value, "value_text": value_text or (_f(value) or None),
        "unit": (unit or "").strip() or None, "ref_low": ref_low, "ref_high": ref_high, "status": st,
        "percent_outside": pct, "far": far, "position": None if check else bar_position(value, ref_low, ref_high),
        "measures": measures, "can_mean": can_mean, "panel": pid, "panel_label": plabel,
        "earlier": earlier[-4:], "trend": None if check else trend_of(value, earlier), "check_reason": check,
    }


_ORDER = {"high": 0, "low": 0, "check": 1, "normal": 2, "no_range": 3, "no_value": 4}


def lab_questions(values: list[dict]) -> list[str]:
    """One-tap questions for this report: about the values outside their range first, then general ones."""
    out: list[str] = []
    for v in values:
        if v["status"] in ("high", "low") and len(out) < 4:
            word = "high" if v["status"] == "high" else "low"
            out.append(f"What can make {v['name']} {word}?")
            if v["earlier"] and len(out) < 4:
                out.append(f"How has my {v['name']} changed over time?")
    if any(v["status"] in ("high", "low") for v in values):
        out.append("Which of these should I discuss with my doctor first?")
        out.append("Do I need to repeat any of these tests?")
    else:
        out.append("What do these tests check?")
    if any(v["status"] == "check" for v in values):
        out.append("Why are some values marked to check against the paper?")
    out.append("What questions should I ask my doctor about this report?")
    return list(dict.fromkeys(out))[:6]


def lab_readout(rows: list[Any], history: dict[str, list[Any]], *, when: datetime | None, title: str | None,
                marks: list[str | None]) -> dict:
    """rows: LabResult-like objects of one report; history: earlier rows of the same tests (oldest first);
    marks: the plausibility check for each row (None when it reads as possible)."""
    values = []
    for r, mark in zip(rows, marks):
        earlier = [{"value": h.value, "value_text": h.value_text, "on": _iso(h.observed_at)}
                   for h in history.get(r.test_name, []) if h.value is not None or h.value_text]
        values.append(lab_value(r.test_name, r.loinc_code, r.value, r.value_text, r.unit, r.ref_low, r.ref_high,
                                r.flag, mark, earlier))
    panels: dict[str, dict] = {}
    for v in values:
        p = panels.setdefault(v["panel"], {"id": v["panel"], "label": v["panel_label"], "values": [],
                                           "outside": 0})
        p["values"].append(v)
        p["outside"] += v["status"] in ("high", "low")
    order = [pid for pid, _, _ in PANELS] + [OTHER[0]]
    out_panels = sorted(panels.values(), key=lambda p: (p["outside"] == 0, order.index(p["id"])))
    for p in out_panels:
        p["values"].sort(key=lambda v: _ORDER.get(v["status"], 9))
    outside = [v for v in values if v["status"] in ("high", "low")]
    counts = {"total": len(values), "outside": len(outside), "far": sum(v["far"] for v in outside),
              "check": sum(v["status"] == "check" for v in values),
              "normal": sum(v["status"] == "normal" for v in values),
              "no_range": sum(v["status"] in ("no_range", "no_value") for v in values)}
    if counts["far"]:
        next_step = ("Some values are well outside their usual range. Please show this report to a doctor soon.")
    elif counts["outside"]:
        next_step = "Show the values outside their range to your doctor at your next visit."
    else:
        next_step = "Keep this report for your next visit. A range only says whether a number is usual."
    return {"kind": "lab_report", "title": title or "Lab report", "date": _iso(when), "counts": counts,
            "outside": [v["name"] for v in outside], "panels": out_panels, "next_step": next_step,
            "questions": lab_questions(sorted(values, key=lambda v: _ORDER.get(v["status"], 9)))}


# ------------------------------------------------------------------ prescriptions

def per_day(freq: Any) -> float | None:
    """Doses a day from the parsed frequency ({"per_day": 2, ...} or morning/afternoon/night counts)."""
    if not isinstance(freq, dict):
        return None
    if isinstance(freq.get("per_day"), (int, float)) and freq["per_day"] > 0:
        return float(freq["per_day"])
    n = sum(float(freq.get(k) or 0) for k in ("morning", "afternoon", "evening", "night"))
    return n or None


def _schedule(m: dict) -> str | None:
    f = m.get("frequency")
    label = f.get("label") if isinstance(f, dict) else None
    parts = [label or m.get("frequency_raw") or None, str(m.get("timing") or "").replace("_", " ") or None]
    return ", ".join(p for p in parts if p) or None


def medicine_price(m: dict, view: dict | None, form: str | None) -> dict:
    """The price block for one prescribed medicine, and the course cost where it can be worked out.

    The person's own typed MRP (from the strip) comes first: it is what they actually pay. Course cost is worked out
    only for tablets and capsules with a known schedule and duration, assuming one tablet or capsule a dose; liquids,
    creams and injections get a price per ml, g or vial and no course cost."""
    typed = m.get("printed_price") if isinstance(m.get("printed_price"), dict) else None
    unit_price, basis = None, None
    if typed and typed.get("mrp_inr") and typed.get("pack_size"):
        unit_price, basis = round(float(typed["mrp_inr"]) / float(typed["pack_size"]), 2), "typed"
    elif view and view.get("own") and view["own"].get("per_unit_inr"):
        unit_price, basis = view["own"]["per_unit_inr"], "own"
    elif view and view.get("cap"):
        unit_price, basis = view["cap"]["per_unit_inr"], "cap"
    elif view and view.get("generic") and view["generic"].get("per_unit_inr") and view["generic"].get("same_release"):
        unit_price, basis = view["generic"]["per_unit_inr"], "generic"
    days = m.get("duration_days") if isinstance(m.get("duration_days"), (int, float)) else None
    n = per_day(m.get("frequency"))
    solid = (form or "").upper() in ("TAB", "CAP", "SL_TAB", "VAG_TAB")
    course = pm.course_cost(unit_price, n, int(days)) if solid and days else None
    cheaper = None
    gen = (view or {}).get("generic")
    if gen and gen.get("per_unit_inr") and unit_price and basis != "own" and gen["per_unit_inr"] < unit_price:
        cheaper = {"name": gen["name"], "per_unit_inr": gen["per_unit_inr"],
                   "course_inr": pm.course_cost(gen["per_unit_inr"], n, int(days)) if solid and days else None,
                   "same_release": gen.get("same_release", True)}
    return {"view": view, "typed": typed, "unit_price_inr": unit_price, "basis": basis, "per_day": n,
            "days": days, "course_inr": course, "unit_word": pm.unit_word(form) if form else None,
            "cheaper_generic": cheaper}


def rx_questions(meds: list[dict]) -> list[str]:
    out = []
    for m in meds[:2]:
        out.append(f"What is {m['name']} for?")
    if meds:
        out.append("Can any of these medicines be taken together with my other medicines?")
        out.append("What should I do if I miss a dose?")
    if any(m["price"].get("cheaper_generic") for m in meds):
        out.append("Are the Jan Aushadhi generics the same as my medicines?")
    if any(m["price"]["course_inr"] for m in meds):
        out.append("How much will this prescription cost me?")
    return list(dict.fromkeys(out))[:6]


def rx_readout(parsed: dict, *, when: datetime | None, views: list[tuple[dict | None, str | None, str | None]],
               status: str) -> dict:
    """parsed: the prescription JSON; views[i]: (price view, form, catalogue name) for medicine i."""
    meds = []
    for i, m in enumerate(parsed.get("medications") or []):
        view, form, prod_name = views[i] if i < len(views) else (None, None, None)
        salts = [c for c in (m.get("composition") or []) if isinstance(c, dict) and c.get("generic")]
        meds.append({
            "index": i, "name": " ".join(x for x in (m.get("name"), m.get("strength")) if x) or "Unnamed medicine",
            "matched_as": prod_name, "product_id": m.get("product_id"),
            "salts": [{"generic": c["generic"], "strength": c.get("strength"), "unit": c.get("unit"),
                       "per": c.get("per")} for c in salts],
            "schedule": _schedule(m), "per_day": per_day(m.get("frequency")), "duration_days": m.get("duration_days"),
            "instructions": m.get("instructions"), "form": form, "price": medicine_price(m, view, form),
        })
    priced = [m for m in meds if m["price"]["course_inr"] is not None]
    total = round(sum(m["price"]["course_inr"] for m in priced), 2) if priced else None
    gen_total = None
    if priced and all(m["price"]["cheaper_generic"] and m["price"]["cheaper_generic"]["course_inr"] is not None
                      or m["price"]["basis"] == "own" for m in priced):
        gen_total = round(sum((m["price"]["cheaper_generic"] or {}).get("course_inr") or m["price"]["course_inr"]
                              for m in priced), 2)
    dx = parsed.get("diagnosis")
    alerts = [a.get("text") for a in parsed.get("alerts") or [] if isinstance(a, dict) and a.get("text")]
    return {
        "kind": "prescription", "status": status, "date": parsed.get("date") or _iso(when),
        "doctor": parsed.get("doctor") if isinstance(parsed.get("doctor"), dict) else None,
        "diagnosis": dx if isinstance(dx, list) else ([dx] if dx else []),
        "tests": parsed.get("tests") or [], "advice": parsed.get("advice") or [],
        "follow_up": parsed.get("follow_up"), "alerts": alerts, "medicines": meds,
        "cost": {"course_total_inr": total, "medicines_counted": len(priced), "medicines": len(meds),
                 "generic_total_inr": gen_total,
                 "note": "Worked out at one tablet or capsule a dose, for the days written, at the price shown for "
                         "each medicine. A shop may charge less; it may not charge more than the MRP on the pack."},
        "questions": rx_questions(meds),
        "sources": {"janaushadhi": pm.JA_CREDIT, "nppa": "NPPA ceiling prices under DPCO 2013 (Gazette of India)"},
    }


def rx_price_facts(readout: dict) -> str:
    """Price lines to add to the prescription's fact sheet, so a question about cost is answered from the record."""
    lines = []
    for m in readout["medicines"]:
        p = m["price"]
        if p["unit_price_inr"] is None:
            lines.append(f"- {m['name']}: no official price found; the MRP printed on the strip applies.")
            continue
        src = {"typed": "MRP the person typed from the strip", "own": "Jan Aushadhi MRP",
               "cap": "NPPA ceiling price (the most a shop may charge, GST extra)",
               "generic": "price of the same medicine at Jan Aushadhi"}[p["basis"]]
        line = f"- {m['name']}: Rs {p['unit_price_inr']:g} per {p['unit_word'] or 'unit'} ({src})"
        if p["course_inr"] is not None:
            line += f"; course of {p['days']:g} days at {p['per_day']:g} a day: about Rs {p['course_inr']:g}"
        if p["cheaper_generic"]:
            g = p["cheaper_generic"]
            line += f"; Jan Aushadhi sells {g['name']} at Rs {g['per_unit_inr']:g} per {p['unit_word'] or 'unit'}"
        lines.append(line + ".")
    c = readout["cost"]
    if c["course_total_inr"] is not None:
        lines.append(f"Course total for {c['medicines_counted']} of {c['medicines']} medicines: about "
                     f"Rs {c['course_total_inr']:g}" + (f"; with Jan Aushadhi generics about Rs {c['generic_total_inr']:g}"
                                                         if c["generic_total_inr"] is not None else "") + ".")
    return ("PRICES (government sources; never advise switching without the doctor or pharmacist)\n"
            + "\n".join(lines)) if lines else ""


def key_of(composition: list[dict]) -> str | None:
    """The catalogue key for a prescribed medicine's salts, when every salt has a strength."""
    from app.medicine.cdci import ingredient_key
    from app.medicine.inn import canonical_generic

    items = [c for c in composition or [] if isinstance(c, dict) and c.get("generic")]
    if not items or any(c.get("strength") is None for c in items):
        return None
    return "+".join(sorted(ingredient_key({**c, "generic": canonical_generic(str(c["generic"]))}) for c in items))


# ------------------------------------------------------------------ database

async def build(db: Any, cu: Any, ref: str) -> dict | None:
    """'doc:<id>' (a checked lab report, or a prescription photo) or 'rx:<id>' -> its readout, scoped to the profile.
    A lab report not yet checked against the paper, and a prescription still a draft, give None."""
    from sqlalchemy import select

    from app.clinical.lab_checks import check_rows
    from app.models import Document, LabResult, Prescription

    kind, _, rid = str(ref).partition(":")
    if not rid:
        return None
    if kind == "doc":
        rows = list(await db.scalars(select(LabResult).where(LabResult.user_id == cu.id, LabResult.document_id == rid)
                                     .order_by(LabResult.id)))
        if rows:
            doc = await db.get(Document, rid)
            names = {r.test_name for r in rows}
            hist: dict[str, list[Any]] = {}
            for h in await db.scalars(select(LabResult).where(LabResult.user_id == cu.id,
                                                              LabResult.test_name.in_(names))
                                      .order_by(LabResult.observed_at)):
                if h.document_id != rid and h.observed_at <= rows[0].observed_at:
                    hist.setdefault(h.test_name, []).append(h)
            marks = check_rows([(r.loinc_code, r.value, r.unit) for r in rows])
            title = doc.title if doc and doc.user_id == cu.id else None
            when = (datetime.combine(doc.report_date, datetime.min.time())
                    if doc and doc.user_id == cu.id and doc.report_date else rows[0].observed_at)
            out = lab_readout(rows, hist, when=when, title=title, marks=marks)
            out["ref"] = ref
            return out
        rx = await db.scalar(select(Prescription).where(Prescription.user_id == cu.id, Prescription.document_id == rid))
        if rx is None:
            return None
        return await _rx(db, cu, rx)
    if kind == "rx":
        rx = await db.get(Prescription, rid)
        if rx is None or rx.user_id != cu.id:
            return None
        return await _rx(db, cu, rx)
    return None


async def _rx(db: Any, cu: Any, rx: Any) -> dict:
    from sqlalchemy import select

    from app.medicine import service
    from app.models import Product

    parsed = json.loads(cu.cipher.dec(rx.parsed_enc))
    meds = parsed.get("medications") or []
    idx = await service.PRICES.ensure(db)
    ids = [m.get("product_id") for m in meds if isinstance(m.get("product_id"), str) and m.get("product_id")]
    prods = {p.id: p for p in await db.scalars(select(Product).where(Product.id.in_(ids)))} if ids else {}
    latest = await service.latest_prices(db, list(prods))
    views: list[tuple[dict | None, str | None, str | None]] = []
    for m in meds:
        p = prods.get(m.get("product_id") or "")
        if p is not None:
            views.append((service.price_view(p, latest.get(p.id), idx), p.form, p.name))
            continue
        key = key_of(m.get("composition") or [])
        form = m.get("form") if isinstance(m.get("form"), str) else None
        if key:
            views.append((pm.view(key=key, form=form, release=m.get("release_type"), is_janaushadhi=False,
                                  own_mrp=None, own_per_unit=None, own_pack=None, idx=idx), form, None))
        else:
            views.append((None, form, None))
    out = rx_readout(parsed, when=rx.created_at, views=views, status=rx.status)
    out["ref"] = f"rx:{rx.id}"
    out["id"] = rx.id
    return out
