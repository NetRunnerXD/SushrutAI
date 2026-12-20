"""Values that have got worse in each of the person's last three reports.

A flag is a nudge to show the doctor, never a diagnosis. It needs three readings from reports (a lab report, or a
reading taken at a clinic) on three different days, each one worse than the one before by more than the everyday
wobble of that test, and either the newest is outside the normal range or the whole change is large. Readings taken
at home are left out: they jump from day to day, so three in a row going up says little.

Pure Python (no database) so the rules can be tested offline. Points are passed newest first, as record_lookup
loads them.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Any

# Which way is worse for each measure (record_lookup.MEASURES keys). "both" means moving further outside the range
# either way (thyroid). Measures not listed are never flagged: weight, pulse and temperature have no single worse
# direction across a year of reports.
WORSE: dict[str, str] = {
    "hba1c": "up", "glucose_f": "up", "glucose_pp": "up", "glucose_r": "up", "bp": "up",
    "chol": "up", "ldl": "up", "tg": "up", "creat": "up", "uric": "up",
    "hdl": "down", "hb": "down", "vitd": "down", "b12": "down", "plt": "down", "spo2": "down",
    "tsh": "both",
}

# The smallest step that counts as a real change, per measure, in its usual unit. A lab's own repeat on the same blood
# can differ by about this much, so smaller steps are not called a trend.
MIN_STEP: dict[str, float] = {
    "hba1c": 0.2, "glucose_f": 5, "glucose_pp": 8, "glucose_r": 8, "bp": 4,
    "chol": 8, "ldl": 8, "tg": 15, "creat": 0.1, "uric": 0.3,
    "hdl": 3, "hb": 0.4, "vitd": 2, "b12": 30, "plt": 15, "spo2": 1, "tsh": 0.4,
}
REPORT_SOURCES = ("lab", "clinic")
BIG_CHANGE = 0.10  # a 10% move across the three reports is worth a word even inside the normal range


@dataclass
class Reading:
    at: Any            # date or datetime
    value: float
    value2: float | None = None   # diastolic, for BP
    source: str = "lab"


def _day(x: Any) -> Any:
    return x.date() if hasattr(x, "date") and callable(x.date) else x


def report_readings(points: list[Any]) -> list[Reading]:
    """One reading per day from reports only, newest first. Takes record_lookup.Point-like objects."""
    out: list[Reading] = []
    seen: set = set()
    for p in points:
        if getattr(p, "source", "lab") not in REPORT_SOURCES:
            continue
        d = _day(p.at)
        if d in seen:
            continue
        seen.add(d)
        out.append(Reading(at=p.at, value=float(p.value), value2=getattr(p, "value2", None), source=p.source))
    return out


def _outside(v: float, rng: tuple | None, way: str) -> bool:
    if not rng:
        return False
    lo, hi = rng
    if way == "up":
        return hi is not None and v > hi
    if way == "down":
        return lo is not None and v < lo
    return (hi is not None and v > hi) or (lo is not None and v < lo)


def _distance(v: float, rng: tuple | None) -> float:
    """How far outside the range (0 inside)."""
    if not rng:
        return 0.0
    lo, hi = rng
    if hi is not None and v > hi:
        return v - hi
    if lo is not None and v < lo:
        return lo - v
    return 0.0


def worsening(key: str, points: list[Any], rng: tuple | None, rng2: tuple | None = None) -> dict | None:
    """The flag for one measure, or None. points: newest first (any source; home readings are dropped here)."""
    way = WORSE.get(key)
    if not way:
        return None
    reads = report_readings(points)[:3]
    if len(reads) < 3:
        return None
    oldest_first = list(reversed(reads))
    step = MIN_STEP.get(key, 0.0)
    vals = [r.value for r in oldest_first]
    if way == "both":
        dist = [_distance(v, rng) for v in vals]
        if not all(b - a >= step for a, b in zip(dist, dist[1:])) or dist[-1] <= 0:
            return None
        direction = "up" if rng and rng[1] is not None and vals[-1] > rng[1] else "down"
        outside = True
    else:
        sign = 1 if way == "up" else -1
        steps_ok = all(sign * (b - a) >= step for a, b in zip(vals, vals[1:]))
        if key == "bp" and not steps_ok:
            # BP counts as worse when either number climbs in every report
            v2 = [r.value2 for r in oldest_first]
            steps_ok = None not in v2 and all(b - a >= step for a, b in zip(v2, v2[1:]))  # type: ignore[operator]
        if not steps_ok:
            return None
        direction = way
        outside = _outside(vals[-1], rng, way) or (
            key == "bp" and oldest_first[-1].value2 is not None and _outside(oldest_first[-1].value2, rng2, "up"))
        total = abs(vals[-1] - vals[0]) / abs(vals[0]) if vals[0] else 0
        if not outside and total < BIG_CHANGE:
            return None
    return {
        "measure": key, "direction": direction, "outside_range": outside,
        "points": [{"at": _day(r.at).isoformat(), "value": r.value,
                    **({"value2": r.value2} if r.value2 is not None else {})} for r in oldest_first],
    }


def sentence(flag: dict, label: str, unit: str) -> str:
    """One plain sentence for the model and the visit sheet, from the flag's own numbers."""
    def v(p: dict) -> str:
        n = p["value"]
        s = f"{n:g}"
        return f"{s}/{p['value2']:g}" if p.get("value2") is not None else s
    path = " → ".join(v(p) for p in flag["points"])
    word = "gone up" if flag["direction"] == "up" else "gone down"
    where = "and is now outside the normal range" if flag["outside_range"] else "though it is still in the normal range"
    return f"{label} has {word} in each of the last 3 reports ({path} {unit}), {where}."
