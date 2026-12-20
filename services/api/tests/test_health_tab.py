"""The Health tab's pure rules (app/clinical/health_tab.py), as the Health concept video shows them."""
from datetime import date

from app.clinical import health_tab as H

TODAY = date(2026, 12, 20)


def test_printed_dates_day_first_and_not_in_future():
    assert H.printed_date("18/12/2026", today=TODAY) == date(2026, 12, 18)
    assert H.printed_date("18-Dec-2026", today=TODAY) == date(2026, 12, 18)
    assert H.printed_date("2026-12-18", today=TODAY) == date(2026, 12, 18)
    assert H.printed_date("Dec 18, 2026", today=TODAY) == date(2026, 12, 18)
    assert H.printed_date("02/01/2027", today=TODAY) is None
    assert H.printed_date("", today=TODAY) is None and H.printed_date("not a date", today=TODAY) is None


def test_lab_name_tidied():
    assert H.clean_lab_name("CITY DIAGNOSTICS PVT. LTD.") == "City Diagnostics"
    assert H.clean_lab_name("  Sunrise Clinic ") == "Sunrise Clinic"
    assert H.clean_lab_name("") is None


def test_tile_words():
    assert H.tile_status("glucose_f", [104, 112, 126], "H") == "high"
    assert H.tile_status("hr", [78, 76], "N") == "normal"
    assert H.tile_status("weight", [73, 72.6, 72.4, 72.5, 72.1, 72], None) == "steady"
    assert H.tile_status("weight", [70, 70.2, 70.1, 73], None) == "up"


def test_change_since_june_is_21_percent():
    assert H.change_since(104, 126) == {"direction": "up", "pct": 21}
    assert H.change_since(100, 100) == {"direction": "same", "pct": 0}


def test_chart_scale_holds_values_and_band():
    s = H.chart_scale([104, 108, 112, 126], 70, 99)
    assert s == {"min": 60.0, "max": 140.0, "step": 20.0}


def test_point_labels_month_then_day():
    assert H.point_label(date(2026, 6, 12), today=TODAY, last=False) == "Jun"
    assert H.point_label(date(2026, 12, 18), today=TODAY, last=True) == "18 Dec"
    assert H.point_label(date(2025, 11, 2), today=TODAY, last=False) == "Nov 25"


def test_readout_groups_and_percent_outside():
    vals = [
        {"test_name": "Fasting glucose", "value": 126, "unit": "mg/dL", "ref_low": 70, "ref_high": 99},
        {"test_name": "HbA1c", "value": 6.4, "unit": "%", "ref_low": 4, "ref_high": 5.6},
        {"test_name": "Total cholesterol", "value": 212, "unit": "mg/dL", "ref_low": None, "ref_high": 200},
        {"test_name": "LDL cholesterol", "value": 138, "unit": "mg/dL", "ref_low": 0, "ref_high": 100},
        {"test_name": "HDL cholesterol", "value": 46, "unit": "mg/dL", "ref_low": 40, "ref_high": 90},
        {"test_name": "Triglycerides", "value": 148, "unit": "mg/dL", "ref_low": None, "ref_high": 150},
        {"test_name": "Haemoglobin", "value": 13.6, "unit": "g/dL", "ref_low": 12, "ref_high": 16},
        {"test_name": "Platelets", "value": 250, "unit": "10³/µL", "ref_low": 150, "ref_high": 410},
        {"test_name": "Creatinine", "value": 0.9, "unit": "mg/dL", "ref_low": 0.6, "ref_high": 1.2},
        {"test_name": "TSH", "value": 2.3, "unit": "mIU/L", "ref_low": 0.4, "ref_high": 4.0},
    ]
    r = H.readout(vals)
    assert (r["count"], r["outside"], r["in_range"]) == (10, 4, 6)
    assert [g["name"] for g in r["groups"]] == ["Blood sugar", "Cholesterol"]
    sugar, chol = r["groups"]
    assert [x["tag"] for x in sugar["rows"]] == ["27% above", "14% above"]
    assert [x["tag"] for x in chol["rows"]] == ["6% above", "38% above", "In range", "In range"]
    assert chol["rows"][1]["range"] == "Normal under 100"     # "0 to 100" reads as "under 100"
    assert sugar["rows"][0]["range"] == "Normal 70 to 99"
    assert [(g["name"], g["count"]) for g in r["all_in_range"]] == [("Blood count", 2), ("Kidney", 1), ("Thyroid", 1)]
    bar = sugar["rows"][0]["bar"]
    assert 0 < bar["lo"] < bar["hi"] < bar["value"] <= 1


def test_low_result_and_no_range():
    row = H.readout_row({"test_name": "HDL cholesterol", "value": 34, "ref_low": 40, "ref_high": 90})
    assert row["out"] == "L" and row["tag"] == "15% below"
    row = H.readout_row({"test_name": "Blood group", "value": None, "value_text": "B+"})
    assert row["out"] is None and row["tag"] is None and row["bar"] is None


def test_panels():
    assert H.panel_of("Fasting Blood Sugar") == "sugar"
    assert H.panel_of("Serum Creatinine") == "kidney"
    assert H.panel_of("SGPT (ALT)") == "liver"
    assert H.panel_of("Haemoglobin") == "blood_count"
    assert H.panel_of("Urine sugar") == "urine"
    assert H.panel_of("Vitamin D (25-OH)") == "vitamins"


def test_paper_rows_say_one_thing_each():
    lab = H.paper_row(kind="lab", doc_title="City Diagnostics", day=date(2026, 12, 18), today=TODAY, values=16, abnormal=4)
    assert (lab["title"], lab["place"], lab["sub"], lab["status"]) == (
        "Lab report", "City Diagnostics", "18 Dec 2026 · 16 results", {"text": "4 outside range", "tone": "warn"})
    unchecked = H.paper_row(kind="lab", doc_title=None, day=date(2026, 12, 18), today=TODAY, values=16, abnormal=4, reviewed=False)
    assert unchecked["status"] == {"text": "Check and save", "tone": "accent"}
    rx = H.paper_row(kind="prescription", doc_title=None, day=date(2026, 12, 2), today=TODAY, medicines=3, doctor="Dr. A. Rao")
    assert (rx["place"], rx["sub"], rx["status"]["text"]) == ("Dr. A. Rao", "2 Dec 2026 · 3 medicines", "3 medicines")
    scan = H.paper_row(kind="scan", doc_title="Sunrise Clinic", day=date(2026, 7, 3), today=TODAY,
                       scan={"modality": "chest_xray", "none_found": True, "findings": 0})
    assert (scan["title"], scan["status"]["text"]) == ("Chest X-ray", "Read by AI. Show a doctor")
    assert H.paper_kind("lab_report", True) == "prescription" and H.paper_kind("xray", False) == "scan"


def test_how_to_take_in_words():
    assert H.when_words({"morning": 1, "afternoon": 0, "night": 1}, "after_food") == "After breakfast and dinner"
    assert H.when_words({"morning": 1, "afternoon": 0, "night": 0}, None) == "Every morning"
    assert H.when_words({"morning": 1, "afternoon": 0, "night": 0}, "before_food") == "Before breakfast"
    assert H.when_words({"morning": 1, "afternoon": 0, "night": 1}, None) == "Twice a day"
    assert H.when_words({"morning": 1, "afternoon": 1, "night": 1}, None) == "Three times a day"
    assert H.when_words({"morning": 0, "afternoon": 0, "night": 1}, "bedtime") == "At bedtime"


def test_visit_sheet_html_has_the_sections():
    s = {"patient": {"name": "Asha", "age": 52}, "medicines": [{"name": "Metformin 500 mg", "how": "After breakfast and dinner",
                                                                 "from": {"doctor": "Dr. A. Rao"}}],
         "readings": [{"label": "Fasting sugar", "unit": "mg/dL", "latest": {"value": 126, "at": "2026-12-18", "status": "H"}}],
         "worsening": [{"label": "Fasting sugar", "unit": "mg/dL", "points": [{"value": 104}, {"value": 112}, {"value": 126}]}],
         "allergies": ["Penicillin"], "conditions": ["High blood pressure"], "my_questions": [], "questions_to_ask": ["Q?"],
         "note": "Not a medical document."}
    html = H.visit_sheet_html(s, today=TODAY)
    for part in ("Medicines now", "Metformin 500 mg", "Latest numbers", "Getting worse", "104 → 112 → 126",
                 "Penicillin allergy", "High blood pressure", "Questions to ask", "Asha, 52 years"):
        assert part in html
    assert "<script" not in H.visit_sheet_html({"allergies": ["<script>x</script>"]}, today=TODAY)


# ---------------------------------------------------------------- through the API
async def _labs(guest, rows: list[tuple], day: str, title: str = "City Diagnostics", save: bool = True) -> str:
    """A lab report document with values, saved (as checked) or waiting to be checked."""
    from datetime import date as _d, datetime as _dt

    from app.db import SessionLocal
    from app.models import Document, LabResult
    from tests.conftest import current_user_for

    cu = await current_user_for(guest)
    vals = [{"test_name": n, "loinc_code": l, "value": v, "value_text": f"{v:g}", "unit": u, "ref_low": lo, "ref_high": hi}
            for n, l, v, u, lo, hi in rows]
    async with SessionLocal() as db:
        d = Document(user_id=cu.id, kind="lab_report", object_key=f"{cu.id}/x", sha256="0" * 64, mime="image/jpeg",
                     title=title, report_date=_d.fromisoformat(day), extracted=vals, reviewed_at=_dt.now() if save else None)
        db.add(d)
        await db.flush()
        if save:
            for v in vals:
                hi, lo = v["ref_high"], v["ref_low"]
                flag = "H" if hi is not None and v["value"] > hi else "L" if lo is not None and v["value"] < lo else "N"
                db.add(LabResult(user_id=cu.id, document_id=d.id, test_name=v["test_name"], loinc_code=v["loinc_code"], value=v["value"],
                                 value_text=v["value_text"], unit=v["unit"], ref_low=lo, ref_high=hi, flag=flag,
                                 observed_at=_dt.fromisoformat(day)))
        await db.commit()
        return d.id


async def test_daily_numbers_papers_readout_and_visit(client, guest):
    g = ("Fasting glucose", "1558-6")
    await _labs(guest, [(*g, 104, "mg/dL", 70, 99)], "2026-06-12")
    await _labs(guest, [(*g, 112, "mg/dL", 70, 99)], "2026-09-14")
    dec = await _labs(guest, [(*g, 126, "mg/dL", 70, 99), ("LDL cholesterol", "13457-7", 138, "mg/dL", None, 100),
                              ("Creatinine", "2160-0", 0.9, "mg/dL", 0.6, 1.2)], "2026-12-18", save=False)
    await client.post("/me/checkins", json={"mood": "okay"}, headers=guest)

    d = (await client.get("/me/health/daily", headers=guest)).json()
    assert d["checkin"]["mood"] == "okay" and d["checkin"]["at"] and len(d["checkin"]["week"]) == 7
    assert [t["key"] for t in d["tiles"]] == ["bp", "glucose_f", "weight", "hr"]
    sugar = d["tiles"][1]
    assert sugar["value"] == "112" and sugar["status"] == "high" and not d["tiles"][0]["has"]   # the December report isn't saved yet
    assert d["flags"] == []

    papers = (await client.get("/me/health/papers", headers=guest)).json()
    assert [p["status"]["text"] for p in papers] == ["Check and save", "1 outside range", "1 outside range"]
    assert papers[0]["title"] == "Lab report" and papers[0]["place"] == "City Diagnostics" and papers[0]["sub"] == "18 Dec 2026 · 3 results"

    r = (await client.get(f"/me/health/readout/{dec}", headers=guest)).json()
    assert (r["count"], r["outside"], r["saved"]) == (3, 2, False)
    assert [gr["name"] for gr in r["groups"]] == ["Blood sugar", "Cholesterol"] and r["all_in_range"][0]["name"] == "Kidney"
    ok = await client.post(f"/reports/{dec}/confirm", headers=guest,
                           json={"results": r["values"], "report_date": r["day"], "title": r["place"]})
    assert ok.status_code == 200

    d = (await client.get("/me/health/daily", headers=guest)).json()
    assert d["tiles"][1]["value"] == "126"
    f = d["flags"][0]
    from app.clock import local_today
    want = [H.point_label(date.fromisoformat(x), today=local_today(), last=i == 2) for i, x in enumerate(("2026-06-12", "2026-09-14", "2026-12-18"))]
    assert f["measure"] == "glucose_f" and [p["label"] for p in f["points"]] == want

    n = (await client.get("/me/health/numbers/glucose_f", headers=guest)).json()
    assert n["change"]["direction"] == "up" and n["change"]["pct"] == 21 and n["range"]["text"] == "Normal 70 to 99"
    assert [p["report"] for p in n["points"]] == [True, True, True] and not n["in_visit"]
    assert (await client.post("/me/health/numbers/glucose_f/visit", headers=guest)).json()["in_visit"]
    assert (await client.post("/me/health/numbers/glucose_f/visit", headers=guest)).json()["in_visit"]   # still one question
    qs = (await client.get("/me/visit-questions", headers=guest)).json()
    assert len([q for q in qs if "fasting sugar" in (q.get("text") or "").lower()]) == 1
    assert (await client.get("/me/health/numbers/glucose_f", headers=guest)).json()["in_visit"]
    rem = (await client.post("/me/health/numbers/glucose_f/remind", json={"days": 7}, headers=guest)).json()
    assert rem["text"] == "Check my fasting sugar again"

    v = (await client.get("/me/visit-summary", headers=guest)).json()
    assert v["worsening"][0]["label"] == "Fasting sugar"
    pdf = await client.get("/me/visit-sheet/export", headers=guest)
    assert pdf.status_code == 200 and pdf.content[:4] == b"%PDF"
    assert (await client.get("/me/health/numbers/nope", headers=guest)).status_code == 404
