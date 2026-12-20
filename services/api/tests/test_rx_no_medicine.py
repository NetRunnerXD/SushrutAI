"""A page with tests but no medicines must not become a medicine called "none"."""
import pytest

from app.ocr.transcript import from_structured, parse_transcript


@pytest.mark.parametrize("word", ["none", "None", "nil", "N/A", "Not mentioned", "No medicines written"])
def test_structured_read_drops_a_no_medicine_row(word):
    r = from_structured({"medicines": [{"as_written": word, "name": word}], "tests": ["CBC", "CRP"]})
    assert r["medicines"] == [] and r["tests"] == ["CBC", "CRP"]


def test_transcript_drops_a_no_medicine_line():
    assert parse_transcript("MED: none\nTESTS: CBC, CRP")["medicines"] == []


def test_real_names_that_start_alike_are_kept():
    names = ["Nilstat", "Nonecia", "Nicardia"]
    r = from_structured({"medicines": [{"as_written": f"Tab {n} 1 OD", "name": n} for n in names]})
    assert [m["name"] for m in r["medicines"]] == names
