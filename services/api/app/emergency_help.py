"""Nearest help to call in an emergency: reads OpenStreetMap places, checks their phone numbers and picks the one
place to put on the big "call nearest" button. Pure functions, no I/O, so the phone runs the same rules
(apps/android/domain/clinical/.../NearbyHelp.kt) and both are held to one golden file
(apps/android/domain/clinical/src/test/resources/golden/nearby.jsonl).

Rules:
- A number is shown only when it can be dialled from an Indian mobile: +91 and 10 digits, a 1800/1860 toll-free
  number, or a short code starting with 1 (like 1066). A local landline without its area code cannot be dialled from
  a mobile, so it is kept as text but gets no Call button.
- The big button goes to the nearest ambulance station or hospital with a dialable number within BEST_MAX_KM,
  with a small head start for ambulance stations and hospitals that have an emergency department. Numbers that
  several people reported as not connecting never get the big button.
- Farther than BEST_MAX_KM, or nothing dialable: no big button, and the app puts 108 first.
"""
from __future__ import annotations

import math
import re

BEST_MAX_KM = 25.0
AMBULANCE_HEAD_START_KM = 1.0
EMERGENCY_DEPT_HEAD_START_KM = 1.0
DEAD_MIN_REPORTS = 3  # different people saying "did not connect", and more of them than "connected"
NATIONAL = ("108", "112", "102", "14416")

_SPLIT = re.compile(r"[;,/]|\bor\b", re.I)
_EXT = re.compile(r"(ext\.?|extn\.?|x)\s*\d+\s*$", re.I)


def km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def dialable(raw: str | None) -> str | None:
    """One phone value as a number a phone in India can dial, or None when it cannot be dialled as written."""
    if not raw:
        return None
    s = _EXT.sub("", raw.strip())
    plus = s.startswith("+")
    d = "".join(ch for ch in s if ch.isdigit())
    if not d or len(set(d)) == 1:
        return None
    if plus:
        if not d.startswith("91"):
            return "+" + d if 8 <= len(d) <= 15 else None  # a foreign number, dialled as written
        rest = d[2:]
    elif d.startswith("0091"):
        rest = d[4:]
    elif len(d) == 12 and d.startswith("91"):
        rest = d[2:]
    elif d.startswith("0"):
        rest = d[1:]  # trunk prefix before an area code or a mobile number
    else:
        rest = d
    if rest.startswith(("1800", "1860")) and 10 <= len(rest) <= 11:
        return rest
    if 3 <= len(rest) <= 5 and rest[0] == "1" and not plus:
        return rest
    if len(rest) == 10 and rest[0] != "0" and len(set(rest)) > 1:
        return "+91" + rest
    return None


def first_dialable(raw: str | None) -> str | None:
    """The first dialable number in a tag that may hold several ("a; b", "a, b", "a / b")."""
    for part in _SPLIT.split(raw or ""):
        if (n := dialable(part)) is not None:
            return n
    return None


PHONE_TAGS = ("emergency:phone", "phone", "contact:phone", "contact:mobile", "mobile")


def phone_of(tags: dict) -> tuple[str | None, str | None]:
    """(text as tagged, dialable number). The first tag with a dialable number wins; otherwise the first text."""
    shown = None
    for k in PHONE_TAGS:
        v = tags.get(k)
        if not v:
            continue
        shown = shown or v.split(";")[0].strip()
        if (n := first_dialable(v)) is not None:
            return v.split(";")[0].strip(), n
    return shown, None


def kind_of(tags: dict) -> str:
    if tags.get("emergency") == "ambulance_station":
        return "ambulance"
    if tags.get("amenity") == "clinic":
        return "clinic"
    return "hospital"


def score(p: dict) -> float:
    """Lower is better: distance with a head start for an ambulance station or an emergency department."""
    return (p["distance_km"] - (AMBULANCE_HEAD_START_KM if p["kind"] == "ambulance" else 0)
            - (EMERGENCY_DEPT_HEAD_START_KM if p["emergency_dept"] else 0))


def parse_overpass(data: dict, lat: float, lon: float) -> list[dict]:
    """Places from an Overpass answer, best first. Unnamed hospitals are skipped; an unnamed ambulance station
    is kept as "Ambulance station" because its number still helps."""
    out, seen = [], set()
    for el in data.get("elements", []):
        tags = el.get("tags") or {}
        la = el.get("lat") if el.get("lat") is not None else (el.get("center") or {}).get("lat")
        lo = el.get("lon") if el.get("lon") is not None else (el.get("center") or {}).get("lon")
        if la is None or lo is None:
            continue
        kind = kind_of(tags)
        name = (tags.get("name:en") or tags.get("name") or "").strip()
        if not name:
            if kind != "ambulance":
                continue
            name = "Ambulance station"
        key = (name.lower(), round(la, 2), round(lo, 2)) if kind == "ambulance" else name.lower()
        if key in seen:
            continue
        seen.add(key)
        shown, dial = phone_of(tags)
        out.append({"name": name, "kind": kind, "phone": shown, "dial": dial,
                    "lat": la, "lon": lo, "distance_km": round(km(lat, lon, la, lo), 1),
                    "emergency_dept": tags.get("emergency") == "yes",
                    "address": ", ".join(x for x in (tags.get("addr:street"), tags.get("addr:city")) if x) or None,
                    "source": "openstreetmap", "checked": False, "reported_dead": False})
    # nearest first, with the head starts; among equals a place you can call comes first
    out.sort(key=lambda p: (score(p), p["dial"] is None))
    return out


def mark_reports(places: list[dict], reports: dict[str, tuple[int, int]]) -> None:
    """reports: dialled number -> (people who said it did not connect, people who said it did)."""
    for p in places:
        fails, oks = reports.get(p.get("dial") or "", (0, 0))
        p["reported_dead"] = fails >= DEAD_MIN_REPORTS and fails > oks


def pick_best(places: list[dict]) -> dict | None:
    """The one place for the big button, or None (then 108 goes first)."""
    ok = [p for p in places if p.get("dial") and not p.get("reported_dead") and p["distance_km"] <= BEST_MAX_KM
          and p["dial"] not in NATIONAL]
    return min(ok, key=score) if ok else None


def overpass_query(lat: float, lon: float, radius: int) -> str:
    around = f"(around:{radius},{lat},{lon})"
    return (f'[out:json][timeout:8];(nwr["amenity"="hospital"]{around};'
            f'nwr["healthcare"="hospital"]{around};'
            f'nwr["amenity"="clinic"]["emergency"="yes"]{around};'
            f'nwr["emergency"="ambulance_station"]{around};);out center tags 60;')
