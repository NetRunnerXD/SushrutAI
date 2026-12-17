"""Medicine prices from government lists (Jan Aushadhi MRPs, NPPA ceiling prices) and the readout of a checked lab
report or prescription. No database: the price index and the readouts are pure functions."""
import json
from datetime import UTC, datetime
from pathlib import Path
from types import SimpleNamespace

from app.clinical import readout as ro
from app.medicine import nppa, prices
from app.medicine.inn import canonical_generic
from app.medicine.parse import parse_composition, parse_pack

CAT = Path(__file__).resolve().parents[1] / "catalogue"


# ---------------------------------------------------------------- NPPA ceiling prices
def test_every_row_of_both_notifications_is_kept():
    rows = nppa.read_csv(CAT / "nppa" / "ceiling_prices.csv")
    notes = json.loads((CAT / "nppa" / "notifications.json").read_text())
    for n in notes:
        got = [r for r in rows if r.list_name == n["list_name"]]
        assert len(got) == n["rows"]
        assert sorted(r.sl for r in got) == list(range(1, n["rows"] + 1))
    assert sum(r.usable for r in rows) >= 800
    # a row that cannot be priced per salt keeps its reason
    assert all(r.reason for r in rows if not r.usable)


def test_rows_read_as_printed():
    rows = {(r.list_name, r.sl): r for r in nppa.read_csv(CAT / "nppa" / "ceiling_prices.csv")}
    ator = rows[("NLEM 2022", 75)]
    assert (ator.medicine, ator.dose, ator.unit, ator.ceiling_inr) == ("Atorvastatin", "Tablet 10mg", "1 Tablet", 5.09)
    assert (ator.composition_key, ator.form, ator.releases) == ("atorvastatin:10mg", "TAB", "IR")
    coamox = rows[("NLEM 2022", 50)]
    assert coamox.composition_key == "amoxicillin:500mg+clavulanic acid:125mg"
    # a name split over two lines and a salt label that ran into the dose column are put back together
    assert rows[("NLEM 2022", 366)].composition_key == "human chorionic gonadotropin:5000iu"
    assert rows[("NLEM 2022", 439)].composition_key == "carbidopa:25mg+levodopa:250mg"
    # "5-aminosalicylic acid" is mesalazine, as CDCI names it
    assert rows[("NLEM 2022", 4)].composition_key == "mesalazine:400mg"
    # co-trimoxazole: the salts inside the brackets
    assert rows[("NLEM 2022", 217)].composition_key == "sulfamethoxazole:800mg+trimethoprim:160mg"
    # a vaccine-like "as licensed" row is not matched to a salt
    assert rows[("NLEM 2022", 60)].usable == 0


def test_ceiling_matches_form_and_release():
    assert nppa.form_matches("LIQUID", "SYP") and nppa.form_matches("TAB", "TAB")
    assert not nppa.form_matches("TAB", "CAP")
    assert nppa.release_matches("DR/DT/EFF", "DT") and not nppa.release_matches("IR", "SR")


def test_us_and_old_indian_names_meet_the_catalogue_names():
    for a, b in [("acyclovir", "aciclovir"), ("dicyclomine", "dicycloverine"), ("chlorthalidone", "chlortalidone"),
                 ("methylcobalamin", "mecobalamin"), ("serratiopeptidase", "serrapeptase"),
                 ("dapagliflozin propanediol", "dapagliflozin"), ("thyroxine", "levothyroxine")]:
        assert canonical_generic(a) == b


# ---------------------------------------------------------------- the price index
def _idx() -> prices.PriceIndex:
    idx = prices.PriceIndex(ja_date="2026-11-16", caps_date="2026-04-01")
    for r in nppa.read_csv(CAT / "nppa" / "ceiling_prices.csv"):
        idx.add_cap(r)
    for name, mrp, size, code in [("Atorvastatin Tablets IP 10 mg", 9.0, "10's", "A1"),
                                  ("Pantoprazole Gastro Resistant Tablets IP 40 mg", 8.5, "10's", "P1")]:
        c = parse_composition(name)
        pack, unit = parse_pack(size)
        idx.add_ja(c.key, prices.JaItem(code, name, c.form, c.release, mrp, pack, unit, round(mrp / pack, 2)))
    return idx


def test_a_brand_gets_the_legal_cap_and_the_jan_aushadhi_price():
    v = prices.view(key="atorvastatin:10mg", form="TAB", release="IR", is_janaushadhi=False, own_mrp=None,
                    own_per_unit=None, own_pack=None, idx=_idx())
    assert v["status"] == "cap" and v["cap"]["per_unit_inr"] == 5.09
    assert v["cap"]["so_number"] == "S.O. 1575(E)" and v["cap"]["gst_note"]
    assert v["generic"]["per_unit_inr"] == 0.9 and v["generic"]["same_release"] is True
    assert v["headline_inr"] == 5.09 and v["how_to_check"] is None


def test_other_release_jan_aushadhi_match_is_named_not_hidden():
    # a pantoprazole tablet the catalogue lists as plain: Jan Aushadhi sells the gastro-resistant one
    v = prices.view(key="pantoprazole:40mg", form="TAB", release="IR", is_janaushadhi=False, own_mrp=None,
                    own_per_unit=None, own_pack=None, idx=_idx())
    assert v["status"] == "generic" and v["generic"]["same_release"] is False
    assert "Gastro Resistant" in v["generic"]["name"]


def test_no_official_price_says_how_to_check():
    v = prices.view(key="alprazolam:250mcg", form="TAB", release="IR", is_janaushadhi=False, own_mrp=None,
                    own_per_unit=None, own_pack=None, idx=_idx())
    assert v["status"] == "none" and v["headline_inr"] is None
    assert "printed on the strip" in v["how_to_check"]["text"]


def test_coverage_counts_every_medicine_once():
    idx = _idx()
    c = prices.coverage([("atorvastatin:10mg", "TAB", "IR", False, False),
                         ("pantoprazole:40mg", "TAB", "IR", False, False),
                         ("pantoprazole:40mg", "TAB", "DR", True, True),
                         ("alprazolam:250mcg", "TAB", "IR", False, False)], idx)
    assert c == {"own": 1, "cap": 1, "generic": 0, "generic_other_release": 1, "none": 1, "total": 4, "priced": 3}


def test_course_cost():
    assert prices.course_cost(5.09, 1, 30) == 152.7
    assert prices.course_cost(None, 1, 30) is None


def test_jan_aushadhi_snapshot_reads():
    from app.pipelines.drugs import JA_SNAPSHOT, _observed_on, read_janaushadhi
    rows = read_janaushadhi(JA_SNAPSHOT)
    assert len(rows) == 2453 and all(r["generic_name"] and r["mrp"] for r in rows)
    assert _observed_on(JA_SNAPSHOT).isoformat() == "2026-11-16"


# ---------------------------------------------------------------- lab report readout
def _lab(name, loinc, value, unit, lo, hi, at="2026-12-01"):
    return SimpleNamespace(test_name=name, loinc_code=loinc, value=value, value_text=None, unit=unit, ref_low=lo,
                           ref_high=hi, flag=None, observed_at=datetime.fromisoformat(at))


def test_lab_readout_puts_values_outside_first_and_explains_them():
    rows = [_lab("Haemoglobin", "718-7", 13.5, "g/dL", 13, 17), _lab("HbA1c", "4548-4", 7.4, "%", 4.0, 5.6),
            _lab("Serum creatinine", "2160-0", 3.0, "mg/dL", 0.7, 1.3), _lab("Odd test", None, 5, "u", None, None)]
    hist = {"HbA1c": [_lab("HbA1c", "4548-4", 6.9, "%", 4.0, 5.6, "2026-06-01")]}
    out = ro.lab_readout(rows, hist, when=datetime(2026, 12, 1, tzinfo=UTC), title="Annual check", marks=[None] * 4)
    assert out["counts"] == {"total": 4, "outside": 2, "far": 1, "check": 0, "normal": 1, "no_range": 1}
    assert [p["id"] for p in out["panels"]][:2] == ["sugar", "kidney"]   # panels with values outside first
    a1c = out["panels"][0]["values"][0]
    assert a1c["status"] == "high" and a1c["percent_outside"] == 32 and a1c["trend"] == "up"
    assert a1c["measures"] and a1c["earlier"][0]["value"] == 6.9
    kidney = out["panels"][1]["values"][0]
    assert kidney["far"] is True and "soon" in out["next_step"]
    assert 0 <= a1c["position"] <= 1 and kidney["position"] == 1.0
    assert any("HbA1c" in q for q in out["questions"])


def test_a_reading_to_check_is_not_explained():
    out = ro.lab_readout([_lab("Haemoglobin", "718-7", 135, "g/dL", 13, 17)], {}, when=None, title=None,
                         marks=["Haemoglobin of 135 g/dL is not possible"])
    v = out["panels"][0]["values"][0]
    assert v["status"] == "check" and v["position"] is None and v["can_mean"] is None
    assert out["counts"]["check"] == 1 and out["counts"]["outside"] == 0


def test_measures_cover_the_common_tests():
    from app.clinical.labs import LAB_EDUCATION, LOINC
    covered = set(LAB_EDUCATION) | set(ro.MEASURES)
    missing = [code for _, code, _ in LOINC if code not in covered]
    assert len(missing) <= 3, missing


# ---------------------------------------------------------------- prescription readout
def test_prescription_readout_prices_each_medicine_and_the_course():
    idx = _idx()
    parsed = {"date": "2026-12-10", "diagnosis": ["dyslipidaemia"], "medications": [
        {"name": "Atorva", "strength": "10 mg", "frequency": {"per_day": 1, "label": "once a day"},
         "timing": "after_food", "duration_days": 30,
         "composition": [{"generic": "atorvastatin", "strength": 10, "unit": "mg"}]},
        {"name": "Calm", "strength": "0.25 mg", "frequency": {"per_day": 1, "label": "at bedtime"},
         "duration_days": 10, "composition": [{"generic": "alprazolam", "strength": 250, "unit": "mcg"}],
         "printed_price": {"mrp_inr": 30.0, "pack_size": 10}},
        {"name": "Unknown syrup", "frequency_raw": "2 tsp tds"}]}
    views = []
    for m in parsed["medications"]:
        key = ro.key_of(m.get("composition") or [])
        views.append((prices.view(key=key, form="TAB", release="IR", is_janaushadhi=False, own_mrp=None,
                                  own_per_unit=None, own_pack=None, idx=idx) if key else None,
                      "TAB" if key else None, None))
    out = ro.rx_readout(parsed, when=None, views=views, status="confirmed")
    a, b, c = out["medicines"]
    assert a["price"]["basis"] == "cap" and a["price"]["course_inr"] == 152.7
    assert a["price"]["cheaper_generic"]["course_inr"] == 27.0
    assert b["price"]["basis"] == "typed" and b["price"]["course_inr"] == 30.0
    assert c["price"]["unit_price_inr"] is None and c["schedule"] == "2 tsp tds"
    assert out["cost"]["course_total_inr"] == 182.7 and out["cost"]["medicines_counted"] == 2
    facts = ro.rx_price_facts(out)
    assert "NPPA ceiling price" in facts and "no official price" in facts
    assert any("cost" in q for q in out["questions"])


def test_bundled_lists_price_without_a_database():
    """A fresh install reads the official lists saved in catalogue/, so prices show before anything is loaded."""
    from pathlib import Path

    from app.medicine import prices as pm

    idx = pm.PriceIndex()
    pm.load_bundled(idx, Path(__file__).resolve().parents[1] / "catalogue", caps=True, ja=True,
                    salts_fn=lambda c: " + ".join(x["generic"] for x in c))
    caps = sum(len(v) for v in idx.caps.values())
    ja = sum(len(v) for v in idx.ja.values())
    assert caps > 800 and ja > 2000
    assert idx.caps_date == "2026-04-01" and idx.ja_date == "2026-11-16"
    assert all(j.id is None and j.mrp > 0 and j.salts for js in idx.ja.values() for j in js)
    # paracetamol 500 mg tablets have both a ceiling price and a Jan Aushadhi generic
    v = pm.view(key="paracetamol:500mg", form="TAB", release="IR", is_janaushadhi=False, own_mrp=None,
                own_per_unit=None, own_pack=None, idx=idx)
    assert v["cap"] and v["generic"] and v["generic"]["id"] is None and v["status"] == "cap"


async def test_price_list_works_on_an_empty_database(client):
    """With nothing loaded, the price list still shows every Jan Aushadhi generic and every ceiling price."""
    from app.medicine import service
    service.PRICES.loaded = False
    r = await client.get("/medicines/prices", params={"q": "paracetamol 500"})
    assert r.status_code == 200
    body = r.json()
    assert body["total"] >= 1 and body["items"][0]["mrp_inr"] > 0 and body["source"]["as_of"] == "2026-11-16"
    r = await client.get("/medicines/prices", params={"kind": "caps", "q": "paracetamol"})
    assert r.status_code == 200 and r.json()["total"] >= 1
    assert service.PRICES.sources == {"caps": "bundled", "ja": "bundled"}
