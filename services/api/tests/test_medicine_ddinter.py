"""DDInter pairs: loading the downloads (US names, salt forms, gzip), and showing major or moderate pairs between
two different medicines in the together check, with DDInter's credit and its non-commercial licence."""
import csv
import gzip
import io

import pytest
from sqlalchemy import delete, func, select

from app.medicine import ddinter, monograph
from app.medicine.inn import interaction_key
from app.models import Interaction
from tests.test_medicine_monograph import fda  # noqa: F401  (openFDA mocked; this module's labels)

HEAD = ["DDInterID_A", "Drug_A", "DDInterID_B", "Drug_B", "Level"]
ROWS_A = [
    ["DDInter1", "Warfarin", "DDInter2", "Acetylsalicylic acid", "Major"],
    ["DDInter1", "Warfarin", "DDInter3", "Acetaminophen", "Minor"],
    ["DDInter4", "Amoxicillin", "DDInter5", "Clavulanic acid", "Moderate"],
    ["DDInter6", "Pantoprazole", "DDInter1", "Warfarin", "Moderate"],
]
ROWS_B = [  # the same pair again in another file, written the other way round and less serious
    ["DDInter2", "Acetylsalicylic acid", "DDInter1", "Warfarin", "Moderate"],
    ["DDInter7", "Metformin hydrochloride", "DDInter8", "Metformin", "Minor"],  # one drug: dropped
]


def _csv(rows) -> str:
    buf = io.StringIO()
    w = csv.writer(buf)
    w.writerow(HEAD)
    w.writerows(rows)
    return buf.getvalue()


@pytest.fixture
async def loaded(client, tmp_path):
    """Load two DDInter files (one gzipped) and put back whatever DDInter rows were there before."""
    from app.db import SessionLocal
    from app.pipelines.drugs import ingest_ddinter

    async with SessionLocal() as db:
        before = [(r.generic_a, r.generic_b, r.severity, r.source) for r in await db.scalars(
            select(Interaction).where(func.lower(Interaction.source) == "ddinter"))]
    (tmp_path / "ddinter_downloads_code_A.csv").write_text(_csv(ROWS_A), encoding="utf-8")
    with gzip.open(tmp_path / "ddinter_downloads_code_B.csv.gz", "wt", encoding="utf-8") as f:
        f.write(_csv(ROWS_B))
    await ingest_ddinter(tmp_path)
    yield
    async with SessionLocal() as db:
        await db.execute(delete(Interaction).where(func.lower(Interaction.source) == "ddinter"))
        db.add_all([Interaction(generic_a=a, generic_b=b, severity=s, source=src) for a, b, s, src in before])
        await db.commit()


def test_one_key_for_indian_us_and_salt_form_names():
    assert interaction_key("Acetaminophen") == interaction_key("Paracetamol") == "paracetamol"
    assert interaction_key("Amlodipine Besilate") == interaction_key("amlodipine besylate") == "amlodipine"
    assert interaction_key("Sodium Valproate") == interaction_key("Valproic acid")
    assert interaction_key("Potassium Clavulanate") == interaction_key("Clavulanic Acid")
    assert interaction_key("Acetylsalicylic acid") == "aspirin"


async def test_loader_reads_both_files_and_keeps_the_more_serious_level(loaded):
    from app.db import SessionLocal
    async with SessionLocal() as db:
        rows = {(r.generic_a, r.generic_b): r.severity for r in await db.scalars(
            select(Interaction).where(Interaction.source == "ddinter"))}
    assert rows[("aspirin", "warfarin")] == "Major"
    assert rows[("paracetamol", "warfarin")] == "Minor"
    assert ("metformin", "metformin") not in rows and len(rows) == 4


async def test_together_shows_ddinter_pairs_between_medicines_with_its_licence(fda, loaded):  # noqa: F811
    from app.db import SessionLocal
    async with SessionLocal() as db:
        res = await monograph.check_together(db, [
            {"name": "Warf 5", "generics": ["warfarin sodium"], "routes": ["ORAL"]},
            {"name": "Ecosprin 75", "generics": ["aspirin"], "routes": ["ORAL"]},
            {"name": "Dolo 650", "generics": ["paracetamol"], "routes": ["ORAL"]},
            {"name": "Augmentin 625", "generics": ["amoxicillin", "clavulanic acid"], "routes": ["ORAL"]},
        ])
    listed = [f for f in res["findings"] if f["kind"] == "listed_interaction"]
    assert len(listed) == 1  # warfarin + paracetamol is Minor (not shown); Augmentin's own two salts are not compared
    f = listed[0]
    assert {f["a"], f["b"]} == {"Warf 5", "Ecosprin 75"} and f["severity"] == "avoid" and f["level"] == "Major"
    assert f["source"] == ddinter.CREDIT and "non-commercial" in f["licence"] and f["url"] == ddinter.URL
    assert res["interaction_source"]["licence_url"].endswith("/by-nc-sa/4.0/")
    assert "DDInter" in res["note"]


async def test_without_ddinter_data_no_credit_is_claimed(fda):  # noqa: F811
    from app.db import SessionLocal
    async with SessionLocal() as db:
        if await db.scalar(select(func.count()).select_from(Interaction).where(
                func.lower(Interaction.source) == "ddinter")):
            pytest.skip("another test left DDInter rows in the shared database")
        res = await monograph.check_together(db, [
            {"name": "Warf 5", "generics": ["warfarin"], "routes": ["ORAL"]},
            {"name": "Dolo 650", "generics": ["paracetamol"], "routes": ["ORAL"]}])
    assert res["interaction_source"] is None and "DDInter" not in res["note"]
