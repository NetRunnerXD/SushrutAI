"""Three-band medicine matcher (app/medicine/matcher.py).

The golden files are shared with the Android port (apps/android/domain/clinical/src/test/resources/golden), so the
phone and the server give the same answer for the same handwriting."""
import json
from pathlib import Path

import pytest

from app.medicine import matcher as mm
from app.pipelines.drugs import ingest_janaushadhi
from tests.conftest import JA_ROWS

GOLDEN = Path(__file__).resolve().parents[3] / "apps/android/domain/clinical/src/test/resources/golden"


@pytest.fixture(scope="module")
def index() -> mm.MedicineIndex:
    return mm.MedicineIndex(mm.entries_from_tsv((GOLDEN / "med_catalogue.tsv").read_text(encoding="utf-8")))


def _cases() -> list[dict]:
    rows = [json.loads(x) for x in (GOLDEN / "med_match.jsonl").read_text(encoding="utf-8").splitlines() if x.strip()]
    return [r for r in rows if "written" in r]


@pytest.mark.parametrize("case", _cases(), ids=lambda c: f"{c['written']} {c['strength']}".strip())
def test_golden_cases(index, case):
    r = index.match(case["written"], case["strength"], case["form"])
    assert r.band == case["band"], r.reason
    assert [c.entry.id for c in r.candidates] == case["ids"]


def test_split_name_reads_prescription_shorthand():
    p = mm.split_name("Tab. Pan-D 40 mg")
    assert (p.core, p.suffix, p.strengths, p.form) == ("pan", ("d",), (40.0,), "TAB")
    assert mm.split_name("Augmentin 500/125").strengths == (500.0, 125.0)
    assert mm.split_name("Thyronorm 50 mcg").strengths == (0.05,)
    assert mm.split_name("Uprise D3 60K").strengths == (60000.0,)
    assert mm.split_name("Dolo 65O").strengths == (650.0,)
    # catalogue names spell the release type out; it is the suffix a prescription writes
    assert mm.split_name("Metformin Hydrochloride Sustained Release Tablets IP 500 mg").suffix == ("sr",)


def test_handwriting_lookalikes_score_close():
    assert mm.name_similarity("amiodipine", "amlodipine") > 0.9
    assert mm.name_similarity("augmentm", "augmentin") > 0.85
    assert mm.name_similarity("rantac", "zantac") < mm.name_similarity("rantac", "rantac")


def test_never_links_a_different_suffix_or_strength(index):
    assert index.match("Rantac D").accepted is None            # catalogue has only Rantac 150
    assert index.match("Ondem MD").accepted is None
    r = index.match("Paracetamol", "1000 mg")                  # not made in 1000 mg in the fixture
    assert r.band != "accept"


def test_unknown_names_are_kept_as_written(index):
    r = index.match("Xyzzyplex 20")
    assert r.band == "unknown" and r.candidates == [] and r.as_written == "Xyzzyplex 20"


def test_second_reading_rescues_a_misread(index):
    assert index.match(["Zxlfi 200"]).band != "accept"
    r = index.match(["Zxlfi 200", "Zifi 200"])
    assert r.band == "accept" and r.accepted.entry.name == "Zifi 200"


def test_result_dict_shape(index):
    d = index.match("Dolo 650").as_dict()
    assert d["band"] == "accept" and d["accepted"]["name"] == "Dolo 650" and d["matcher"] == mm.VERSION
    assert {"id", "name", "score", "generics", "strengths", "form", "why"} <= set(d["candidates"][0])


async def test_match_endpoint_and_index(client, tmpdir_path):
    p = tmpdir_path / "ja_match.json"
    p.write_text(json.dumps({"responseBody": {"newProductResponsesList": JA_ROWS}}), encoding="utf-8")
    await ingest_janaushadhi(p)
    from app.medicine.service import INDEX
    INDEX.loaded = False
    r = (await client.post("/medicines/match", json={"name": "Pregabalin", "strength": "75 mg", "form": "cap"})).json()
    assert r["band"] == "accept" and r["accepted"]["name"] == "Pregabalin Capsules IP 75 mg"
    assert r["accepted"]["is_janaushadhi"] is True
    r = (await client.post("/medicines/match", json={"name": "Etorlcoxib", "strength": "90 mg"})).json()
    assert r["band"] != "accept"                                # only 120 mg is listed
    r = (await client.post("/medicines/match", json={"name": "Qwertozol"})).json()
    assert r["band"] == "unknown"
    tsv = (await client.get("/medicines/match-index")).text
    entries = mm.entries_from_tsv(tsv)
    assert any(e.name == "Pregabalin Capsules IP 75 mg" and e.strengths == (75.0,) for e in entries)


async def test_prescription_lines_only_link_on_accept(client, tmpdir_path):
    from app.ocr.pipeline import resolve_medicine
    from app.db import SessionLocal
    p = tmpdir_path / "ja_rx.json"
    p.write_text(json.dumps({"responseBody": {"newProductResponsesList": JA_ROWS}}), encoding="utf-8")
    await ingest_janaushadhi(p)
    from app.medicine.service import INDEX
    INDEX.loaded = False
    async with SessionLocal() as db:
        ok = await resolve_medicine(db, "Pregabalin", "75 mg", "CAP")
        assert ok["match_band"] == "accept" and ok["product_id"] and ok["composition"][0]["generic"] == "pregabalin"
        unsure = await resolve_medicine(db, "Ibuprofen", "200 mg", "TAB")  # only 400 mg is listed
        assert unsure["match_band"] == "confirm" and unsure["product_id"] is None and unsure["candidates"]
