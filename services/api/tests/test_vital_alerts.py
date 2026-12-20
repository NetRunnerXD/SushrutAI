"""A dangerous reading is never filed as "high, check again": the Health tab says what the chat says."""
import pytest

from app.safety.vital_alerts import assess


@pytest.mark.parametrize("readings,codes", [
    ({"spo2": 84}, ["oxygen_low"]), ({"spo2": 89.9}, ["oxygen_low"]), ({"spo2": 90}, []),
    ({"bp_sys": 190, "bp_dia": 125}, ["bp_very_high"]), ({"bp_sys": 180}, ["bp_very_high"]), ({"bp_sys": 179, "bp_dia": 119}, []),
    ({"bp_sys": 150, "bp_dia": 120}, ["bp_very_high"]), ({"glucose_f": 53}, ["sugar_very_low"]), ({"glucose_pp": 300}, ["sugar_very_high"]),
    ({"temp": 40}, ["fever_very_high"]), ({"temp": 34.5}, ["temp_very_low"]), ({"hr": 130}, ["pulse_very_high"]), ({"hr": 39}, ["pulse_very_low"]),
    ({"hr": 72, "temp": 37, "spo2": 98, "glucose_f": 92, "bp_sys": 118, "bp_dia": 76, "weight": 60}, []),
    ({"temp": 40.5, "spo2": 80}, ["oxygen_low", "fever_very_high"]),
])
def test_rules(readings, codes):
    assert [a["code"] for a in assess(readings)] == codes


@pytest.mark.parametrize("text,readings", [("my oxygen is 84%", {"spo2": 84}), ("my bp is 190/125", {"bp_sys": 190, "bp_dia": 125})])
def test_same_limits_as_the_chat(text, readings):
    from app.clinical.extract import extract_deterministic
    from app.safety.clinical_safety import evaluate_safety

    det = extract_deterministic(text, patient_id="t", encounter_id="t", language="en", raw_transcript=text)
    assert evaluate_safety(text, lang="en", age_years=40, extraction=det).escalate_now
    assert assess(readings)[0]["level"] == "emergency"


async def test_saved_reading_warns_and_a_newer_one_clears_it(client, guest):
    r = (await client.post("/me/vitals", json=[{"type": "spo2", "value": 84}], headers=guest)).json()
    assert r["alerts"][0]["code"] == "oxygen_low" and r["alerts"][0]["numbers"] == ["108", "112"]
    assert [a["code"] for a in (await client.get("/me/health/daily", headers=guest)).json()["alerts"]] == ["oxygen_low"]
    await client.post("/me/vitals", json=[{"type": "spo2", "value": 97}], headers=guest)
    assert (await client.get("/me/health/daily", headers=guest)).json()["alerts"] == []


async def test_old_danger_is_not_shown_today(client, guest):
    await client.post("/me/vitals", json=[{"type": "spo2", "value": 84, "measured_at": "2026-01-02T08:00:00Z"}], headers=guest)
    assert (await client.get("/me/health/daily", headers=guest)).json()["alerts"] == []


async def test_a_wrong_reading_is_corrected_or_deleted_by_its_owner_only(client, guest):
    ids = (await client.post("/me/vitals", json=[{"type": "bp_sys", "value": 210}, {"type": "bp_dia", "value": 80}], headers=guest)).json()["ids"]
    pt = (await client.get("/me/health/numbers/bp", headers=guest)).json()["points"][0]
    assert sorted(pt["ids"]) == sorted(ids) and pt["value2"] == 80
    other = {"Authorization": f"Bearer {(await client.post('/auth/guest')).json()['access_token']}"}
    assert (await client.patch(f"/me/vitals/{ids[0]}", json={"value": 120}, headers=other)).status_code == 404
    assert (await client.delete(f"/me/vitals/{ids[0]}", headers=other)).status_code == 404
    fixed = await client.patch(f"/me/vitals/{ids[0]}", json={"value": 120}, headers=guest)
    assert fixed.status_code == 200 and fixed.json()["alerts"] == []
    assert (await client.patch(f"/me/vitals/{ids[0]}", json={"value": 1200}, headers=guest)).status_code == 422
    assert (await client.get("/me/health/numbers/bp", headers=guest)).json()["points"][0]["value"] == 120
    for i in ids:
        assert (await client.delete(f"/me/vitals/{i}", headers=guest)).status_code == 204
    assert not (await client.get("/me/health/numbers/bp", headers=guest)).json()["has"]


async def test_a_typing_mistake_is_explained_in_plain_words(client, guest):
    r = await client.post("/me/vitals", json=[{"type": "bp_sys", "value": 1200}], headers=guest)
    assert r.status_code == 422 and "looks too high" in r.json()["detail"] and "bp_sys" not in r.json()["detail"]


async def test_medicine_question_needs_a_medicine(client, guest):
    await client.post("/me/vitals", json=[{"type": "bp_sys", "value": 120}, {"type": "bp_dia", "value": 80}], headers=guest)
    assert "Is my medicine working?" not in (await client.get("/me/health/numbers/bp", headers=guest)).json()["ask"]
    await client.post("/me/medications", json={"name": "Amlodipine 5 mg"}, headers=guest)
    assert "Is my medicine working?" in (await client.get("/me/health/numbers/bp", headers=guest)).json()["ask"]
