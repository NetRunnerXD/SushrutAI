"""Save the official Jan Aushadhi Kendra list for the "nearest Kendra" lookup.

    python -m app.pipelines.kendras fetch [--state NAME ...]   # from PMBI's Locate Kendra service (all states)
    python -m app.pipelines.kendras from-file <file.json|csv>  # a list saved by hand from the Locate Kendra page
    python -m app.pipelines.kendras info                       # what the saved list holds

Writes services/api/catalogue/janaushadhi/kendras.json, which the API reads at start (no database table).

`fetch` uses the same public service the official page https://janaushadhi.gov.in/locate-kendra calls in the
browser: a guest token, the list of states, then every Kendra of each state. It is not a documented API, so it may
change; when it does, save the list from the page and use `from-file`. Run it where janaushadhi.gov.in can be
reached, about once a month (new Kendras open every week). Only open Kendras with a usable map position are kept.
The Kendra owner's personal name is not saved.
"""
from __future__ import annotations

import argparse
import csv
import json
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

from app.medicine import kendras as kmod

OUT = Path(__file__).resolve().parents[2] / "catalogue" / "janaushadhi" / "kendras.json"
BASE = "https://janaushadhi.gov.in:8443/"
HEADERS = {"User-Agent": "SushrutAI/1.0 (health app; Kendra list refresh)", "Origin": "https://janaushadhi.gov.in",
           "Referer": "https://janaushadhi.gov.in/locate-kendra"}


def _now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%d")


def fetch(states: list[str] | None = None) -> list[kmod.Kendra]:
    import httpx

    with httpx.Client(timeout=90, headers=HEADERS) as c:
        tok = c.get(BASE + "auth/generateGuestToken").json().get("responseBody")
        if not tok:
            raise SystemExit("The Kendra service gave no guest token: save the list from the page and use from-file.")
        c.headers.update({"Authorization": f"Bearer {tok}", "Content-Type": "application/json"})
        body = c.get(BASE + "api/kendra/getAllStateOfIndia").json()
        all_states = (body.get("responseBody") or {}).get("data") or body.get("data") or []
        want = {s.lower() for s in states} if states else None
        rows: list[kmod.Kendra] = []
        for st in all_states:
            name = str(st.get("stateNameInEnglish") or "")
            if want and name.lower() not in want:
                continue
            r = c.post(BASE + "api/v1/website/getAllKendraByStateDistrict",
                       json={"pageIndex": 0, "pageSize": 0, "stateId": str(st.get("stateCode")), "districtId": None,
                             "pinCode": 0, "storeCode": ""})
            r.raise_for_status()
            raw = (r.json().get("responseBody") or {}).get("addKendraResponseList") or []
            kept = [k for k in (kmod.from_pmbi(x) for x in raw) if k]
            print(f"{name}: {len(raw)} listed, {len(kept)} open with a map position", file=sys.stderr)
            rows += kept
            time.sleep(1)  # one state at a time, gently
    return rows


def from_file(path: Path) -> list[kmod.Kendra]:
    if path.suffix.lower() == ".json":
        data = json.loads(path.read_text(encoding="utf-8"))
        raw = (data.get("responseBody") or {}).get("addKendraResponseList") if isinstance(data, dict) else data
        raw = raw or (data.get("rows") if isinstance(data, dict) else None) or []
    else:
        with path.open(encoding="utf-8-sig", newline="") as f:
            raw = list(csv.DictReader(f))
        # common export headings -> the locator's own field names
        alias = {"kendra code": "storeCode", "store code": "storeCode", "address": "kendraAddress",
                 "pin code": "pinCode", "pincode": "pinCode", "district": "districtName", "state": "stateName",
                 "contact no": "contactNumber", "contact number": "contactNumber", "latitude": "latitude",
                 "longitude": "longitude"}
        raw = [{alias.get(k.strip().lower(), k): v for k, v in r.items()} for r in raw]
    return [k for k in (kmod.from_pmbi(x) for x in raw) if k]


def main(argv: list[str] | None = None) -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    f = sub.add_parser("fetch")
    f.add_argument("--state", action="append")
    ff = sub.add_parser("from-file")
    ff.add_argument("file", type=Path)
    sub.add_parser("info")
    a = ap.parse_args(argv)
    if a.cmd == "info":
        lst = kmod.load(OUT)
        print(f"{len(lst.rows)} Kendras, fetched {lst.fetched_at}" if lst else "No Kendra list saved yet.")
        return
    rows = fetch(a.state) if a.cmd == "fetch" else from_file(a.file)
    if not rows:
        raise SystemExit("No usable Kendras found: nothing saved.")
    note = None if a.cmd == "fetch" and not a.state else (
        f"Only {', '.join(a.state)}" if a.cmd == "fetch" else f"Saved by hand from {a.file.name}")
    kmod.save(OUT, rows, fetched_at=_now(), note=note)
    print(f"Saved {len(rows)} Kendras to {OUT}")


if __name__ == "__main__":
    main()
