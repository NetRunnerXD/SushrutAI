"""Lab-report reading with the Gemini vision model: the earlier free-text transcript vs the structured read.

    cd services/api && .venv/Scripts/python ../../eval/labs_gemini_eval.py [--limit 25] [--reader structured|transcript|both]

Same data and scoring as reports_eval.py labs (MedOCR-Vision test split: printed Indian lab reports with a
ground-truth transcription). Per ground-truth row with a numeric result: found (fuzzy name >= 70), value exact,
printed range exact, high/low flag correct, mapped to LOINC; precision = matched / predicted rows.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import re
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "services" / "api"))
sys.path.insert(0, str(ROOT / "eval"))

from rapidfuzz import fuzz  # noqa: E402

from reports_eval import gt_rows  # noqa: E402


async def transcript_reader(img):
    from app.clinical.labs import parse_lab_report
    from app.llm import gemini_vision as gv
    from app.llm.providers import gemini
    from app.routers.reports import LAB_PROMPT

    res = await gemini().chat(gv.model(), [{"role": "user", "content": LAB_PROMPT}], images=[gv.image_b64(img, 1600)],
                              temperature=0.0, num_predict=1500)
    return parse_lab_report(res.text)


async def structured_reader(img):
    from app.clinical.labs import LAB_PROMPT_STRUCTURED, LAB_SCHEMA, LAB_SYSTEM, parse_lab_rows
    from app.llm import gemini_vision as gv

    raw, _m, _ms = await gv.read_json(LAB_PROMPT_STRUCTURED, gv.image_b64(img, 2400), LAB_SCHEMA, system=LAB_SYSTEM,
                                      max_tokens=8192)
    age = raw.get("patient_age_years") or None
    return parse_lab_rows(raw.get("tests") or [], sex=raw.get("patient_sex") or None, age_years=float(age) if age else None)


def score(gt, pred, tot):
    tot["pred"] += len(pred)
    used, found = set(), 0
    for g in gt:
        tot["gt"] += 1
        best, bs = None, 0.0
        for j, p in enumerate(pred):
            if j in used:
                continue
            s = fuzz.token_set_ratio(g["name"].lower(), p.test_name.lower())
            if s > bs:
                best, bs = j, s
        if best is None or bs < 70:
            continue
        used.add(best)
        p = pred[best]
        found += 1
        tot["found"] += 1
        tot["value_ok"] += int(p.value is not None and abs(p.value - g["value"]) < 1e-6)
        tot["loinc"] += int(bool(p.loinc_code))
        if g["lo"] is not None:
            tot["range_n"] += 1
            tot["range_ok"] += int(p.ref_low == g["lo"] and p.ref_high == g["hi"])
            exp = "L" if g["value"] < g["lo"] else "H" if g["value"] > g["hi"] else "N"
            tot["flag_n"] += 1
            tot["flag_ok"] += int(p.flag == exp)
    tot["matched"] += len(used)
    return found


async def main(limit: int, readers: list[str]):
    import pyarrow.parquet as pq

    from app.ocr.pipeline import load_image

    rows = [r for r in pq.read_table(ROOT / "data/eval/labs_medocr/test.parquet").to_pylist()
            if re.search(r"(?i)reference|ref\. range|biological ref|normal range", r["text"]) and "|" in r["text"]][:limit]
    fns = {"transcript": transcript_reader, "structured": structured_reader}
    tots = {k: {"gt": 0, "found": 0, "value_ok": 0, "range_ok": 0, "range_n": 0, "flag_ok": 0, "flag_n": 0, "loinc": 0,
                "pred": 0, "matched": 0, "errors": 0} for k in readers}
    lat = {k: [] for k in readers}
    for i, r in enumerate(rows, 1):
        gt = gt_rows(r["text"])
        if not gt:
            continue
        img = load_image(r["image"]["bytes"], "image/png")
        line = [f"[{i}/{len(rows)}] {len(gt)} rows"]
        for k in readers:
            t0 = time.time()
            try:
                pred = await fns[k](img)
            except Exception as e:  # noqa: BLE001
                tots[k]["errors"] += 1
                tots[k]["gt"] += len(gt)
                line.append(f"{k}: ERROR {str(e)[:60]}")
                continue
            lat[k].append(time.time() - t0)
            f = score(gt, pred, tots[k])
            line.append(f"{k}: {f}/{len(gt)} found, {len(pred)} parsed, {lat[k][-1]:.1f}s")
        print(" | ".join(line), flush=True)

    pct = lambda a, b: round(100 * a / b, 1) if b else None  # noqa: E731
    out = {}
    for k, t in tots.items():
        ls = sorted(lat[k])
        out[k] = {"recall_pct": pct(t["found"], t["gt"]), "precision_pct": pct(t["matched"], t["pred"]),
                  "value_exact_pct": pct(t["value_ok"], t["found"]), "range_exact_pct": pct(t["range_ok"], t["range_n"]),
                  "flag_correct_pct": pct(t["flag_ok"], t["flag_n"]), "loinc_pct": pct(t["loinc"], t["found"]),
                  "median_s": round(ls[len(ls) // 2], 1) if ls else None, "max_s": round(ls[-1], 1) if ls else None,
                  "counts": t}
    print(json.dumps(out, indent=2))
    (ROOT / "eval" / "reports").mkdir(exist_ok=True)
    (ROOT / "eval" / "reports" / "labs_gemini.json").write_text(json.dumps(out, indent=2), encoding="utf-8")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--limit", type=int, default=25)
    ap.add_argument("--reader", default="both", choices=["both", "structured", "transcript"])
    a = ap.parse_args()
    asyncio.run(main(a.limit, ["transcript", "structured"] if a.reader == "both" else [a.reader]))
