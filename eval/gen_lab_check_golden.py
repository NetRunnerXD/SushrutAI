"""Writes apps/android/domain/clinical/src/test/resources/golden/lab_checks.jsonl from the server's lab checks.

    cd services/api && python ../../eval/gen_lab_check_golden.py > ../../apps/android/domain/clinical/src/test/resources/golden/lab_checks.jsonl
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "services" / "api"))
from app.clinical.labs import loinc_for  # noqa: E402
from app.clinical.lab_checks import check_rows, VERSION  # noqa: E402


def R(name, value, unit=""):
    return {"name": name, "value": value, "unit": unit}


CBC = [R("Haemoglobin", 11.2, "g/dL"), R("PCV", 34, "%"), R("RBC count", 4.1, "mill/cumm"), R("MCV", 82.9, "fL"),
       R("MCH", 27.3, "pg"), R("MCHC", 32.9, "g/dL"), R("Total WBC count", 7800, "/cumm"), R("Neutrophils", 60, "%"),
       R("Lymphocytes", 30, "%"), R("Eosinophils", 3, "%"), R("Monocytes", 6, "%"), R("Basophils", 1, "%"),
       R("Platelet count", 2.5, "lakhs/cumm")]


def swap(rows, name, **kw):
    return [dict(r, **kw) if r["name"] == name else r for r in rows]


cases = [
 ("a normal blood count passes", CBC),
 ("haemoglobin read as 112 fits g/L, not the g/dL printed", swap(CBC, "Haemoglobin", value=112)),
 ("haemoglobin 1.12 is impossible in any unit", swap(CBC, "Haemoglobin", value=1.12)),
 ("MCHC that does not agree with Hb and PCV", swap(CBC, "MCHC", value=38.9)),
 ("MCV that does not agree with PCV and RBC", swap(CBC, "MCV", value=92.9)),
 ("differential adding to 90", swap(CBC, "Neutrophils", value=50)),
 ("differential with one decimal misread adds to 154", swap(CBC, "Monocytes", value=60)),
 ("differential with only three parts is not summed", [R("Neutrophils", 50, "%"), R("Lymphocytes", 20, "%"), R("Eosinophils", 3, "%")]),
 ("absolute counts named like percentages are left alone", [R("Neutrophils", 4600, "/cumm"), R("Lymphocytes", 30, "%")]),
 ("WBC in thousands or per microlitre both pass", [R("WBC", 7.8, "10^3/uL"), R("Total leucocyte count", 7800, "cells/cumm")]),
 ("WBC eight million is impossible", [R("WBC", 7800000, "/cumm")]),
 ("glucose in mmol/L with mg/dL printed", [R("Random blood sugar", 5.4, "mg/dL")]),
 ("glucose in mmol/L printed as mmol/L passes", [R("Random blood sugar", 5.4, "mmol/L")]),
 ("glucose with no unit uses any scale", [R("Random blood sugar", 5.4, ""), R("Fasting blood sugar", 98, "")]),
 ("creatinine in micromol with mg/dL printed", [R("Serum creatinine", 88, "mg/dL")]),
 ("creatinine 1.1 mg/dL passes", [R("Serum creatinine", 1.1, "mg / dL")]),
 ("sodium 14 is a dropped digit", [R("Sodium", 14, "mmol/L")]),
 ("potassium in mEq/L passes", [R("Potassium", 4.2, "mEq/L")]),
 ("potassium 42 is impossible", [R("Potassium", 42, "mEq/L")]),
 ("HbA1c in mmol/mol printed as %", [R("HbA1c", 53, "%")]),
 ("HbA1c in mmol/mol passes", [R("HbA1c", 53, "mmol/mol")]),
 ("haemoglobin gm% is g/dL", [R("Hb", 13.1, "gm%")]),
 ("an unknown unit is not judged", [R("Haemoglobin", 131, "mmol/xyz")]),
 ("a test with no check passes", [R("Ferritin", 99999, "ng/mL")]),
 ("a word result is not judged", [R("Haemoglobin", None, "g/dL")]),
 ("cholesterol in mmol/L passes", [R("Total cholesterol", 5.2, "mmol/L")]),
 ("triglycerides of 150 mmol/L is a wrong unit", [R("Triglycerides", 150, "mmol/L")]),
 ("vitamin D in nmol/L with ng/mL printed", [R("Vitamin D 25-OH", 500, "ng/mL")]),
 ("TSH 0.01 passes", [R("TSH", 0.01, "uIU/mL")]),
 ("bilirubin in micromol passes", [R("Total bilirubin", 17, "umol/L")]),
 ("albumin in g/L with g/dL printed", [R("Albumin", 42, "g/dL")]),
 ("calcium 9.4 mg/dL passes", [R("Calcium", 9.4, "mg/dl")]),
]
print(json.dumps({"_comment": f"Lab value plausibility checks ({VERSION}); expected checks come from services/api/app/clinical/lab_checks.py. Regenerate with eval/gen_lab_check_golden.py."}))
for note, rows in cases:
    codes = [loinc_for(r["name"])[0] for r in rows]
    got = check_rows([(c, r["value"], r["unit"]) for c, r in zip(codes, rows)])
    print(json.dumps({"note": note, "rows": rows, "codes": codes, "checks": got}, ensure_ascii=False))
