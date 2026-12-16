"""CDCI (Common Drug Codes for India) brands: reading the government package, finding a brand's exact salts, and
listing every other medicine with the same salts, strengths and dose form."""
import gzip
from pathlib import Path

import pytest

from app.medicine import cdci

CDCI = Path(__file__).resolve().parents[1] / "catalogue" / "cdci"


# ---------------------------------------------------------------- reading the package (no database)
def test_brand_name_gives_salts_strengths_and_form():
    brand, comp, dose_form = cdci.parse_brand_name(
        "Pan-D (domperidone and pantoprazole sodium) 30 mg + 40 mg gastro-resistant and prolonged-release oral capsule")
    assert brand == "Pan-D"
    assert [(c["generic"], c["strength"], c["unit"], c["salt"]) for c in comp] == [
        ("domperidone", 30.0, "mg", ""), ("pantoprazole", 40.0, "mg", "sodium")]
    assert cdci.form_code(dose_form) == "CAP" and cdci.release_code(dose_form) == "SR"


def test_units_are_normalised_to_the_catalogue_key():
    assert cdci._strength("1 g") == {"strength": 1000.0, "unit": "mg", "per": None}
    assert cdci._strength("1500 mcg") == {"strength": 1.5, "unit": "mg", "per": None}
    assert cdci._strength("60000 iu")["unit"] == "iu"
    assert cdci._strength("250 mg/5 mL") == {"strength": 250.0, "unit": "mg", "per": "5ml"}


def test_salt_forms_fold_and_minerals_keep_their_name():
    assert cdci.salt_words("levocetirizine dihydrochloride") == "hydrochloride"
    assert cdci.generic_of("calcium carbonate") != cdci.generic_of("magnesium carbonate")
    assert cdci.generic_of("calcium carbonate") == "calcium carbonate"


def test_supplier_name_after_the_form_is_not_part_of_it():
    _, _, dose_form = cdci.parse_brand_name("Dolo (paracetamol) 650 mg oral tablet Micro Labs Ltd", "Micro Labs Ltd")
    assert dose_form == "oral tablet"


def test_the_bundled_package_reads_almost_every_row():
    brands, stats = cdci.read_cdci(CDCI)
    assert stats["rows"] > 90_000 and stats["unreadable"] < 50
    dolo = [b for b in brands if b.brand.lower() == "dolo" and b.composition_key == "paracetamol:650mg"]
    assert dolo and dolo[0].form == "TAB"


# ---------------------------------------------------------------- in the app (needs the database)
_NAMES = ("Dolo (", "Calpol (", "Crocin (", "Pan-D (", "Pan (", "Metolar XR (", "Starpress XL (", "Seloken (")


@pytest.fixture(scope="module")
def small_cdci(tmpdir_path) -> Path:
    """A slice of the real package: a few brands and everything that shares their generics."""
    out = tmpdir_path / "cdci_small"
    out.mkdir(exist_ok=True)
    with gzip.open(CDCI / "BrandMaster.txt.gz", "rt", encoding="utf-8") as f:
        lines = f.read().splitlines()
    keep = [lines[0]] + [x for x in lines[1:] if any(f"\t{n}" in x for n in _NAMES)]
    (out / "BrandMaster.txt").write_text("\n".join(keep) + "\n", encoding="utf-8")
    for name in ("GenericMaster", "SupplierMaster"):
        with gzip.open(CDCI / f"{name}.txt.gz", "rb") as f:
            (out / f"{name}.txt").write_bytes(f.read())
    return out


@pytest.fixture
async def loaded(client, small_cdci):
    """The slice in the database; taken out again afterwards, because other tests expect a catalogue without it."""
    from sqlalchemy import delete
    from app.db import SessionLocal
    from app.medicine.service import INDEX
    from app.models import Product
    from app.pipelines.drugs import ingest_cdci
    await ingest_cdci(small_cdci)
    INDEX.loaded = False
    yield client
    async with SessionLocal() as db:
        await db.execute(delete(Product).where(Product.source == "cdci"))
        await db.commit()
    INDEX.loaded = False


async def test_a_brand_name_finds_its_exact_salts(loaded):
    client = loaded
    res = (await client.get("/medicines/search", params={"q": "dolo 650"})).json()["results"]
    top = res[0]
    assert top["name"].lower().startswith("dolo") and top["salts"] == "Paracetamol 650 mg"
    assert top["dose_form"] and top["credit"].startswith("Common Drug Codes for India")
    # a misspelt brand still finds it
    res = (await client.get("/medicines/search", params={"q": "crosin"})).json()["results"]
    assert any(r["name"].lower().startswith("crocin") for r in res)


async def test_a_salt_name_lists_medicines_that_contain_it(loaded):
    client = loaded
    res = (await client.get("/medicines/search", params={"q": "paracetmol"})).json()["results"]
    assert res and all("paracetamol" in [c["generic"] for c in r["composition"]] for r in res)
    assert any(r["matched_on"] == "salt" for r in res)


async def test_same_salt_list_matches_every_salt_strength_and_form(loaded):
    client = loaded
    res = (await client.get("/medicines/search", params={"q": "dolo 650"})).json()["results"]
    alt = (await client.get(f"/medicines/{res[0]['id']}/alternatives")).json()
    assert alt["total"] == len(alt["alternatives"]) >= 1
    names = {a["name"].lower() for a in alt["alternatives"]}
    assert any(n.startswith("calpol") for n in names)
    for a in alt["alternatives"]:
        assert a["composition_key"] == "paracetamol:650mg" and a["form"] == "TAB"
        assert a["release_type"] == res[0]["release_type"]


def test_salt_form_clash_is_not_the_same_medicine():
    from app.medicine.service import _salts_agree
    succ = [{"generic": "metoprolol", "salt": "succinate"}]
    tart = [{"generic": "metoprolol", "salt": "tartrate"}]
    assert not _salts_agree(succ, tart)
    assert _salts_agree(succ, [{"generic": "metoprolol", "salt": ""}])


def test_composition_text_reads_like_the_label():
    from app.medicine.service import composition_text
    comp = [{"generic": "amoxycillin", "label": "amoxycillin trihydrate", "strength": 250.0, "unit": "mg", "per": "5ml"}]
    assert composition_text(comp) == "Amoxycillin trihydrate 250 mg per 5 ml"
