"""Lab value plausibility checks: misread values are marked for a second look, real values pass. The cases are shared
with the phone (apps/android/domain/clinical/src/test/resources/golden/lab_checks.jsonl)."""
import json
from pathlib import Path

import pytest

from app.clinical.lab_checks import check_rows, norm_unit
from app.clinical.labs import loinc_for, parse_lab_report, parse_lab_rows

GOLDEN = Path(__file__).resolve().parents[3] / "apps/android/domain/clinical/src/test/resources/golden/lab_checks.jsonl"
CASES = [c for c in (json.loads(x) for x in GOLDEN.read_text(encoding="utf-8").splitlines() if x.strip()) if "rows" in c]


@pytest.mark.parametrize("case", CASES, ids=[c["note"] for c in CASES])
def test_golden(case):
    rows = [(loinc_for(r["name"])[0], r["value"], r["unit"]) for r in case["rows"]]
    assert check_rows(rows) == case["checks"]


def test_units_read_the_way_reports_print_them():
    assert norm_unit("gm/dL") == "g/dl"
    assert norm_unit("gm%") == "g/dl"
    assert norm_unit("µmol/L") == "umol/l"
    assert norm_unit("mg %") == "mg/dl"
    assert norm_unit("mEq/Litre") == "meq/l"


def test_checks_reach_both_readers():
    rows = parse_lab_rows([{"name": "Sodium", "result": "14", "unit": "mmol/L", "reference_range": "135-145"},
                           {"name": "Potassium", "result": "4.1", "unit": "mmol/L", "reference_range": "3.5-5.1"}])
    assert [r.check for r in rows] == ["implausible", None]
    assert rows[0].as_dict()["check"] == "implausible"
    lines = parse_lab_report("Serum Creatinine 88 mg/dL 0.7-1.3\nHaemoglobin 13.2 g/dL 13-17")
    assert [r.check for r in lines] == ["unit", None]
