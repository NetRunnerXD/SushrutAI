"""Emergency help near the person: the nearest hospital or ambulance service to call on one big button, a short
list of others with their direct numbers, and a short spoken summary to play to the responder when the call connects.

- Places come from OpenStreetMap (Overpass API, free, no key). Coordinates are rounded to ~100 m before they
  leave this computer and are not stored. When GOOGLE_PLACES_API_KEY is set, Google Places fills a missing phone
  number and cross-checks a mapped one for the nearest few places; a number both sources agree on is "checked".
- Numbers are checked for a shape an Indian mobile can dial (app/emergency_help.py). People can say whether a
  number connected (POST /emergency/report); one that several people say does not connect loses the big button.
- Calls are never placed by the app: the phone's dialler opens with the number filled in.
- National numbers (108, 112) are always returned, and the apps keep them one tap away.
- Offline mode: no lookup (the app shows the cached list from the last time, and the national numbers).
"""
from __future__ import annotations

import hashlib
import hmac
import logging
from datetime import date, timedelta

import httpx
from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import get_db
from app.emergency_help import NATIONAL as NATIONAL_NUMBERS, dialable, mark_reports, overpass_query, parse_overpass, pick_best
from app.models import EmergencyNumberReport, _now as utcnow
from app.security.auth import CurrentUser, current_user
from app.security.settings import get_settings_row, server_offline

router = APIRouter(prefix="/emergency", tags=["emergency"])
log = logging.getLogger(__name__)

__all__ = ["router", "parse_overpass"]

OVERPASS = "https://overpass-api.de/api/interpreter"
# public Overpass instances tried in turn: one busy or down server must not leave an emergency list empty
OVERPASS_MIRRORS = (OVERPASS, "https://overpass.private.coffee/api/interpreter", "https://overpass.kumi.systems/api/interpreter")
NATIONAL = [{"name": "Ambulance (108)", "phone": "108", "kind": "national"},
            {"name": "Emergency (112)", "phone": "112", "kind": "national"}]
RADII_M = (5000, 15000, 40000)
GOOGLE_LOOKUPS = 5      # nearest places sent to Google Places at most, per lookup
REPORT_WINDOW_DAYS = 180


async def _google_phone(client: httpx.AsyncClient, key: str, name: str, lat: float, lon: float) -> str | None:
    r = await client.post("https://places.googleapis.com/v1/places:searchText",
                          headers={"X-Goog-Api-Key": key, "X-Goog-FieldMask": "places.nationalPhoneNumber,places.displayName"},
                          json={"textQuery": name, "maxResultCount": 1,
                                "locationBias": {"circle": {"center": {"latitude": lat, "longitude": lon}, "radius": 3000}}})
    if r.status_code >= 400:
        raise httpx.HTTPStatusError(f"Google Places {r.status_code}", request=r.request, response=r)
    places = r.json().get("places") or []
    return (places[0].get("nationalPhoneNumber") or "").replace(" ", "") or None if places else None


def apply_google(p: dict, google_raw: str | None) -> None:
    """Fill or cross-check one place's number with what Google Places has for it."""
    g = dialable(google_raw)
    if not g:
        return
    if not p.get("dial"):
        p.update(dial=g, phone=google_raw, phone_source="google_places")
    elif p["dial"] == g:
        p.update(checked=True, checked_on=date.today().isoformat())
    else:  # the map and Google disagree: Google's listing is usually the newer one; keep the map's as a second try
        p.update(alt_dial=p["dial"], dial=g, phone=google_raw, phone_source="google_places")


def _reporter(account_id: str) -> str:
    return hmac.new(get_settings().jwt_secret.encode(), f"emergency-report:{account_id}".encode(), hashlib.sha256).hexdigest()


async def report_counts(db: AsyncSession, dials: list[str]) -> dict[str, tuple[int, int]]:
    if not dials:
        return {}
    since = utcnow() - timedelta(days=REPORT_WINDOW_DAYS)
    rows = (await db.execute(
        select(EmergencyNumberReport.dial, EmergencyNumberReport.connected, func.count())
        .where(EmergencyNumberReport.dial.in_(dials), EmergencyNumberReport.reported_at >= since)
        .group_by(EmergencyNumberReport.dial, EmergencyNumberReport.connected))).all()
    out: dict[str, tuple[int, int]] = {}
    for dial, connected, n in rows:
        fails, oks = out.get(dial, (0, 0))
        out[dial] = (fails, oks + n) if connected else (fails + n, oks)
    return out


@router.get("/nearby")
async def nearby(lat: float = Query(ge=-90, le=90), lon: float = Query(ge=-180, le=180),
                 cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    s = await get_settings_row(db, cu.account_id)
    await db.commit()
    if server_offline() or s.offline_mode:
        raise HTTPException(503, "Offline mode is on: nearby hospitals cannot be looked up. Call 108 or 112.")
    lat, lon = round(lat, 3), round(lon, 3)  # ~100 m: enough to find hospitals, less precise than the GPS fix
    places: list[dict] = []
    reached = False
    # 8 s per server: in an emergency a slow map service must not hold up the list (108 / 112 are always shown)
    async with httpx.AsyncClient(timeout=8, headers={"User-Agent": "SushrutAI/1.0 (health app)"}) as c:
        for radius in RADII_M:
            data = None
            for url in OVERPASS_MIRRORS:
                try:
                    r = await c.post(url, data={"data": overpass_query(lat, lon, radius)})
                    r.raise_for_status()
                    data = r.json()
                    break
                except (httpx.HTTPError, ValueError) as e:
                    log.info("overpass %s failed: %s", url.split("/")[2], type(e).__name__)
            if data is None:
                break  # no map service reachable: say so (the app keeps its last list and the national numbers)
            reached = True
            places = parse_overpass(data, lat, lon)
            if sum(1 for p in places if p["dial"]) >= 3:
                break
        phones_incomplete = False
        key = get_settings().google_places_api_key
        if key:
            for p in places[:GOOGLE_LOOKUPS]:
                try:
                    apply_google(p, await _google_phone(c, key, p["name"], p["lat"], p["lon"]))
                except httpx.HTTPError:
                    phones_incomplete = True
    places = places[:8]
    try:
        mark_reports(places, await report_counts(db, [p["dial"] for p in places if p.get("dial")]))
    except Exception:  # noqa: BLE001  (reports only refine the list; they must never block it)
        log.exception("emergency report counts failed")
    best = pick_best(places)
    return {"places": places, "best": best, "national": NATIONAL, "lat": lat, "lon": lon, "unavailable": not reached,
            "phones_incomplete": phones_incomplete, "google_checked": bool(key),
            "note": "From OpenStreetMap; phone numbers can be missing or out of date. 108 / 112 always work."}


class NumberReport(BaseModel):
    dial: str
    connected: bool


@router.post("/report")
async def report_number(body: NumberReport, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Did the number connect? One answer per number per person; the latest answer counts."""
    dial = dialable(body.dial)
    if not dial or dial != body.dial or dial in NATIONAL_NUMBERS:
        raise HTTPException(422, "Not a number from the nearby list.")
    who = _reporter(cu.account_id)
    row = (await db.execute(select(EmergencyNumberReport).where(
        EmergencyNumberReport.dial == dial, EmergencyNumberReport.reporter_hash == who))).scalar_one_or_none()
    if row is None:
        db.add(EmergencyNumberReport(dial=dial, reporter_hash=who, connected=body.connected))
    else:
        row.connected, row.reported_at = body.connected, utcnow()
    await db.commit()
    return {"ok": True}


@router.get("/summary")
async def responder_summary(symptoms: str = "", lat: float | None = None, lon: float | None = None,
                            cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """A 15-second summary to play on speaker to the ambulance / hospital: who, what is happening, what to know."""
    from app.routers.records import emergency_card

    card = await emergency_card(cu=cu, db=db)
    who = ", ".join(x for x in [f"{card['age']} years old" if card.get("age") else "", card.get("sex") or ""] if x)
    parts = [f"This is an emergency call made with the SushrutAI app. The patient is {who or 'an adult'}."]
    if symptoms.strip():
        parts.append(f"Symptoms now: {symptoms.strip()[:200]}.")
    if card.get("conditions"):
        parts.append("Known conditions: " + ", ".join(card["conditions"][:4]) + ".")
    if card.get("allergies"):
        parts.append("Allergies: " + ", ".join(card["allergies"][:4]) + ".")
    if card.get("medicines"):
        parts.append("Medicines: " + ", ".join(card["medicines"][:5]) + ".")
    if card.get("blood_group"):
        parts.append(f"Blood group {card['blood_group']}.")
    if lat is not None and lon is not None:
        parts.append(f"Location coordinates: {round(lat, 4)}, {round(lon, 4)}.")
    return {"text": " ".join(parts)}
