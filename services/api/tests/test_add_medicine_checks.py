"""Adding a medicine: dangerous pairs, double doses, and never "no problems" for something that was not checked."""
import pytest


async def add(client, h, name, **kw):
    r = await client.post("/me/medications", json={"name": name, **kw}, headers=h)
    return r.status_code, r.json()


@pytest.mark.parametrize("first,second", [("Sildenafil 50", "Isosorbide mononitrate 20"), ("Warf 5", "Ecosprin 75"), ("Lithium 300", "Brufen 400"),
                                          ("Digoxin 0.25", "Amiodarone 200"), ("Telma 40", "Spironolactone 25"), ("Tramadol 50", "Sertraline 50"),
                                          ("Alprazolam 0.5", "Tramadol 50"), ("Verapamil 80", "Atenolol 50")])
async def test_textbook_dangers_are_caught_without_the_interaction_database(client, guest, first, second):
    await add(client, guest, first)
    _, r = await add(client, guest, second)
    assert [w for w in r["warnings"] if w["kind"] == "interaction" and w["level"] == "high"], r


async def test_the_same_medicine_twice_under_two_names(client, guest):
    await add(client, guest, "Dolo 650")
    _, r = await add(client, guest, "Crocin 500")
    d = [w for w in r["warnings"] if w["kind"] == "duplicate"]
    assert d and d[0]["with"] == "Dolo 650" and d[0]["generics"] == ["paracetamol"]


async def test_an_unknown_name_is_never_reported_as_checked(client, guest):
    _, r = await add(client, guest, "Asdfghjkl 20")
    assert r["warnings"] == [] and r["check_complete"] is False
    _, r = await add(client, guest, "Dolo 650")   # known, but one of the current medicines is not
    assert r["check_complete"] is False


async def test_a_first_known_medicine_is_fully_checked(client, guest):
    _, r = await add(client, guest, "Dolo 650")
    assert r["check_complete"] is True and r["warnings"] == []


async def test_last_day_before_first_day_is_refused(client, guest):
    code, _ = await add(client, guest, "Dolo 650", start_date="2026-12-22", end_date="2020-01-01")
    assert code == 422
