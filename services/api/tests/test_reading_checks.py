"""Readings that cannot be true are refused instead of saved, whichever screen or app sent them."""


async def test_swapped_blood_pressure_and_impossible_dates_are_refused(client, guest):
    async def add(*rows):
        return (await client.post("/me/vitals", json=list(rows), headers=guest)).status_code

    assert await add({"type": "bp_sys", "value": 80}, {"type": "bp_dia", "value": 120}) == 422
    assert await add({"type": "hr", "value": 72, "measured_at": "1800-01-01T00:00:00Z"}) == 422
    assert (await client.get("/me/vitals", headers=guest)).json() == []
    assert await add({"type": "bp_sys", "value": 120}, {"type": "bp_dia", "value": 80}) == 201
    assert await add({"type": "hr", "value": 72, "measured_at": "2019-05-01T00:00:00Z"}) == 201
