"""Medicine details and medicines-together checks, read from (mocked) US FDA labels."""
from __future__ import annotations

import re

import httpx
import pytest
import respx

from app.medicine import monograph

URL = monograph.URL


def _label(name, route, kind="HUMAN PRESCRIPTION DRUG", epc=None, set_id=None, **sections):
    return {"set_id": set_id or re.sub(r"\W+", "-", f"{name}-{route}").lower(), "effective_time": "20250101",
            "openfda": {"generic_name": [name], "route": [route], "product_type": [kind],
                        **({"pharm_class_epc": epc} if epc else {})},
            **{k: [v] for k, v in sections.items()}}


LABELS = [
    _label("PANTOPRAZOLE SODIUM", "INTRAVENOUS", indications_and_usage="Pantoprazole for injection is indicated for "
           "GERD in adults.", dosage_and_administration="Infuse over 15 minutes."),
    _label("PANTOPRAZOLE SODIUM", "ORAL", epc=["Proton Pump Inhibitor [EPC]"],
           indications_and_usage="1 INDICATIONS AND USAGE Pantoprazole is a proton pump inhibitor (PPI) indicated for "
                                 "the short-term treatment of erosive esophagitis associated with GERD. ( 1.1 )",
           dosage_and_administration="2 DOSAGE AND ADMINISTRATION Take 40 mg once daily. ( 2.1 ) Swallow the tablets "
                                     "whole, with or without food. Do not split, crush, or chew the tablets. Take "
                                     "the tablet in the morning before breakfast.",
           adverse_reactions="6 ADVERSE REACTIONS Most common adverse reactions (>2%) are: headache, diarrhea, "
                             "nausea, abdominal pain, vomiting, flatulence, dizziness, and arthralgia. ( 6.1 )",
           contraindications="4 CONTRAINDICATIONS Patients receiving rilpivirine-containing products. ( 4 )",
           drug_interactions="7 DRUG INTERACTIONS Warfarin: Increased INR and prothrombin time in patients receiving "
                             "PPIs and warfarin concomitantly. Monitor INR."),
    _label("WARFARIN SODIUM", "ORAL",
           description="Warfarin sodium tablets contain warfarin sodium, an anticoagulant that acts by inhibiting "
                       "vitamin K-dependent coagulation factors.",
           boxed_warning="WARNING: BLEEDING RISK Warfarin sodium can cause major or fatal bleeding.",
           indications_and_usage="Warfarin sodium tablets are indicated for prophylaxis and treatment of venous "
                                 "thrombosis.",
           spl_medguide="Tell your healthcare provider if you take non-steroidal anti-inflammatory drugs (NSAIDs). "
                        "Avoid drinking alcohol while you take warfarin sodium.",
           dosage_and_administration="Take warfarin sodium at the same time every day, with or without food."),
    _label("IBUPROFEN", "ORAL", kind="HUMAN OTC DRUG", epc=["Nonsteroidal Anti-inflammatory Drug [EPC]"],
           purpose="Pain reliever/fever reducer.", indications_and_usage="Uses temporarily relieves minor aches "
                                                                         "and pains due to headache.",
           ask_doctor_or_pharmacist="Ask a doctor or pharmacist before use if you are taking a blood thinning "
                                    "(anticoagulant) or steroid drug.",
           warnings="Stomach bleeding warning: This product contains an NSAID, which may cause severe stomach "
                    "bleeding. The chance is higher if you have 3 or more alcoholic drinks every day while using "
                    "this product.",
           directions="take 1 tablet every 4 to 6 hours. take with food or milk if stomach upset occurs."),
    _label("ACETAMINOPHEN", "ORAL", kind="HUMAN OTC DRUG", purpose="Pain reliever/fever reducer.",
           indications_and_usage="Uses temporarily relieves minor aches and pains and temporarily reduces fever.",
           do_not_use="Do not use with any other drug containing acetaminophen (prescription or nonprescription)."),
    _label("AMOXICILLIN AND CLAVULANATE POTASSIUM", "ORAL",
           indications_and_usage="Amoxicillin and clavulanate potassium tablets are indicated for the treatment of "
                                 "sinusitis caused by susceptible bacteria.",
           dosage_and_administration="Amoxicillin and clavulanate potassium tablets should be taken at the start of "
                                     "a meal to minimize gastrointestinal intolerance."),
    _label("AMOXICILLIN", "ORAL", indications_and_usage="Amoxicillin is indicated for infections."),
]


def _fda(request: httpx.Request) -> httpx.Response:
    q = request.url.params["search"]
    groups = [re.findall(r'openfda\.(generic_name|route):"([^"]+)"', g) for g in q.split(" AND ")]

    def ok(lab):
        for pairs in groups:
            if not any((lab["openfda"]["generic_name"][0] if f == "generic_name" else lab["openfda"]["route"][0])
                       .upper().find(v.upper()) >= 0 for f, v in pairs):
                return False
        return True
    hits = [lab for lab in LABELS if ok(lab)]
    if not hits:
        return httpx.Response(404, json={"error": {"code": "NOT_FOUND"}})
    return httpx.Response(200, json={"meta": {"results": {"total": len(hits)}}, "results": hits})


@pytest.fixture
async def fda(client):
    from sqlalchemy import delete
    from app.db import SessionLocal
    from app.models import MonographCache
    with respx.mock(assert_all_called=False) as mock:
        mock.get(URL).mock(side_effect=_fda)
        mock.route(host="test").pass_through()
        yield mock
    async with SessionLocal() as db:
        await db.execute(delete(MonographCache).where(MonographCache.generic.like(f"{monograph.VERSION}:%")))
        await db.commit()


def test_label_text_is_cleaned_into_sentences():
    s = monograph.sentences("2 DOSAGE AND ADMINISTRATION Take the tablet each morning. ( 2.1 ) Swallow the tablet "
                            "whole [see Warnings (5.1)] .")
    assert s == ["Take the tablet each morning.", "Swallow the tablet whole."]


async def test_details_come_from_the_label_for_the_same_route(fda):
    from app.db import SessionLocal
    async with SessionLocal() as db:
        d = await monograph.details(db, [{"generic": "pantoprazole"}], "TAB", "gastro-resistant tablet")
    lab = d["labels"][0]
    assert lab["route"] == "Oral" and "proton pump inhibitor" in lab["overview"][0]
    keys = {t["key"] for t in lab["timing"]}
    assert {"with_or_without_food", "swallow_whole", "morning", "before_food"} <= keys
    assert not any("40 mg" in s for s in lab["how_to_take"])      # the dose is the doctor's, not the US label's
    assert "headache" in lab["common_side_effects"] and lab["url"].startswith("https://dailymed.nlm.nih.gov/")
    assert lab["do_not_use"] and "rilpivirine" in lab["do_not_use"][0]
    assert d["licence"].startswith("Public domain") and d["disclaimer"]


async def test_a_combination_uses_its_own_label_and_a_salt_without_one_is_named(fda):
    from app.db import SessionLocal
    async with SessionLocal() as db:
        combo = await monograph.details(db, [{"generic": "amoxicillin"}, {"generic": "clavulanic acid"}], "TAB", None)
        assert len(combo["labels"]) == 1 and combo["labels"][0]["covers"] == ["amoxicillin", "clavulanic acid"]
        assert combo["labels"][0]["timing"][0]["key"] == "with_food"
        two = await monograph.details(db, [{"generic": "aceclofenac"}, {"generic": "paracetamol"}], "TAB", None)
    assert [x["us_name"] for x in two["labels"]] == ["Acetaminophen"] and two["no_label_for"] == ["aceclofenac"]


async def test_medicines_together_flag_double_salts_and_label_named_interactions(fda):
    from app.db import SessionLocal
    async with SessionLocal() as db:
        res = await monograph.check_together(db, [
            {"name": "Warf 5", "generics": ["warfarin"], "routes": ["ORAL"]},
            {"name": "Brufen 400", "generics": ["ibuprofen"], "routes": ["ORAL"]},
            {"name": "Dolo 650", "generics": ["paracetamol"], "routes": ["ORAL"]},
            {"name": "Calpol 500", "generics": ["paracetamol"], "routes": ["ORAL"]},
            {"name": "Pan 40", "generics": ["pantoprazole"], "routes": ["ORAL"]},
        ])
    f = res["findings"]
    assert f[0]["kind"] == "same_salt" and {f[0]["a"], f[0]["b"]} == {"Dolo 650", "Calpol 500"}
    pairs = {frozenset((x["a"], x["b"])): x for x in f if x["kind"] == "label_mentions"}
    warf_ibu = pairs[frozenset(("Warf 5", "Brufen 400"))]       # warfarin is an anticoagulant by its own label
    assert warf_ibu["severity"] == "caution" and warf_ibu["url"]
    assert "warfarin" in pairs[frozenset(("Pan 40", "Warf 5"))]["quote"].lower()
    assert any("alcohol" in a["quote"].lower() for a in res["avoid"])
    assert res["note"] and not res["service_unavailable"]


async def test_when_the_fda_service_is_down_nothing_is_made_up_or_cached(client):
    from sqlalchemy import select
    from app.db import SessionLocal
    from app.models import MonographCache
    with respx.mock(assert_all_called=False) as mock:
        mock.get(URL).mock(return_value=httpx.Response(500))
        async with SessionLocal() as db:
            d = await monograph.details(db, [{"generic": "metoprolol"}], "TAB", None)
            assert d["labels"] == [] and d["service_unavailable"] and d["no_label_for"] == []
            rows = (await db.scalars(select(MonographCache).where(MonographCache.generic.like("v2:metoprolol%")))).all()
            assert rows == []


@pytest.fixture
async def products(fda):
    from sqlalchemy import delete
    from app.db import SessionLocal
    from app.medicine.service import INDEX
    from app.models import Product
    rows = [Product(name="Testpan 40", name_norm="testpan 40", composition_key="pantoprazole:40mg",
                    composition=[{"generic": "pantoprazole", "strength": 40, "unit": "mg"}], form="TAB",
                    source="test-monograph", source_ref="pan", dose_form="gastro-resistant tablet"),
            Product(name="Testwarf 5", name_norm="testwarf 5", composition_key="warfarin:5mg",
                    composition=[{"generic": "warfarin", "strength": 5, "unit": "mg"}], form="TAB",
                    source="test-monograph", source_ref="warf", dose_form="tablet")]
    async with SessionLocal() as db:
        db.add_all(rows)
        await db.commit()
        ids = [r.id for r in rows]
    INDEX.loaded = False
    yield ids
    async with SessionLocal() as db:
        await db.execute(delete(Product).where(Product.source == "test-monograph"))
        await db.commit()
    INDEX.loaded = False


async def test_details_and_together_endpoints(client, products, guest):
    pan, warf = products
    d = (await client.get(f"/medicines/{pan}/details")).json()
    assert d["salts"].startswith("Pantoprazole 40") and d["labels"][0]["route"] == "Oral"
    assert (await client.get("/medicines/nope/details")).status_code == 404

    r = (await client.post("/medicines/check-together", json={"medicines": [
        {"product_id": pan}, {"product_id": warf}, {"name": "Mystery syrup"}]})).json()
    assert [m["salts"] for m in r["medicines"][:2]] == ["Pantoprazole 40 mg", "Warfarin 5 mg"]
    assert r["unknown"] == ["Mystery syrup"]
    assert any(f["kind"] == "label_mentions" and "warfarin" in f["quote"].lower() for f in r["findings"])

    mine = (await client.get("/medicines/mine/check", params={"with_product": warf}, headers=guest)).json()
    assert [m["product_id"] for m in mine["medicines"]] == [warf] and mine["findings"] == []
