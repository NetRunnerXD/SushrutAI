"""Medicine-name matching: the three-band matcher (app/medicine/matcher.py) against the old single-score lookup.

No model calls and no network: it writes medicine names the way a handwriting reader gets them wrong (swapped look-
alike letters, a dropped or doubled letter, a missing strength, a 'Tab.' prefix, a hyphenated suffix) and checks
what each matcher does with them. Names that are NOT in the catalogue are mixed in, because the number that matters
most is how often a medicine the doctor did not write gets linked without asking.

    cd services/api
    python ../../eval/med_match_eval.py                       # test catalogue (golden/med_catalogue.tsv)
    python ../../eval/med_match_eval.py --catalogue db        # the products in the app's database (Jan Aushadhi …)
    python ../../eval/med_match_eval.py --no-baseline         # skip the old matcher (needs rapidfuzz + jellyfish)

Per line, for names in the catalogue:
  auto_right   linked without asking, to the right medicine
  auto_wrong   linked without asking, to another medicine          <- keep at or under 1%
  offered      not linked, but the right medicine is among the choices shown
  missed       not linked and not among the choices
For names not in the catalogue: auto_wrong is any link at all.
The old matcher links when its top score is 80 or more (ocr/pipeline.resolve_medicine at commit 1bcf2f5) and shows
its top 3, so "offered" means the right medicine is in its top 3.
Writes eval/reports/med_match.json.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import random
import re
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "services" / "api"))

from app.medicine import matcher as M  # noqa: E402

FIXTURE = ROOT / "apps/android/domain/clinical/src/test/resources/golden/med_catalogue.tsv"

# Indian medicine names that are NOT in the test catalogue, several of them one letter or one suffix away from a
# name that is ("Pantop" / "Pantocid", "Ondem MD" / "Ondem", "Dolo 500" made in a strength the catalogue lacks).
NOT_IN_CATALOGUE = [
    "Sinarest", "Okacet", "Nicip Plus", "Febrex Plus", "Mucinac 600", "Saridon", "Volini Gel", "Allercet", "Rinifol",
    "Supradyn", "Evion 400", "Lanol ER", "Nurokind Plus", "Gudcef 200", "Clavam 625", "Monocef", "Mahacef 200",
    "Benadryl Syrup", "Grilinctus Syrup", "Alex Syrup", "Defcort 6", "Pantop 40", "Rabekind 20", "Esoz 40",
    "Nexpro 40", "Telmikind 40", "Amlopres 5", "Glimisave M1", "Istamet 50/500", "Gemer 1", "Thyrox 50",
    "Calcimax Forte", "Becadexamin", "Ondem MD 4", "Dolo 500", "Taxim 1g Injection", "Azax 500", "Cipcal 500",
    "Lumerax 80", "Vomikind 4", "Rantac D", "Atarax 25", "Zyrtec", "Levolin Inhaler", "Seroflo 250", "Metpure XL 25",
    "Cardace 2.5", "Arkamin", "Minipress XL", "Revital H",
]

_LOOKALIKE = [("a", "o"), ("o", "a"), ("u", "v"), ("v", "u"), ("n", "h"), ("h", "n"), ("l", "i"), ("i", "l"),
              ("e", "c"), ("c", "e"), ("m", "rn"), ("rn", "m"), ("d", "cl"), ("in", "m"), ("t", "l"), ("r", "v"),
              ("g", "q"), ("s", "5"), ("b", "6"), ("z", "2")]


def corrupt(word: str, rng: random.Random, ops: int) -> str:
    w = word
    for _ in range(ops):
        kind = rng.choice(["lookalike", "lookalike", "drop", "double", "swap", "vowel", "truncate"])
        letters = [i for i, ch in enumerate(w) if ch.isalpha()]
        if len(letters) < 4:
            break
        i = rng.choice(letters[1:])  # the first letter is usually read right
        if kind == "lookalike":
            pairs = [(a, b) for a, b in _LOOKALIKE if a in w[1:]]
            if pairs:
                a, b = rng.choice(pairs)
                pos = [m.start() for m in re.finditer(re.escape(a), w) if m.start() > 0]
                p = rng.choice(pos)
                w = w[:p] + b + w[p + len(a):]
        elif kind == "drop":
            w = w[:i] + w[i + 1:]
        elif kind == "double":
            w = w[:i] + w[i] + w[i:]
        elif kind == "swap" and i + 1 < len(w) and w[i + 1].isalpha():
            w = w[:i] + w[i + 1] + w[i] + w[i + 2:]
        elif kind == "vowel" and w[i] in "aeiou":
            w = w[:i] + rng.choice([v for v in "aeiou" if v != w[i]]) + w[i + 1:]
        elif kind == "truncate" and len(w) > 6:
            w = w[:-1]
    return w


def written_forms(name: str, rng: random.Random, n: int) -> list[tuple[str, str, int]]:
    """(name as the reader returned it, strength field, number of letter errors), a few per catalogue name."""
    out = []
    base = re.sub(r"(?i)\b(tablets?|capsules?|ip|bp|usp)\b", " ", name)
    base = re.sub(r"\s+", " ", base).strip()
    for k in range(n):
        ops = [0, 1, 1, 2][k % 4]
        words = base.split()
        # brands: corrupt the name word; generics: corrupt the longest word
        target = max(range(len(words)), key=lambda j: len(words[j]) if words[j].isalpha() else 0)
        words[target] = corrupt(words[target], rng, ops)
        text = " ".join(words)
        strength = ""
        m = re.search(r"\d+(?:\.\d+)?\s*(?:mg|mcg|iu|k)?(?:\s*/\s*\d+\s*(?:mg)?)?", text, re.I)
        if m and rng.random() < 0.4:  # the reader sometimes puts the strength in its own field
            strength = m.group(0)
            text = (text[:m.start()] + text[m.end():]).strip()
        if rng.random() < 0.3:
            text = rng.choice(["Tab. ", "T. ", "Cap ", ""]) + text
        if rng.random() < 0.3:
            text = re.sub(r" ([A-Z]{1,3})\b", r"-\1", text, count=1)
        if rng.random() < 0.15 and strength == "":
            text = re.sub(r"\s*\d+(?:\.\d+)?\s*(mg|mcg|iu)?\s*$", "", text, flags=re.I)  # strength not written
        out.append((text, strength, ops))
    return out


def load_fixture() -> list[M.Entry]:
    return M.entries_from_tsv(FIXTURE.read_text(encoding="utf-8"))


async def load_db() -> list[M.Entry]:
    from sqlalchemy import select

    from app.db import SessionLocal, init_db
    from app.models import Product

    await init_db()
    async with SessionLocal() as db:
        rows = list(await db.scalars(select(Product)))
    return [M.entry_from_composition(p.id, p.name, p.composition, p.form or "", p.composition_key, p.source) for p in rows]


class Baseline:
    """The lookup used before this change: app/medicine/service.ProductIndex (fuzz.WRatio, digit fold, Metaphone of
    the first word), linking when the top score is 80+. Composition-exact bonuses from service.search are applied
    too, as there: a typed 'paracetamol 650' ranks products of exactly that composition first."""

    def __init__(self, entries: list[M.Entry]) -> None:
        from app.medicine.parse import parse_composition
        from app.medicine.service import ProductIndex, norm

        self.parse_composition, self.entries = parse_composition, entries
        self.idx = ProductIndex()
        self.idx.ids = [e.id for e in entries]
        self.idx.names = [norm(e.name) for e in entries]
        import jellyfish
        for i, n in enumerate(self.idx.names):
            first = n.split(" ")[0] if n else ""
            if first:
                self.idx.phon.setdefault(jellyfish.metaphone(first), []).append(i)
        self.idx.loaded = True
        self.by_id = {e.id: e for e in entries}

    def search(self, name: str, strength: str) -> list[tuple[M.Entry, float]]:
        q = f"{name} {strength}".strip()
        out = {pid: s for pid, s in self.idx.search(q, 10)}
        q_units = re.sub(r"(?i)(\d+(?:\.\d+)?)(?!\s*(?:mg|mcg|µg|g|gm|iu|ml|%|units?|\d))", r"\1mg", q)
        comp = self.parse_composition(q_units)
        if comp.ingredients and all(i.strength for i in comp.ingredients):
            for e in self.entries:
                if e.composition_key == comp.key:
                    out[e.id] = 100.0
        ranked = sorted(out.items(), key=lambda kv: -kv[1])
        return [(self.by_id[i], s) for i, s in ranked]


def strip_prefix(text: str) -> str:
    """What ocr/pipeline.py does to the reader's name before the lookup."""
    name = re.sub(r"(?i)^\s*(tab|tabs|cap|caps|syp|syr|syrup|inj|susp|suspension|sachet|oint|t|c)\b\.?\s*", "", text)
    return re.split(r"[:(]", name)[0].strip()


def run(entries: list[M.Entry], seed: int, per_name: int, baseline: bool) -> dict:
    rng = random.Random(seed)
    idx = M.MedicineIndex(entries)
    by_identity = {}
    for e in idx.entries:
        by_identity.setdefault(e.identity, e)
    cases = []
    for e in by_identity.values():
        for text, strength, ops in written_forms(e.name, rng, per_name):
            cases.append({"text": text, "strength": strength, "ops": ops, "truth": e.identity, "truth_name": e.name})
    for name in NOT_IN_CATALOGUE:
        for text, strength, ops in written_forms(name, rng, max(2, per_name // 2)):
            cases.append({"text": text, "strength": strength, "ops": ops, "truth": None, "truth_name": name})

    old = None
    if baseline:
        try:
            old = Baseline(idx.entries)
        except ImportError as e:
            print(f"Old matcher skipped ({e}); install the API's packages to compare.", file=sys.stderr)

    def blank() -> dict:
        return {"lines": 0, "auto_right": 0, "auto_wrong": 0, "offered": 0, "missed": 0}

    res = {"new": {"in_catalogue": blank(), "not_in_catalogue": blank(), "by_errors": {}},
           "old": {"in_catalogue": blank(), "not_in_catalogue": blank(), "by_errors": {}} if old else None}
    examples = {"new_wrong": [], "old_wrong": []}
    t_new = 0.0
    for c in cases:
        group = "in_catalogue" if c["truth"] else "not_in_catalogue"
        name = strip_prefix(c["text"])
        t0 = time.perf_counter()
        r = idx.match(name, c["strength"])
        t_new += time.perf_counter() - t0
        linked = r.accepted.entry.identity if r.accepted else None
        shown = [x.entry.identity for x in r.candidates]
        outcome = _outcome(c["truth"], linked, shown)
        _tally(res["new"], group, c["ops"], outcome)
        if outcome == "auto_wrong" and len(examples["new_wrong"]) < 25:
            examples["new_wrong"].append({"written": c["text"], "strength": c["strength"], "truth": c["truth_name"],
                                          "linked": r.accepted.entry.name})
        if old:
            hits = old.search(name, c["strength"])
            top = hits[0] if hits else None
            o_linked = top[0].identity if top and top[1] >= 80 else None
            o_shown = list(dict.fromkeys(h[0].identity for h in hits))[:3]
            o_out = _outcome(c["truth"], o_linked, o_shown)
            _tally(res["old"], group, c["ops"], o_out)
            if o_out == "auto_wrong" and len(examples["old_wrong"]) < 25:
                examples["old_wrong"].append({"written": c["text"], "strength": c["strength"], "truth": c["truth_name"],
                                              "linked": top[0].name})
    summary = {"catalogue_entries": len(idx.entries), "lines": len(cases), "seed": seed,
               "matcher": M.VERSION, "new_ms_per_line": round(1000 * t_new / max(1, len(cases)), 2),
               "new": _pct(res["new"]), "old": _pct(res["old"]) if old else None}
    return {"summary": summary, "counts": res, "examples": examples}


def _outcome(truth, linked, shown) -> str:
    if linked is not None:
        return "auto_right" if truth is not None and linked == truth else "auto_wrong"
    return "offered" if truth is not None and truth in shown else "missed"


def _tally(r: dict, group: str, ops: int, outcome: str) -> None:
    r[group]["lines"] += 1
    r[group][outcome] += 1
    if group == "in_catalogue":
        b = r["by_errors"].setdefault(str(ops), {"lines": 0, "auto_right": 0, "auto_wrong": 0, "offered": 0, "missed": 0})
        b["lines"] += 1
        b[outcome] += 1


def _pct(r: dict) -> dict:
    def p(d: dict) -> dict:
        n = d["lines"] or 1
        return {k: (round(100 * v / n, 1) if k != "lines" else v) for k, v in d.items()}
    inn, out = r["in_catalogue"], r["not_in_catalogue"]
    total = inn["lines"] + out["lines"]
    return {"wrong_auto_link_pct_all_lines": round(100 * (inn["auto_wrong"] + out["auto_wrong"]) / max(1, total), 2),
            "in_catalogue": p(inn), "not_in_catalogue": p(out),
            "in_catalogue_by_letter_errors": {k: p(v) for k, v in sorted(r["by_errors"].items())}}


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--catalogue", choices=["fixture", "db"], default="fixture")
    ap.add_argument("--seed", type=int, default=7)
    ap.add_argument("--per-name", type=int, default=8)
    ap.add_argument("--no-baseline", action="store_true")
    ap.add_argument("--out", type=Path, default=ROOT / "eval" / "reports" / "med_match.json")
    a = ap.parse_args()
    entries = load_fixture() if a.catalogue == "fixture" else asyncio.run(load_db())
    report = run(entries, a.seed, a.per_name, not a.no_baseline)
    report["summary"]["catalogue"] = a.catalogue
    a.out.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps(report["summary"], indent=2))
    print(f"Report: {a.out}")


if __name__ == "__main__":
    main()
