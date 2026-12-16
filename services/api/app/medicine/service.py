from __future__ import annotations

import re
from dataclasses import dataclass

import jellyfish
from rapidfuzz import fuzz, process
from sqlalchemy import func, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.medicine import matcher as mm
from app.medicine.inn import is_nti
from app.medicine.parse import parse_composition
from app.models import BannedFdc, Interaction, Price, Product


def norm(s: str) -> str:
    return re.sub(r"[^a-z0-9 ]+", " ", s.lower()).strip()


# OCR confusions typical of handwritten / printed Rx
_OCR_FOLD = str.maketrans({"0": "o", "1": "l", "5": "s", "8": "b", "|": "l"})


@dataclass
class Match:
    product: Product
    score: float


SALT_SEARCH_SIM = 0.88    # a typed word this close to a salt's name lists the medicines that contain it
PREFIX_MIN = 3            # letters typed before a brand that starts with them counts ("augm" -> Augmentin)


class ProductIndex:
    """In-memory index over the catalogue (Jan Aushadhi generics and CDCI brands); rebuilt after ingestion.

    Brand names are found by the three-band matcher's measures (app/medicine/matcher.py): letter trigrams of the
    name and of its handwriting skeleton, a sound key, then edit distance, with the strength and form typed taken
    into account. Salt names are found the same way against every salt in the catalogue."""

    def __init__(self) -> None:
        self.names: list[str] = []
        self.ids: list[str] = []
        self.phon: dict[str, list[int]] = {}
        self.matcher = mm.MedicineIndex()  # three-band matcher for read prescriptions (app/medicine/matcher.py)
        self.by_generic: dict[str, list[int]] = {}   # salt -> rows that contain it
        self.n_salts: list[int] = []                 # how many salts each row has
        self.janaushadhi: list[bool] = []
        self._pos: dict[str, int] = {}               # product id -> row
        self.entry_of: list = []
        self.row_of_entry: list[int] = []
        self._salt_tri: dict[str, list[str]] = {}    # letter trigram -> salt names, to find a misspelt salt fast
        self.loaded = False

    async def load(self, db: AsyncSession) -> None:
        rows = (await db.execute(select(Product.id, Product.name_norm, Product.name, Product.composition, Product.form,
                                        Product.composition_key, Product.source, Product.is_janaushadhi))).all()
        self.ids = [r[0] for r in rows]
        self.names = [r[1] for r in rows]
        self._pos = {pid: i for i, pid in enumerate(self.ids)}
        self.matcher.build([mm.entry_from_composition(r[0], r[2], r[3] or [], r[4] or "", r[5] or "", r[6] or "")
                            for r in rows])
        self.entry_of = [None] * len(rows)          # product row -> matcher entry (names with no letters have none)
        self.row_of_entry = [self._pos[e.id] for e in self.matcher.entries]
        for k, i in enumerate(self.row_of_entry):
            self.entry_of[i] = self.matcher.entries[k]
        self.phon, self.by_generic, self.n_salts, self.janaushadhi = {}, {}, [], []
        for i, r in enumerate(rows):
            first = r[1].split(" ")[0] if r[1] else ""
            if first:
                self.phon.setdefault(jellyfish.metaphone(first), []).append(i)
            comp = r[3] or []
            self.n_salts.append(len(comp))
            self.janaushadhi.append(bool(r[7]))
            for c in comp:
                g = str(c.get("generic") or "").strip().lower()
                if g:
                    self.by_generic.setdefault(g, []).append(i)
        self._salt_tri = {}
        for g in self.by_generic:
            for gram in mm._trigrams(g):
                self._salt_tri.setdefault(gram, []).append(g)
        self.loaded = True

    def salts_like(self, text: str) -> list[tuple[str, float]]:
        """Salt names in the catalogue close to what was typed ("paracetmol" -> paracetamol), best first."""
        t = mm.split_name(text).core or norm(text)
        if len(t.replace(" ", "")) < 4:
            return []
        if t in self.by_generic:
            return [(t, 1.0)]
        counts: dict[str, int] = {}
        for gram in mm._trigrams(t):
            for g in self._salt_tri.get(gram, ()):
                counts[g] = counts.get(g, 0) + 1
        near = sorted(counts, key=lambda g: -counts[g])[:40]
        out = [(g, mm.name_similarity(t, g)) for g in near if abs(len(g) - len(t)) <= 4]
        return sorted([(g, s) for g, s in out if s >= SALT_SEARCH_SIM], key=lambda x: -x[1])[:3]

    def search(self, q: str, limit: int = 10) -> list[tuple[str, float, str]]:
        """(product id, score, matched_on) best first; matched_on is "name" or "salt"."""
        qn = norm(q)
        if not qn or not self.names:
            return []
        written = mm.split_name(mm.fold_digits(q.lower()))
        core = written.core or qn
        shortlist = ({self.row_of_entry[k] for k in self.matcher._shortlist(core, limit=120)}
                     if self.matcher.entries and core else set())
        for _, _, idx in process.extract(qn, self.names, scorer=fuzz.WRatio, limit=limit * 3, score_cutoff=60):
            shortlist.add(idx)
        folded = qn.translate(_OCR_FOLD)
        if folded != qn:
            for _, _, idx in process.extract(folded, self.names, scorer=fuzz.WRatio, limit=limit, score_cutoff=60):
                shortlist.add(idx)
        for idx in self.phon.get(jellyfish.metaphone(qn.split(" ")[0]), [])[:50]:
            shortlist.add(idx)
        scored: dict[int, tuple[float, str]] = {}
        for idx in shortlist:
            e = self.entry_of[idx]
            if e is None:
                continue
            score = self.matcher.score(written, e, q).score
            ec = e.parts.core
            if len(core) >= PREFIX_MIN and ec.startswith(core) and ec != core:   # still typing the name
                score = max(score, 90.0 - min(10.0, (len(ec) - len(core)) * 0.5))
            if score >= 60:
                scored[idx] = (round(score, 1), "name")
        # a salt typed, alone or with a strength: every medicine that contains it, single-salt ones first
        for g, sim in self.salts_like(q):
            for idx in self.by_generic.get(g, []):
                e = self.entry_of[idx]
                bonus = 0.0
                if written.strengths and e is not None:
                    bonus += 4.0 if set(written.strengths) <= set(e.parts.strengths) else -20.0
                if written.form and e is not None and e.parts.form and written.form != e.parts.form:
                    bonus -= 6.0
                score = (96.0 if sim == 1.0 else 88.0 * sim) + bonus - 2.0 * (self.n_salts[idx] - 1) + (2.0 if self.janaushadhi[idx] else 0.0)
                if score > scored.get(idx, (0.0, ""))[0]:
                    scored[idx] = (round(score, 1), "salt")
        best = sorted(scored.items(), key=lambda kv: (-kv[1][0], self.names[kv[0]]))[:limit]
        return [(self.ids[i], s, how) for i, (s, how) in best]


INDEX = ProductIndex()


async def latest_prices(db: AsyncSession, ids: list[str]) -> dict[str, Price]:
    """The newest price of each product, in one query."""
    out: dict[str, Price] = {}
    for i in range(0, len(ids), 500):
        rows = await db.scalars(select(Price).where(Price.product_id.in_(ids[i:i + 500]))
                                .order_by(Price.observed_on.desc()))
        for pr in rows:
            out.setdefault(pr.product_id, pr)
    return out


async def match_written(db: AsyncSession, readings: list[str] | str, strength: str = "", form: str = "") -> dict:
    """What a prescription says, matched to the catalogue in three bands (accept / confirm / unknown).

    Only an `accept` carries a product to link; `confirm` offers up to three choices for the person to pick;
    the written name is always kept as written."""
    if not INDEX.loaded:
        await INDEX.load(db)
    res = INDEX.matcher.match(readings, strength, form)
    out = res.as_dict()
    ids = [c["id"] for c in out["candidates"]]
    prods = {p.id: p for p in await db.scalars(select(Product).where(Product.id.in_(ids)))} if ids else {}
    for c in out["candidates"]:
        p = prods.get(c["id"])
        c["composition"] = p.composition if p else []
        c["is_janaushadhi"] = bool(p and p.is_janaushadhi)
        c["manufacturer"] = p.manufacturer if p else None
        c["dose_form"] = p.dose_form if p else None
        c["salts"] = composition_text(p.composition) if p else ""
    if out["accepted"]:
        out["accepted"] = out["candidates"][0]
    return out


async def latest_price(db: AsyncSession, product_id: str) -> Price | None:
    return (await db.scalars(select(Price).where(Price.product_id == product_id)
                             .order_by(Price.observed_on.desc()))).first()


def _unit_price(p: Product, pr: Price | None) -> float | None:
    if pr is None:
        return None
    if pr.per_unit_inr:
        return pr.per_unit_inr
    if pr.mrp_inr and p.pack_size and p.pack_unit == "units":
        return round(pr.mrp_inr / p.pack_size, 2)
    return None


def _strength_text(c: dict) -> str:
    v, u, per = c.get("strength"), c.get("unit") or "", c.get("per")
    if v is None:
        return ""
    s = (f"{v:g} {u}" if isinstance(v, (int, float)) else f"{v} {u}").strip()
    if per:
        n = re.match(r"^(\d+(?:\.\d+)?)(.*)$", per)
        s += f" per {per}" if not n else (f" per {n.group(2)}" if n.group(1) == "1" else f" per {n.group(1)} {n.group(2)}")
    return s


def composition_text(composition: list[dict]) -> str:
    """'Domperidone 30 mg + Pantoprazole sodium 40 mg': every salt, as the label names it, with its strength."""
    parts = []
    for c in composition or []:
        name = str(c.get("label") or c.get("generic") or "").strip()
        name = name[:1].upper() + name[1:]
        parts.append(" ".join(x for x in (name, _strength_text(c)) if x))
    return " + ".join(parts)


CDCI_CREDIT = "Common Drug Codes for India (CDCI), © C-DAC / NRCeS, CC BY 4.0"


def _price_out(p: Product, pr: Price | None) -> dict | None:
    return None if pr is None else {
        "mrp_inr": pr.mrp_inr, "per_unit_inr": _unit_price(p, pr), "ceiling_price_inr": pr.ceiling_price_inr,
        "source": pr.source, "source_url": pr.source_url, "observed_on": pr.observed_on}


async def product_out(db: AsyncSession, p: Product, pr: Price | None | bool = False) -> dict:
    if pr is False:
        pr = await latest_price(db, p.id)
    return {
        "id": p.id, "name": p.name, "manufacturer": p.manufacturer, "composition": p.composition,
        "salts": composition_text(p.composition), "composition_key": p.composition_key, "form": p.form,
        "dose_form": p.dose_form, "release_type": p.release_type, "pack_size": p.pack_size, "pack_unit": p.pack_unit,
        "category": p.category, "is_janaushadhi": p.is_janaushadhi, "source": p.source, "verified": p.verified,
        "generic_ref": p.generic_ref, "credit": CDCI_CREDIT if p.source == "cdci" else None,
        "price": _price_out(p, pr),
    }


async def search(db: AsyncSession, q: str, limit: int = 10) -> list[dict]:
    if not INDEX.loaded:
        await INDEX.load(db)
    hits = INDEX.search(q, limit)
    prods = {p.id: p for p in await db.scalars(select(Product).where(Product.id.in_([h[0] for h in hits])))} if hits else {}
    prices = await latest_prices(db, list(prods))
    out = []
    for pid, score, how in hits:
        p = prods.get(pid)
        if p:
            out.append({**await product_out(db, p, prices.get(pid)), "match_score": score, "matched_on": how})
    # A typed composition ("paracetamol 650", "metformin 500 SR") ranks exact-composition products first.
    # A bare number after a molecule name is read as mg, as people say it.
    q_units = re.sub(r"(?i)(\d+(?:\.\d+)?)(?!\s*(?:mg|mcg|µg|g|gm|iu|ml|%|units?|\d))", r"\1mg", q)
    comp = parse_composition(q_units)
    if comp.ingredients and all(i.strength for i in comp.ingredients):
        same = list(await db.scalars(select(Product).where(Product.composition_key == comp.key).limit(200)))
        if same:
            exact_ids = {p.id for p in same}
            out = [o for o in out if o["id"] not in exact_ids]
            prices = await latest_prices(db, list(exact_ids))
            for p in same:
                bonus = (100.0 + (2 if comp.release == p.release_type else 0)
                         + (1 if not comp.form or comp.form == p.form else 0) + (1 if p.is_janaushadhi else 0))
                out.append({**await product_out(db, p, prices.get(p.id)), "match_score": bonus,
                            "matched_on": "composition"})
    return sorted(out, key=lambda o: (-o["match_score"], o["name"]))[:limit]


def _salts_agree(a: list[dict], b: list[dict]) -> bool:
    """Same salt form wherever both say one: metoprolol succinate is not metoprolol tartrate."""
    sa = {str(c.get("generic")): str(c.get("salt") or "") for c in a or []}
    for c in b or []:
        x, y = sa.get(str(c.get("generic")), ""), str(c.get("salt") or "")
        if x and y and x != y:
            return False
    return True


def _complete(composition: list[dict]) -> bool:
    return bool(composition) and all(c.get("strength") is not None for c in composition)


async def same_salt_products(db: AsyncSession, product: Product) -> list[Product]:
    """Every other medicine with exactly the same salts and strengths (all of them, not only the first), the same
    dose form and the same release type, and no salt-form clash. CDCI brands that point to the same generic are
    the same medicine by definition."""
    conds = []
    if _complete(product.composition) and product.composition_key:
        conds.append(Product.composition_key == product.composition_key)
    if product.generic_ref:
        conds.append(Product.generic_ref == product.generic_ref)
    if not conds:
        return []
    rows = await db.scalars(select(Product).where(or_(*conds), Product.id != product.id))
    out, seen = [], set()
    for p in rows:
        same_generic = bool(product.generic_ref and p.generic_ref == product.generic_ref)
        if not same_generic:
            if (p.form or "") != (product.form or "") or p.release_type != product.release_type:
                continue
            if not _complete(p.composition) or not _salts_agree(product.composition, p.composition):
                continue
        key = (p.name_norm, (p.manufacturer or "").lower(), p.is_janaushadhi)
        if key in seen:              # the same brand listed twice (plain and film-coated tablet)
            continue
        seen.add(key)
        out.append(p)
    return out


async def alternatives(db: AsyncSession, product: Product) -> dict:
    """Same composition (all salts + strengths), same dosage form and release type: Jan Aushadhi first, then by
    unit price where known, then by name."""
    rows = await same_salt_products(db, product)
    prices = await latest_prices(db, [p.id for p in rows] + [product.id])
    items = [await product_out(db, p, prices.get(p.id)) for p in rows]
    base = await product_out(db, product, prices.get(product.id))
    base_unit = (base["price"] or {}).get("per_unit_inr")
    for it in items:
        u = (it["price"] or {}).get("per_unit_inr")
        it["savings_pct"] = round(100 * (base_unit - u) / base_unit, 1) if (base_unit and u) else None
    items.sort(key=lambda it: (not it["is_janaushadhi"], (it["price"] or {}).get("per_unit_inr") is None,
                               (it["price"] or {}).get("per_unit_inr") or 0, it["name"].lower()))
    generics = [c["generic"] for c in product.composition]
    nti = [g for g in generics if is_nti(g)]
    warnings = ["Medicines with the same salts, strengths and form are expected to work the same, but ask your "
                "doctor or pharmacist before switching."]
    if nti:
        warnings.insert(0, f"{', '.join(nti)} is a narrow-therapeutic-index medicine: do NOT switch brand or "
                           f"manufacturer without your doctor's advice — small differences can matter.")
    banned = await banned_check(db, generics)
    return {"product": base, "alternatives": items, "total": len(items),
            "janaushadhi": [i for i in items if i["is_janaushadhi"]], "nti": nti, "banned_fdc": banned,
            "warnings": warnings, "credit": CDCI_CREDIT if any(i["source"] == "cdci" for i in [base, *items]) else None}


async def banned_check(db: AsyncSession, generics: list[str]) -> list[dict]:
    """Exact banned combination (same set of molecules) or any individually prohibited molecule."""
    gs = sorted({g for g in generics if g})
    if not gs:
        return []
    keys = {"+".join(gs), *gs}
    rows = await db.scalars(select(BannedFdc).where(BannedFdc.composition_key.in_(keys)))
    return [{"description": b.description, "notification": b.notification_ref, "status": b.status,
             "status_note": b.status_note, "source_url": b.source_url} for b in rows]


async def has_interactions(db: AsyncSession, source: str) -> bool:
    """Whether any interaction pairs from this source are loaded (case-insensitive source name)."""
    return (await db.scalar(select(Interaction.id).where(func.lower(Interaction.source) == source.lower()).limit(1))
            ) is not None


async def interactions(db: AsyncSession, generics: list[str]) -> list[dict]:
    """Known interaction pairs among these generics. Names are matched by interaction_key (INN, US and salt-form
    spellings meet), and each pair comes back in the caller's own spelling."""
    from app.medicine.inn import interaction_key

    back: dict[str, str] = {}
    for g in generics:
        if g:
            back.setdefault(interaction_key(g), g.lower())
    gs = sorted(back)
    if len(gs) < 2:
        return []
    rows = await db.scalars(select(Interaction).where(
        or_(Interaction.generic_a.in_(gs), Interaction.generic_b.in_(gs))))
    order = {"Major": 0, "Moderate": 1, "Minor": 2, "Unknown": 3}
    out = [{"a": back[r.generic_a], "b": back[r.generic_b], "severity": r.severity, "source": r.source}
           for r in rows if r.generic_a in back and r.generic_b in back and r.generic_a != r.generic_b]
    uniq = {tuple(sorted((o["a"], o["b"]))): o for o in out}
    return sorted(uniq.values(), key=lambda o: order.get(o["severity"], 9))
