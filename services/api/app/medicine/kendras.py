"""The nearest Jan Aushadhi Kendras (PMBJP medicine shops) to the person.

Two sources, in this order:

1. the official Kendra list of PMBI (Pharmaceuticals & Medical Devices Bureau of India), as its "Locate Kendra" page
   gives it: each Kendra's code, address, PIN code, phone and map position. It is saved in
   catalogue/janaushadhi/kendras.json by `python -m app.pipelines.kendras fetch` (or `from-file` for a list saved
   by hand) and read here. The distance is worked out on the server, so the person's location goes nowhere else.
2. when that file is missing, OpenStreetMap: shops mapped with a Jan Aushadhi name near the person (Overpass API,
   location rounded to about 100 m first, the same way the emergency list does it). OSM covers far fewer Kendras
   than the official list, and the page says which source a result came from.

Pure Python apart from loading the file, so the rules can be tested offline.
"""
from __future__ import annotations

import json
import math
import re
from dataclasses import asdict, dataclass
from pathlib import Path

SOURCE_PMBI = "PMBI Kendra list (janaushadhi.gov.in, Locate Kendra)"
SOURCE_PMBI_URL = "https://janaushadhi.gov.in/locate-kendra"
SOURCE_OSM = "OpenStreetMap contributors (ODbL)"
SOURCE_OSM_URL = "https://www.openstreetmap.org/copyright"
INDIA = (6.0, 37.5, 68.0, 97.5)  # lat min/max, lon min/max: rows outside are typing errors in the source
MAX_KM = 60.0
_PIN = re.compile(r"^[1-9]\d{5}$")
_NAME = re.compile(r"jan\s*-?\s*aushadh|janaushadh|pmbj|जन\s*औषधि|জন\s*ঔষধি", re.I)


@dataclass
class Kendra:
    code: str
    name: str
    address: str
    district: str | None
    state: str | None
    pin: str | None
    lat: float
    lon: float
    phone: str | None = None


def km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def _in_india(lat: float, lon: float) -> bool:
    return INDIA[0] <= lat <= INDIA[1] and INDIA[2] <= lon <= INDIA[3]


def _clean(v: object) -> str:
    return re.sub(r"\s+", " ", str(v or "")).strip()


def from_pmbi(raw: dict) -> Kendra | None:
    """One row of the PMBI locator's JSON (addKendraResponseList) -> Kendra, or None when it is closed or unusable.
    The Kendra owner's personal name (contactPerson) is not kept."""
    if raw.get("status", 1) not in (1, "1", True):
        return None
    code = _clean(raw.get("storeCode") or raw.get("kendraCode") or raw.get("code")).upper()
    try:
        lat, lon = float(raw.get("latitude") or raw.get("lat")), float(raw.get("longitude") or raw.get("lon"))
    except (TypeError, ValueError):
        return None
    if not code or not _in_india(lat, lon):
        return None
    pin = _clean(raw.get("pinCode") or raw.get("pin"))
    phone = re.sub(r"[^\d+]", "", _clean(raw.get("contactNumber") or raw.get("phone"))) or None
    if phone and len(phone.lstrip("+")) < 8:
        phone = None
    district = _clean(raw.get("districtName") or raw.get("district")).title() or None
    state = _clean(raw.get("stateName") or raw.get("state")).title() or None
    address = _clean(raw.get("kendraAddress") or raw.get("address")) or ", ".join(x for x in (district, state) if x)
    return Kendra(code=code, name=f"Jan Aushadhi Kendra {code}", address=address, district=district, state=state,
                  pin=pin if _PIN.match(pin) else None, lat=round(lat, 6), lon=round(lon, 6), phone=phone)


@dataclass
class KendraList:
    rows: list[Kendra]
    fetched_at: str | None
    source: str = SOURCE_PMBI
    source_url: str = SOURCE_PMBI_URL


def load(path: Path) -> KendraList | None:
    if not path.exists():
        return None
    data = json.loads(path.read_text(encoding="utf-8"))
    rows = [Kendra(**r) for r in data.get("rows", [])]
    return KendraList(rows=rows, fetched_at=data.get("fetched_at"), source=data.get("source") or SOURCE_PMBI,
                      source_url=data.get("source_url") or SOURCE_PMBI_URL) if rows else None


def save(path: Path, rows: list[Kendra], *, fetched_at: str, note: str | None = None) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    rows = sorted({k.code: k for k in rows}.values(), key=lambda k: k.code)  # one row per Kendra code
    path.write_text(json.dumps({"source": SOURCE_PMBI, "source_url": SOURCE_PMBI_URL, "fetched_at": fetched_at,
                                "note": note, "count": len(rows), "rows": [asdict(k) for k in rows]},
                               ensure_ascii=False, indent=0), encoding="utf-8")


def nearest(rows: list[Kendra], lat: float, lon: float, n: int = 3, max_km: float = MAX_KM) -> list[dict]:
    # a cheap box first: one degree of latitude is about 111 km
    box = max_km / 111.0
    near = [k for k in rows if abs(k.lat - lat) <= box and abs(k.lon - lon) <= box / max(0.2, math.cos(math.radians(lat)))]
    scored = sorted(((km(lat, lon, k.lat, k.lon), k) for k in near), key=lambda x: x[0])
    return [{**asdict(k), "distance_km": round(d, 1)} for d, k in scored if d <= max_km][:n]


def osm_query(lat: float, lon: float, radius_m: int) -> str:
    around = f"(around:{radius_m},{lat},{lon})"
    pat = "jan ?-?aushadh|janaushadh|pmbj|जन औषधि"
    return (f'[out:json][timeout:8];(nwr["amenity"="pharmacy"]["name"~"{pat}",i]{around};'
            f'nwr["healthcare"="pharmacy"]["name"~"{pat}",i]{around};'
            f'nwr["shop"="chemist"]["name"~"{pat}",i]{around};);out center tags 40;')


def from_osm(data: dict, lat: float, lon: float, n: int = 3) -> list[dict]:
    out, seen = [], set()
    for el in data.get("elements", []):
        tags = el.get("tags") or {}
        name = tags.get("name:en") or tags.get("name") or ""
        if not _NAME.search(name) and not _NAME.search(tags.get("brand", "")):
            continue
        la = el.get("lat") or (el.get("center") or {}).get("lat")
        lo = el.get("lon") or (el.get("center") or {}).get("lon")
        if la is None or lo is None or (round(la, 4), round(lo, 4)) in seen:
            continue
        seen.add((round(la, 4), round(lo, 4)))
        phone = next((tags[k] for k in ("phone", "contact:phone", "contact:mobile", "mobile") if tags.get(k)), None)
        out.append({"code": tags.get("ref") or "", "name": name, "lat": la, "lon": lo,
                    "address": ", ".join(x for x in (tags.get("addr:housenumber"), tags.get("addr:street"),
                                                     tags.get("addr:city") or tags.get("addr:place")) if x) or None,
                    "district": tags.get("addr:district"), "state": tags.get("addr:state"),
                    "pin": tags.get("addr:postcode"), "phone": phone.split(";")[0].strip() if phone else None,
                    "opening_hours": tags.get("opening_hours") or None,
                    "distance_km": round(km(lat, lon, la, lo), 1)})
    return sorted(out, key=lambda k: k["distance_km"])[:n]


_DAYS = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"]
_RULE = re.compile(r"^\s*(?:(?P<days>[A-Z][a-z](?:\s*[-,]\s*[A-Z][a-z])*)\s+)?(?P<spans>(?:\d{1,2}:\d{2}-\d{1,2}:\d{2}"
                   r"(?:\s*,\s*)?)+|off|closed)\s*$", re.I)


def _day_set(spec: str | None) -> set[int]:
    if not spec:
        return set(range(7))
    out: set[int] = set()
    for part in re.split(r"\s*,\s*", spec):
        ends = [x.strip().capitalize() for x in part.split("-")]
        if any(e not in _DAYS for e in ends):
            raise ValueError(part)
        a, b = _DAYS.index(ends[0]), _DAYS.index(ends[-1])
        out |= set(range(a, b + 1)) if a <= b else set(range(a, 7)) | set(range(0, b + 1))
    return out


def open_status(opening_hours: str | None, weekday: int, hhmm: str) -> dict | None:
    """Whether a Kendra is open now, from OpenStreetMap's opening_hours, for the common simple forms
    ("Mo-Sa 09:00-21:00; Su off", "09:00-21:00", "24/7"). {"open": bool, "until": "21:00"} or, when closed,
    {"open": False, "opens": "09:00" (today, if later)}. None when the hours are missing or written in a form this
    does not read, so nothing is guessed."""
    if not opening_hours:
        return None
    oh = opening_hours.strip()
    if oh == "24/7":
        return {"open": True, "until": None, "always": True}
    now = int(hhmm[:2]) * 60 + int(hhmm[3:5])
    today: list[tuple[int, int]] | None = None
    try:
        for rule in [r for r in oh.split(";") if r.strip()]:
            m = _RULE.match(rule)
            if not m:
                return None
            if weekday in _day_set(m.group("days")):
                spans = m.group("spans")
                today = [] if spans.lower() in ("off", "closed") else [
                    (int(a[:a.index(":")]) * 60 + int(a[-2:]), int(b[:b.index(":")]) * 60 + int(b[-2:]))
                    for a, b in (x.strip().split("-") for x in spans.split(",") if x.strip())]
    except ValueError:
        return None
    if today is None:
        return None
    for a, b in today:
        if a <= now < b:
            return {"open": True, "until": f"{b // 60:02d}:{b % 60:02d}"}
    later = [a for a, _ in today if a > now]
    return {"open": False, "opens": f"{min(later) // 60:02d}:{min(later) % 60:02d}" if later else None}
