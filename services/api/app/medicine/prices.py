"""A price for every medicine, from official Indian sources only, and saying which.

Three kinds of price, in the order they are shown:

1. its own MRP: the Jan Aushadhi (PMBJP) "Product & MRP List" for Jan Aushadhi generics. No open, licensed list of
   brand MRPs exists, so brands have no own price here.
2. the government price cap (NPPA ceiling price, DPCO 2013): the most any shop may charge per tablet, capsule or ml
   of that salt, strength and dose form, plus GST. It is the legal top price of every brand of that medicine.
3. the same medicine at a Jan Aushadhi Kendra: the cheapest Jan Aushadhi product with the same salts, strengths,
   dose form and release type, with its MRP.

A medicine none of these reach gets status "none": the page says no official price is published for it and how to
check one (the strip's printed MRP, NPPA's Pharma Sahi Daam app).

Pure Python (no database) so it can be tested offline; app.medicine.service loads the indexes from the database.
"""
from __future__ import annotations

from dataclasses import dataclass, field

from app.medicine import nppa

JA_CREDIT = "Jan Aushadhi Product & MRP List, PMBI (Department of Pharmaceuticals)"
JA_URL = "https://janaushadhi.gov.in/product-portfolio/product-mrp-list"
PSD_URL = "https://pharmasahidaam.nppa.gov.in/"
GST_NOTE = "plus GST (5% on most medicines)"


@dataclass
class JaItem:
    id: str
    name: str
    form: str | None
    release: str | None
    mrp: float
    pack_size: float | None
    pack_unit: str | None
    per_unit: float | None


@dataclass
class PriceIndex:
    ja: dict[str, list[JaItem]] = field(default_factory=dict)
    caps: dict[str, list[nppa.CeilingRow]] = field(default_factory=dict)
    ja_date: str | None = None
    caps_date: str | None = None

    def add_ja(self, key: str, item: JaItem) -> None:
        self.ja.setdefault(key, []).append(item)

    def add_cap(self, row: nppa.CeilingRow) -> None:
        if row.usable and row.composition_key:
            self.caps.setdefault(row.composition_key, []).append(row)

    def ceiling_for(self, key: str, form: str | None, release: str | None) -> nppa.CeilingRow | None:
        rows = [r for r in self.caps.get(key, []) if nppa.form_matches(r.form, form)
                and nppa.release_matches(r.releases, release)]
        # several notifications can cover one formulation: the newest list wins, then the lower price
        return min(rows, key=lambda r: (r.list_name != "NLEM 2022", r.ceiling_inr), default=None)

    def generic_for(self, key: str, form: str | None, release: str | None) -> tuple[JaItem, bool] | None:
        """The cheapest Jan Aushadhi product of the same salts, strengths and dose form, and whether its release
        type matches too. A different release type (a gastro-resistant or dispersible tablet of the same salt and
        strength) is offered only when no exact match exists, and the page names the product so it is plain."""
        f, r = (form or "").upper(), (release or "IR").upper()
        same = [i for i in self.ja.get(key, []) if _same_form(f, (i.form or "").upper()) and i.mrp > 0]
        exact = [i for i in same if (i.release or "IR").upper() == r]
        pool, is_exact = (exact, True) if exact else (same, False)
        best = min(pool, key=lambda i: (i.per_unit is None, i.per_unit or i.mrp), default=None)
        return (best, is_exact) if best else None


def _same_form(a: str, b: str) -> bool:
    if a == b:
        return True
    liquids = {"SYP", "SUSP", "SOL"}
    return (a in liquids and b in liquids) or {a, b} <= {"TAB", "SL_TAB"}


def unit_word(form: str | None) -> str:
    f = (form or "").upper()
    return {"TAB": "tablet", "SL_TAB": "tablet", "VAG_TAB": "tablet", "CAP": "capsule", "INJ": "vial or ml",
            "SUPP": "suppository"}.get(f, "ml or g" if f else "unit")


def view(*, key: str, form: str | None, release: str | None, is_janaushadhi: bool, own_mrp: float | None,
         own_per_unit: float | None, own_pack: str | None, idx: PriceIndex, product_id: str | None = None,
         own_source: str | None = None, own_source_url: str | None = None, own_as_of: str | None = None) -> dict:
    """What the page shows about price for one medicine. Never invents a number: every figure carries its source."""
    out: dict = {"status": "none", "own": None, "cap": None, "generic": None}
    if own_mrp:
        out["own"] = {"mrp_inr": own_mrp, "per_unit_inr": own_per_unit, "pack": own_pack,
                      "source": JA_CREDIT if is_janaushadhi else own_source,
                      "source_url": JA_URL if is_janaushadhi else own_source_url,
                      "as_of": own_as_of or (idx.ja_date if is_janaushadhi else None)}
    cap = idx.ceiling_for(key, form, release) if key else None
    if cap:
        out["cap"] = {"per_unit_inr": cap.ceiling_inr, "unit": cap.unit, "so_number": cap.so_number,
                      "list": cap.list_name, "formulation": f"{cap.medicine}, {cap.dose}",
                      "effective_from": cap.effective_from, "source": nppa.CREDIT, "source_url": cap.source_url,
                      "gst_note": GST_NOTE}
    found = idx.generic_for(key, form, release) if key else None
    if found and found[0].id != product_id:
        gen, exact = found
        out["generic"] = {"id": gen.id, "name": gen.name, "mrp_inr": gen.mrp, "per_unit_inr": gen.per_unit,
                          "pack": _pack(gen.pack_size, gen.pack_unit), "same_release": exact,
                          "source": JA_CREDIT, "source_url": JA_URL, "as_of": idx.ja_date}
    out["status"] = ("own" if out["own"] else "cap" if out["cap"] else "generic" if out["generic"] else "none")
    # the one number to show first, per tablet / capsule / ml where the source gives it
    first = out["own"] or out["cap"] or out["generic"]
    out["headline_inr"] = (first.get("per_unit_inr") or first.get("mrp_inr")) if first else None
    out["unit_word"] = unit_word(form)
    out["how_to_check"] = None if first else {
        "text": "No official price list covers this medicine. Check the MRP printed on the strip, or look it up in "
                "NPPA's Pharma Sahi Daam app.", "url": PSD_URL}
    return out


def _pack(size: float | None, unit: str | None) -> str | None:
    if not size:
        return None
    return f"{size:g} {'tablets or capsules' if unit == 'units' else unit or ''}".strip()


def course_cost(per_unit: float | None, units_per_day: float | None, days: int | None) -> float | None:
    """What a course costs at one price per unit: units a day x days. None when any part is unknown."""
    if not per_unit or not units_per_day or not days:
        return None
    return round(per_unit * units_per_day * days, 2)


def coverage(products: list[tuple[str, str | None, str | None, bool, bool]], idx: PriceIndex) -> dict:
    """products: (key, form, release, is_janaushadhi, has_own_price) -> counts by status, for the page footer."""
    counts = {"own": 0, "cap": 0, "generic": 0, "generic_other_release": 0, "none": 0}
    for key, form, release, is_ja, own in products:
        found = idx.generic_for(key, form, release) if key and not own else None
        if own:
            counts["own"] += 1
        elif key and idx.ceiling_for(key, form, release):
            counts["cap"] += 1
        elif found:
            counts["generic" if found[1] else "generic_other_release"] += 1
        else:
            counts["none"] += 1
    counts["total"] = len(products)
    counts["priced"] = counts["total"] - counts["none"]
    return counts
