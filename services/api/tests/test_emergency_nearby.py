"""Nearest hospitals from OpenStreetMap, the responder summary, and the voice command."""
from app.assistant.actions import parse
from app.routers.emergency import parse_overpass

DATA = {"elements": [
    {"type": "node", "lat": 19.08, "lon": 72.88, "tags": {"amenity": "hospital", "name": "City Hospital", "phone": "+91 22 1234 5678", "emergency": "yes"}},
    {"type": "way", "center": {"lat": 19.10, "lon": 72.90}, "tags": {"amenity": "hospital", "name": "Far Hospital"}},
    {"type": "node", "lat": 19.075, "lon": 72.877, "tags": {"emergency": "ambulance_station", "name": "Ambulance Point"}},
    {"type": "node", "lat": 19.081, "lon": 72.881, "tags": {"amenity": "hospital"}},  # no name: skipped
]}


def test_parse_overpass_sorts_and_reads_phones():
    got = parse_overpass(DATA, 19.076, 72.877)
    names = [p["name"] for p in got]
    assert "Far Hospital" == names[-1] and len(got) == 3
    city = next(p for p in got if p["name"] == "City Hospital")
    assert city["phone"] == "+91 22 1234 5678" and city["emergency_dept"]
    assert next(p for p in got if p["name"] == "Ambulance Point")["kind"] == "ambulance"


def test_call_nearest_voice_command():
    for t in ["call the nearest hospital", "call ambulance near me", "nazdeeki hospital ko call karo"]:
        a = parse(t)
        assert a is not None and a.action == "call_nearest", t
    assert parse("which hospital is nearest?") is None or parse("which hospital is nearest?").action != "call_nearest"


async def test_nearby_respects_offline(client, guest, monkeypatch):
    monkeypatch.setenv("OFFLINE_MODE", "1")
    r = await client.get("/emergency/nearby?lat=19.07&lon=72.87", headers=guest)
    assert r.status_code == 503


async def test_responder_summary(client, guest):
    r = (await client.get("/emergency/summary?symptoms=chest pain&lat=19.07601&lon=72.87765", headers=guest)).json()
    assert r["text"].startswith("This is an emergency call") and "chest pain" in r["text"] and "19.076" in r["text"]


async def test_nearby_tries_the_next_map_server(client, guest, monkeypatch):
    import httpx
    from app.routers import emergency

    tried = []

    async def fake_post(self, url, data=None, **k):
        tried.append(url)
        req = httpx.Request("POST", url)
        if url == emergency.OVERPASS_MIRRORS[0]:
            return httpx.Response(502, request=req)
        return httpx.Response(200, json=DATA, request=req)

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    r = (await client.get("/emergency/nearby?lat=19.076&lon=72.877", headers=guest)).json()
    assert tried[:2] == list(emergency.OVERPASS_MIRRORS[:2])
    assert not r["unavailable"] and r["places"][0]["name"] in ("City Hospital", "Ambulance Point")


async def test_nearby_says_when_no_map_server_answers(client, guest, monkeypatch):
    import httpx

    async def down(self, url, data=None, **k):
        return httpx.Response(502, request=httpx.Request("POST", url))

    monkeypatch.setattr(httpx.AsyncClient, "post", down)
    r = (await client.get("/emergency/nearby?lat=19.076&lon=72.877", headers=guest)).json()
    assert r["unavailable"] and r["places"] == [] and r["national"][0]["phone"] == "108"


# ---- nearest call: number checks, the big button, and "did it connect?" reports
import json  # noqa: E402
from pathlib import Path  # noqa: E402

import pytest  # noqa: E402

from app.emergency_help import first_dialable, mark_reports, pick_best  # noqa: E402

GOLDEN = Path(__file__).resolve().parents[3] / "apps/android/domain/clinical/src/test/resources/golden/nearby.jsonl"
CASES = [json.loads(line) for line in GOLDEN.read_text(encoding="utf-8").splitlines() if line.strip()]


@pytest.mark.parametrize("case", [c for c in CASES if "phone" in c], ids=lambda c: c["phone"] or "empty")
def test_golden_phone(case):
    assert first_dialable(case["phone"]) == case["dial"]


@pytest.mark.parametrize("case", [c for c in CASES if "overpass" in c], ids=lambda c: c["note"])
def test_golden_places(case):
    places = parse_overpass(case["overpass"], case["lat"], case["lon"])
    mark_reports(places, {k: tuple(v) for k, v in case["reports"].items()})
    got = [[p["name"], p["kind"], p["dial"], p["distance_km"], p["emergency_dept"], p["reported_dead"]] for p in places]
    assert got == case["places"]
    best = pick_best(places)
    assert (best["name"] if best else None) == case["best"]


def test_google_fills_and_checks():
    from app.routers.emergency import apply_google

    p = {"dial": None}
    apply_google(p, "033 2357 6000")
    assert p["dial"] == "+913323576000" and p["phone_source"] == "google_places"
    p = {"dial": "+913323576000"}
    apply_google(p, "03323576000")
    assert p["checked"] and p["dial"] == "+913323576000"
    p = {"dial": "+913323576000"}
    apply_google(p, "033 4000 1000")
    assert p["dial"] == "+913340001000" and p["alt_dial"] == "+913323576000" and not p.get("checked")
    p = {"dial": "+913323576000"}
    apply_google(p, None)
    assert p == {"dial": "+913323576000"}


KOLKATA = {"elements": [
    {"type": "node", "lat": 22.571, "lon": 88.36, "tags": {"amenity": "hospital", "name": "Stale Number Hospital", "phone": "080 4612 3456"}},
    {"type": "node", "lat": 22.580, "lon": 88.36, "tags": {"amenity": "hospital", "name": "Good Number Hospital", "phone": "080 4612 3457"}},
]}


async def _guest(client):
    tok = (await client.post("/auth/guest")).json()["access_token"]
    return {"Authorization": f"Bearer {tok}"}


async def test_reports_take_the_button_away(client, guest, monkeypatch):
    import httpx

    real_post = httpx.AsyncClient.post

    async def fake_post(self, url, *a, **k):  # the map servers answer; the app under test still gets real requests
        if str(url).startswith("https://"):
            return httpx.Response(200, json=KOLKATA, request=httpx.Request("POST", url))
        return await real_post(self, url, *a, **k)

    monkeypatch.setattr(httpx.AsyncClient, "post", fake_post)
    r = (await client.get("/emergency/nearby?lat=22.57&lon=88.36", headers=guest)).json()
    assert r["best"]["name"] == "Stale Number Hospital" and r["best"]["dial"] == "+918046123456"
    for _ in range(3):  # three different people say it did not connect
        h = await _guest(client)
        assert (await client.post("/emergency/report", json={"dial": "+918046123456", "connected": False}, headers=h)).status_code == 200
    # the same person answering twice counts once
    await client.post("/emergency/report", json={"dial": "+918046123456", "connected": False}, headers=h)
    r = (await client.get("/emergency/nearby?lat=22.57&lon=88.36", headers=guest)).json()
    assert r["best"]["name"] == "Good Number Hospital"
    assert r["places"][0]["reported_dead"] and r["national"][0]["phone"] == "108"


async def test_report_rejects_numbers_not_from_the_list(client, guest):
    for bad in ["108", "112", "033 2357 6000", "hello", "+91 0000000000"]:
        r = await client.post("/emergency/report", json={"dial": bad, "connected": False}, headers=guest)
        assert r.status_code == 422, bad
