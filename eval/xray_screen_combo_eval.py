"""Chest films: does the local screening model (app/vision/screen.py) make a good second opinion for the Gemini
reader's mid-confidence lung findings? Reuses the cached Gemini reads (eval/reports/xray_gemini_raw[_v2].json) and
runs only the local model, so it costs no API calls.

    cd services/api && .venv/Scripts/python ../../eval/xray_screen_combo_eval.py [--version v2]

Rule tested at each (alone, with_screen) pair: a finding is shown when its confidence >= alone, or when it is
>= with_screen and the screening model flags the same kind of finding.
"""
from __future__ import annotations

import argparse
import asyncio
import io
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "services" / "api"))


async def main(version: str):
    import pyarrow.parquet as pq
    from PIL import Image

    from app.vision import gemini_xray as gx
    from app.vision.screen import screen

    raw_p = ROOT / "eval" / "reports" / ("xray_gemini_raw.json" if version == "v1" else f"xray_gemini_raw_{version}.json")
    raw = {k: v for k, v in json.loads(raw_p.read_text(encoding="utf-8")).items() if k.startswith("kermany/")}
    rows = pq.read_table(ROOT / "data/eval/cxr_kermany/test.parquet").to_pylist()
    cache_p = ROOT / "eval" / "reports" / "xray_screen_cache.json"
    cache = json.loads(cache_p.read_text(encoding="utf-8")) if cache_p.exists() else {}
    for i, k in enumerate(raw, 1):
        if k in cache:
            continue
        img = Image.open(io.BytesIO(rows[int(k.split("/")[1])]["image"]["bytes"])).convert("RGB")
        sc = await screen(img, "chest_xray")
        cache[k] = sorted({f["key"] for f in (sc or {}).get("flagged", [])})
        print(f"[{i}/{len(raw)}] {raw[k]['kind']:<12} screen: {cache[k]}", flush=True)
        cache_p.write_text(json.dumps(cache, indent=1), encoding="utf-8")

    def shown(v, flags, alone, with_screen):  # the same agreement rule as the app (gx.screen_agrees)
        return any(f.get("category") != "device" and (
            (c := int(f.get("confidence") or 0)) >= alone or (c >= with_screen and gx.screen_agrees(f, set(flags))))
            for f in v["read"].get("findings") or [])

    def lung(v, flags, alone, with_screen):
        return any(f.get("category") in ("lung_opacity", "edema") and (
            (c := int(f.get("confidence") or 0)) >= alone or (c >= with_screen and gx.screen_agrees(f, set(flags))))
            for f in v["read"].get("findings") or [])

    norm = [k for k, v in raw.items() if v["kind"] == "normal_chest"]
    pneu = [k for k, v in raw.items() if v["kind"] == "pneumonia"]
    out = {"version": version, "n_normal": len(norm), "n_pneumonia": len(pneu),
           "screen_alone": {"false_alarm_pct": round(100 * sum(bool(cache[k]) for k in norm) / len(norm), 1),
                            "detect_pct": round(100 * sum("Lung" in cache[k] for k in pneu) / len(pneu), 1)},
           "rules": {}}
    for alone in (85, 90, 95, 101):
        for ws in (60, 70, 80):
            out["rules"][f"alone{alone}_screen{ws}"] = {
                "false_alarm_pct": round(100 * sum(shown(raw[k], cache[k], alone, ws) for k in norm) / len(norm), 1),
                "detect_pct": round(100 * sum(lung(raw[k], cache[k], alone, ws) for k in pneu) / len(pneu), 1)}
    print(json.dumps(out, indent=2))
    (ROOT / "eval" / "reports" / f"xray_screen_combo_{version}.json").write_text(json.dumps(out, indent=2), encoding="utf-8")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", default="v2")
    asyncio.run(main(ap.parse_args().version))
