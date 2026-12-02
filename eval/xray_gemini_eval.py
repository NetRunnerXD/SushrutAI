"""Calibrates gemini_xray.SHOW_AT / LIKELY_AT: how often the Gemini vision model reports a finding on normal films
(false alarms) and how often it finds the real one on abnormal films, at each confidence cutoff.

    cd services/api && .venv/Scripts/python ../../eval/xray_gemini_eval.py [--n 40] [--rescore]

Data: Kermany chest X-rays (test split: 0 = normal, 1 = pneumonia) and a FracAtlas sample (Fractured /
Non_fractured). A normal film is a false alarm at cutoff c when any finding (devices aside) has confidence >= c.
An abnormal film is detected at c when a finding of the right kind (lung_opacity for pneumonia, fracture for
fractures) has confidence >= c. Raw reads are cached in eval/reports/xray_gemini_raw.json; --rescore reuses them.
Boxes are not scored: neither set has doctors' boxes.
"""
from __future__ import annotations

import argparse
import asyncio
import io
import json
import random
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "services" / "api"))

RAW = ROOT / "eval" / "reports" / "xray_gemini_raw.json"  # v1; other versions get their own files
OUT = ROOT / "eval" / "reports" / "xray_gemini.json"
TARGET = {"pneumonia": {"lung_opacity", "edema"}, "fracture": {"fracture", "dislocation"}}
CUTOFFS = list(range(50, 100, 5))


def cases(n: int) -> list[dict]:
    import pyarrow.parquet as pq

    rng = random.Random(7)
    rows = pq.read_table(ROOT / "data/eval/cxr_kermany/test.parquet").to_pylist()
    out = []
    for label, kind in ((0, "normal_chest"), (1, "pneumonia")):
        pick = rng.sample([i for i, r in enumerate(rows) if r["label"] == label], n)
        out += [{"id": f"kermany/{i}", "kind": kind, "bytes": rows[i]["image"]["bytes"]} for i in pick]
    base = ROOT / "data/eval/fracatlas_sample"
    for folder, kind in (("Non_fractured", "normal_bone"), ("Fractured", "fracture")):
        files = sorted((base / folder).glob("*.jpg"))
        out += [{"id": f"fracatlas/{folder}/{p.name}", "kind": kind, "path": p} for p in rng.sample(files, n)]
    rng.shuffle(out)  # classes interleaved, so a run cut short (free-tier quota) is still balanced; reads are cached
    return out


async def read_all(items: list[dict], raw: dict, version: str) -> None:
    from PIL import Image, ImageOps

    from app.vision import gemini_xray as gx

    todo = [c for c in items if c["id"] not in raw]
    fails = 0
    for i, c in enumerate(todo, 1):
        if fails >= 3:  # quota spent: stop, the cache keeps what was read
            print("3 errors in a row: stopping. Re-run later to continue.", flush=True)
            break
        data = c["bytes"] if "bytes" in c else c["path"].read_bytes()
        img = ImageOps.exif_transpose(Image.open(io.BytesIO(data))).convert("RGB")
        t0 = time.time()
        try:
            r, model, _ms = await gx.read(img, version=version)
        except Exception as e:  # noqa: BLE001
            print(f"[{i}/{len(todo)}] {c['id']}: ERROR {str(e)[:80]}", flush=True)
            fails += 1
            continue
        fails = 0
        s = time.time() - t0
        fs = [(f.get("category"), f.get("confidence")) for f in r.get("findings") or []]
        print(f"[{i}/{len(todo)}] {c['kind']:<12} {r.get('modality')} {s:.1f}s {fs}", flush=True)
        raw[c["id"]] = {"kind": c["kind"], "model": model, "s": round(s, 2), "read": r}
        RAW.write_text(json.dumps(raw, indent=1), encoding="utf-8")


def score(raw: dict) -> dict:
    def confs(read, cats=None):
        return [int(f.get("confidence") or 0) for f in read.get("findings") or []
                if f.get("category") != "device" and (cats is None or f.get("category") in cats)]

    out = {"cutoffs": {}, "n": {}, "modality_ok": {}}
    for kind in ("normal_chest", "pneumonia", "normal_bone", "fracture"):
        rs = [v for v in raw.values() if v["kind"] == kind]
        out["n"][kind] = len(rs)
        want = {"normal_chest": "chest_xray", "pneumonia": "chest_xray"}.get(kind, "other_xray")
        out["modality_ok"][kind] = sum(v["read"].get("modality") == want for v in rs)
    for c in CUTOFFS:
        row = {}
        for kind in ("normal_chest", "normal_bone"):
            rs = [v for v in raw.values() if v["kind"] == kind]
            row[f"false_alarm_{kind}_pct"] = round(100 * sum(max(confs(v["read"]), default=0) >= c for v in rs) / len(rs), 1) if rs else None
        for kind, cats in (("pneumonia", TARGET["pneumonia"]), ("fracture", TARGET["fracture"])):
            rs = [v for v in raw.values() if v["kind"] == kind]
            row[f"detect_{kind}_pct"] = round(100 * sum(max(confs(v["read"], cats), default=0) >= c for v in rs) / len(rs), 1) if rs else None
        out["cutoffs"][c] = row
    ss = sorted(v["s"] for v in raw.values())
    out["median_s"], out["max_s"] = (ss[len(ss) // 2], ss[-1]) if ss else (None, None)
    return out


async def main(n: int, rescore: bool, version: str):
    global RAW, OUT
    if version != "v1":
        RAW, OUT = (p.with_name(p.stem + f"_{version}.json") for p in (RAW, OUT))
    RAW.parent.mkdir(exist_ok=True)
    raw = json.loads(RAW.read_text(encoding="utf-8")) if RAW.exists() else {}
    if not rescore:
        await read_all(cases(n), raw, version)
    res = score(raw)
    print(json.dumps(res, indent=2))
    OUT.write_text(json.dumps(res, indent=2), encoding="utf-8")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=40, help="films per class")
    ap.add_argument("--rescore", action="store_true")
    ap.add_argument("--version", default="v1", help="prompt version in app/vision/gemini_xray.py VERSIONS")
    a = ap.parse_args()
    asyncio.run(main(a.n, a.rescore, a.version))
