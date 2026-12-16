"""Writes the shared golden file for nearby-help rules (Python and Kotlin must agree).

Usage: python eval/gen_nearby_golden.py services/api apps/android/domain/clinical/src/test/resources/golden/nearby.jsonl
"""
import json, sys
sys.path.insert(0, sys.argv[1])
from app.emergency_help import first_dialable, parse_overpass, pick_best, mark_reports
out = sys.argv[2]
phones = ["+91 22 1234 5678", "022 2345 6789", "022-23456789", "9830012345", "+91-98300 12345", "09830012345",
          "919830012345", "0091 9830012345", "1800 123 4567", "1800-180-1104", "1066", "108", "2345 6789",
          "0000000000", "+91 0000000000", "033 2357 6000; 033 2357 6001", "98300 12345, 033 2357 6000",
          "033 2357 6000 / 9830012345", "033 2357 6000 ext 23", "+44 20 7946 0958", "abc", "", "12345678901234567",
          "+91 98300 1234", "1860 500 1066", "080 4612 3456 or 080 4612 3457", "+91 674 239 1234", "011-26588500"]
lines = [{"phone": p, "dial": first_dialable(p)} for p in phones]
H = {"amenity": "hospital"}
def node(lat, lon, **tags): return {"type": "node", "lat": lat, "lon": lon, "tags": tags}
cases = [
 ("ambulance station beats a slightly nearer hospital", 22.570, 88.360, [
   node(22.575, 88.360, amenity="hospital", name="Near Hospital", phone="033 2357 6000"),
   node(22.580, 88.362, emergency="ambulance_station", name="City Ambulance", phone="9830012345")], {}),
 ("place with no dialable number never gets the button", 22.570, 88.360, [
   node(22.571, 88.360, amenity="hospital", name="No Phone Hospital"),
   node(22.572, 88.361, amenity="hospital", name="Local Only", phone="2357 6000"),
   node(22.600, 88.380, amenity="hospital", name="Far With Phone", phone="+91 33 2357 6001")], {}),
 ("emergency department head start", 19.076, 72.877, [
   node(19.080, 72.877, amenity="hospital", name="Plain Hospital", phone="022 2345 6789"),
   {"type": "way", "center": {"lat": 19.085, "lon": 72.878}, "tags": {"amenity": "hospital", "name": "ER Hospital", "emergency": "yes", "phone": "022 2345 6790"}}], {}),
 ("nothing within 25 km: no big button", 26.0, 80.0, [
   node(26.30, 80.0, amenity="hospital", name="District Hospital", phone="0512 2345678")], {}),
 ("reported dead number loses the button", 12.97, 77.59, [
   node(12.971, 77.59, amenity="hospital", name="Stale Number Hospital", phone="080 4612 3456"),
   node(12.980, 77.59, amenity="hospital", name="Good Number Hospital", phone="080 4612 3457")], {"+918046123456": [3, 1]}),
 ("two reports are not enough", 12.97, 77.59, [
   node(12.971, 77.59, amenity="hospital", name="Stale Number Hospital", phone="080 4612 3456"),
   node(12.980, 77.59, amenity="hospital", name="Good Number Hospital", phone="080 4612 3457")], {"+918046123456": [2, 0]}),
 ("unnamed hospital skipped, unnamed ambulance kept, duplicate name dropped", 28.61, 77.21, [
   node(28.611, 77.21, amenity="hospital"),
   node(28.612, 77.21, emergency="ambulance_station", phone="011-26588500"),
   node(28.613, 77.21, amenity="hospital", name="AIIMS", **{"name:en": "AIIMS New Delhi"}, phone="011-26588500"),
   node(28.614, 77.21, amenity="hospital", name="AIIMS New Delhi", phone="011-26588700")], {}),
 ("emergency:phone preferred over phone; clinic kind", 23.02, 72.57, [
   node(23.021, 72.57, amenity="clinic", emergency="yes", name="Care Clinic", phone="079 2345 6789", **{"emergency:phone": "1800 233 1111"})], {}),
 ("hospital whose number is 108 is listed but not the button", 25.0, 85.0, [
   node(25.001, 85.0, amenity="hospital", name="PHC", phone="108")], {}),
]
for note, lat, lon, els, reports in cases:
    places = parse_overpass({"elements": els}, lat, lon)
    mark_reports(places, {k: tuple(v) for k, v in reports.items()})
    b = pick_best(places)
    lines.append({"note": note, "lat": lat, "lon": lon, "overpass": {"elements": els}, "reports": reports,
                  "places": [[p["name"], p["kind"], p["dial"], p["distance_km"], p["emergency_dept"], p["reported_dead"]] for p in places],
                  "best": b["name"] if b else None})
with open(out, "w") as f:
    for l in lines: f.write(json.dumps(l, ensure_ascii=False) + "\n")
