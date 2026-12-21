"""Age decides doses, vaccine dates and warnings, so an impossible birth date or a blank name must be refused."""
from datetime import date, timedelta

import pytest


@pytest.mark.parametrize("dob", ["2099-01-01", "1800-01-01"])
async def test_impossible_birth_dates_are_refused(client, guest, dob):
    r = await client.post("/family", json={"name": "A", "relation": "child", "dob": dob}, headers=guest)
    assert r.status_code == 422
    assert (await client.put("/me/profile", json={"dob": dob}, headers=guest)).status_code == 422


async def test_a_newborn_and_a_very_old_person_are_accepted(client, guest):
    for d in (date.today(), date.today() - timedelta(days=365 * 104)):
        r = await client.post("/family", json={"name": "A", "relation": "child", "dob": d.isoformat()}, headers=guest)
        assert r.status_code == 201, r.text


async def test_a_blank_name_is_refused_and_spaces_are_trimmed(client, guest):
    assert (await client.post("/family", json={"name": "   ", "relation": "child"}, headers=guest)).status_code == 422
    assert (await client.post("/family", json={"name": " Asha ", "relation": "child"}, headers=guest)).json()["name"] == "Asha"
