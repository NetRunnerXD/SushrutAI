from __future__ import annotations
import asyncio
import logging
import re

from datetime import date

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import PlainTextResponse
from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.db import get_db
from app.llm.orchestrator import LANG_NAMES
from app.llm.providers import ProviderUnavailable, clinical_chat
from app.medicine import ddinter, kendras, monograph, openfda, service
from app.medicine.inn import is_nti
from app.medicine.parse import parse_composition
from app.models import Allergy, Medication, PatientProfile, Product
from app.safety.disclaimer import disclaimer
from app.security.auth import CurrentUser, current_user
from app.security.settings import get_settings_row, server_offline

router = APIRouter(prefix="/medicines", tags=["medicines"])
log = logging.getLogger(__name__)

# AGS Beers Criteria® (2023) — a few high-signal examples relevant to Indian OTC/Rx use. Not exhaustive.
BEERS_65 = {
    "chlorpheniramine": "First-generation antihistamine: confusion, constipation, falls in older adults.",
    "chlorphenamine": "First-generation antihistamine: confusion, constipation, falls in older adults.",
    "diphenhydramine": "First-generation antihistamine: confusion, falls in older adults.",
    "promethazine": "First-generation antihistamine: confusion, falls in older adults.",
    "hydroxyzine": "First-generation antihistamine: confusion, falls in older adults.",
    "glibenclamide": "Long-acting sulfonylurea: higher risk of prolonged low blood sugar.",
    "glimepiride": "Sulfonylurea: risk of low blood sugar in older adults.",
    "diazepam": "Benzodiazepine: falls, fractures, confusion.",
    "alprazolam": "Benzodiazepine: falls, fractures, confusion.",
    "clonazepam": "Benzodiazepine: falls, fractures, confusion.",
    "amitriptyline": "Strongly anticholinergic: confusion, constipation, low BP on standing.",
    "dicyclomine": "Anticholinergic antispasmodic: confusion, constipation.",
    "metoclopramide": "Risk of movement disorders; avoid unless gastroparesis.",
    "diclofenac": "NSAID: stomach bleeding and kidney risk; avoid long-term use.",
    "ibuprofen": "NSAID: stomach bleeding and kidney risk; avoid long-term use.",
    "aceclofenac": "NSAID: stomach bleeding and kidney risk; avoid long-term use.",
    "etoricoxib": "NSAID: kidney and heart risk; avoid long-term use.",
    "aspirin": "For primary prevention in older adults, bleeding risk may outweigh benefit — follow your doctor.",
}
# Common cross-sensitivity groups for allergy checks
ALLERGY_GROUPS = {
    "penicillin": {"amoxicillin", "ampicillin", "cloxacillin", "piperacillin", "benzathine penicillin", "penicillin"},
    "sulfa": {"sulfamethoxazole", "sulfasalazine", "sulfadiazine"},
    "nsaid": {"ibuprofen", "diclofenac", "aceclofenac", "naproxen", "aspirin", "etoricoxib", "mefenamic acid",
              "piroxicam", "ketorolac", "nimesulide"},
    "cephalosporin": {"cefalexin", "cefixime", "cefuroxime", "ceftriaxone", "cefpodoxime", "cefadroxil"},
}


@router.get("/search")
async def search(q: str = Query(min_length=2, max_length=120), db: AsyncSession = Depends(get_db)):
    return {"query": q, "results": await service.search(db, q)}


class MatchQuery(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    strength: str = Field(default="", max_length=40)
    form: str = Field(default="", max_length=40)
    other_readings: list[str] = Field(default_factory=list, max_length=2)


@router.post("/match")
async def match(body: MatchQuery, db: AsyncSession = Depends(get_db)):
    """A medicine as written on a prescription, matched in three bands: accept (linked), confirm (2-3 choices for
    the person) or unknown (kept as written)."""
    return await service.match_written(db, [body.name, *body.other_readings], body.strength, body.form)


@router.get("/match-index", response_class=PlainTextResponse)
async def match_index(db: AsyncSession = Depends(get_db)):
    """The catalogue in the matcher's shared TSV format (id, name, generic:mg|..., form, source), for the phone's
    own matcher (domain/clinical MedicineMatcher.kt). Same format as golden/med_catalogue.tsv."""
    global _MATCH_INDEX
    if _MATCH_INDEX is None:
        rows = (await db.execute(select(Product.id, Product.name, Product.composition, Product.form, Product.source))).all()
        # Seconds of CPU over the whole catalogue: built once, off the event loop, so /healthz keeps answering
        # (a blocked loop failed Render's health check and the restart showed as HTTP 502 on the phone).
        _MATCH_INDEX = await asyncio.to_thread(_match_index_text, rows)
    return _MATCH_INDEX


_MATCH_INDEX: str | None = None


def _match_index_text(rows) -> str:
    from app.medicine.matcher import _to_mg
    lines = [f"# sushrut medicine match index, {len(rows)} entries"]
    for pid, name, comp, form, src in rows:
        parts = []
        for c in comp or []:
            g = str(c.get("generic") or "").strip().lower().replace("\t", " ").replace("|", " ").replace(":", " ")
            v = c.get("strength")
            mg = f"{round(_to_mg(float(v), str(c.get('unit') or 'mg')), 4):g}" if isinstance(v, (int, float)) and v > 0 else ""
            if g:
                parts.append(f"{g}:{mg}" if mg else g)
        clean = lambda x: str(x or "").replace("\t", " ").replace("\n", " ")  # noqa: E731
        lines.append("\t".join([clean(pid), clean(name), "|".join(parts), clean(form), clean(src)]))
    return "\n".join(lines) + "\n"


@router.get("/knowledge")
async def medicine_knowledge(q: str = Query(min_length=2, max_length=120), db: AsyncSession = Depends(get_db)):
    """Structured educational medicine monograph (generic/brand, class, interactions, pregnancy, India Rx status)."""
    from app.services.medicine_knowledge import MedicineKnowledgeService
    return await MedicineKnowledgeService().lookup(db, q)


@router.get("/compare")
async def compare_medicines(
    a: str = Query(min_length=2, max_length=120),
    b: str = Query(min_length=2, max_length=120),
    db: AsyncSession = Depends(get_db),
):
    """Compare two medicines by generic, drug class, uses, interactions, and double-dose risk."""
    from app.services.medicine_knowledge import MedicineKnowledgeService
    return await MedicineKnowledgeService().compare(db, a, b)


@router.get("/external-ref")
async def external_medical_reference(q: str = "", kind: str = "all", cu: CurrentUser = Depends(current_user)):
    """Optional cached external references (RxNav / MedlinePlus / ICD-10-CM); degrades gracefully offline."""
    from app.medical_ref import lookup_icd10, lookup_medlineplus, lookup_rxnav

    term = (q or "").strip()
    if len(term) < 2:
        return {"query": term, "rxnav": None, "icd10": [], "medlineplus": []}
    out: dict = {"query": term}
    if kind in ("all", "drug", "rxnav"):
        out["rxnav"] = await lookup_rxnav(term)
    if kind in ("all", "condition", "icd10"):
        icd = await lookup_icd10(term)
        out["icd10"] = icd
        code = icd[0]["code"] if icd else None
        out["medlineplus"] = await lookup_medlineplus(term, icd_code=code)
    return out


def _words(q: str, texts: list[str]) -> list[str] | None:
    """The words to look for in the price list. A word that appears nowhere is read as a common brand's salts ("dolo"),
    then as the name it sounds like ("paracitamol", "পারাসিটামল"). None: something was typed that has no letters to match."""
    from app.medicine import translit
    from app.medicine.checks import BRANDS
    typed = service.norm(translit.to_latin(q)).split()
    if q.strip() and not typed:
        return None
    vocab: dict[str, str] | None = None
    out: list[str] = []
    for w in typed:
        if any(w in x for x in texts):
            out.append(w)
            continue
        if vocab is None:
            vocab = translit.sounds([*BRANDS, *sorted({y for x in texts for y in x.split() if len(y) > 3 and y.isalpha()})])
        hit = translit.nearest(w, vocab) if w not in BRANDS else w
        out += " ".join(BRANDS.get(hit, [hit])).split() if hit else [w]
    return out


@router.get("/prices")
async def price_list(q: str = Query(default="", max_length=120), group: str = Query(default="", max_length=120),
                     kind: str = Query(default="generics", pattern="^(generics|caps)$"),
                     page: int = Query(default=1, ge=1, le=500), size: int = Query(default=50, ge=10, le=200),
                     db: AsyncSession = Depends(get_db)):
    """The price list: every Jan Aushadhi generic with its MRP and price per tablet (kind=generics), or every NPPA
    ceiling price (kind=caps), searchable by name or salt. Each row names its source; the footer counts how many
    medicines in the catalogue get each kind of price."""
    from app.medicine import prices as pm
    idx = await service.PRICES.ensure(db)
    ja = [(k, j, service.norm(f"{j.name} {j.salts}")) for k, js in idx.ja.items() for j in js]
    caps = [(c, service.norm(f"{c.medicine} {c.dose} {' '.join(x.get('generic', '') for x in c.composition or [])}"))
            for cs in idx.caps.values() for c in cs]
    words = _words(q, [r[-1] for r in (ja if kind == "generics" else caps)])
    if words is None:
        ja, caps = [], []
    items: list[dict] = []
    groups: dict[str, int] = {}
    spelling: dict[str, str] = {}   # the official list writes both "Anti-Fungal" and "Anti-fungal": one group
    if kind == "generics":
        for key, j, hay in ja:
            if words and not all(w in hay for w in words):
                continue
            g = " ".join((j.group or "Other").split())
            g = spelling.setdefault(g.lower(), g)
            groups[g] = groups.get(g, 0) + 1
            if group and g.lower() != group.lower():
                continue
            cap = idx.ceiling_for(key, j.form, j.release)
            items.append({
                "id": j.id, "name": j.name, "salts": j.salts, "group": g, "form": j.form,
                "pack": pm._pack(j.pack_size, j.pack_unit, j.form), "mrp_inr": j.mrp, "per_unit_inr": j.per_unit,
                "unit_word": pm.unit_word(j.form), "cap_per_unit_inr": cap.ceiling_inr if cap else None,
                "cap_unit": cap.unit if cap else None, "as_of": j.as_of})
        # the medicine itself before the mixtures that contain it
        items.sort(key=lambda i: (bool(words) and not i["name"].lower().startswith(words[0]),
                                  bool(words) and len(re.findall(r",| and |\+", i["name"])), i["name"].lower()))
        source = {"name": pm.JA_CREDIT, "url": pm.JA_URL, "as_of": idx.ja_date}
    else:
        for c, hay in caps:
            if words and not all(w in hay for w in words):
                continue
            g = c.list_name
            groups[g] = groups.get(g, 0) + 1
            if group and g != group:
                continue
            found = idx.generic_for(c.composition_key, c.form, c.releases.split("/")[0] if c.releases else None)
            gen = found[0] if found and found[1] else None
            items.append({
                "id": f"{c.so_number} {c.sl}", "name": c.medicine, "dose": c.dose, "unit": c.unit, "group": g,
                "ceiling_inr": c.ceiling_inr, "so_number": c.so_number, "effective_from": c.effective_from or None,
                "source_url": c.source_url,
                "generic": {"id": gen.id, "name": gen.name, "per_unit_inr": gen.per_unit, "mrp_inr": gen.mrp}
                if gen else None})
        items.sort(key=lambda i: (i["name"].lower(), i["dose"].lower()))
        source = {"name": pm_credit(), "url": "https://nppa.gov.in/", "as_of": idx.caps_date,
                  "gst_note": pm.GST_NOTE}
    total = len(items)
    start = (page - 1) * size
    return {"kind": kind, "query": q, "group": group or None, "total": total, "page": page, "size": size,
            "items": items[start:start + size], "groups": sorted(groups.items(), key=lambda kv: kv[0].lower()),
            "source": source, "coverage": await service.PRICES.coverage_counts(db),
            "note": "Prices are the government's published figures. A shop may charge less, never more than the "
                    "MRP printed on the pack or the ceiling price plus GST."}


def pm_credit() -> str:
    from app.medicine import nppa
    return nppa.CREDIT


_KENDRAS: dict = {}


def _kendra_list() -> kendras.KendraList | None:
    """The saved official list, read once (it changes only when the file is refreshed and the server restarts)."""
    if "list" not in _KENDRAS:
        try:
            _KENDRAS["list"] = kendras.load(service.CATALOGUE_DIR / "janaushadhi" / "kendras.json")
        except (OSError, ValueError, TypeError) as e:
            log.warning("kendra list unreadable: %s", e)
            _KENDRAS["list"] = None
    return _KENDRAS["list"]


def _with_hours(rows: list[dict]) -> list[dict]:
    from app.clock import local_now
    now = local_now()
    return [{**k, "open_status": kendras.open_status(k.get("opening_hours"), now.weekday(), now.strftime("%H:%M"))}
            for k in rows]


@router.get("/kendras/nearby")
async def kendras_nearby(lat: float = Query(ge=-90, le=90), lon: float = Query(ge=-180, le=180),
                         n: int = Query(3, ge=1, le=10),
                         cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """The nearest Jan Aushadhi Kendras, with distance and, where the map lists them, opening hours. The official
    PMBI list when it is saved on the server (the distance is worked out here, so the location goes nowhere else);
    otherwise OpenStreetMap, with the location rounded to about 100 m first. Every answer says which source it came
    from and how current it is, and gives back the rounded location the distances were measured from."""
    lat, lon = round(lat, 3), round(lon, 3)
    here = {"lat": lat, "lon": lon}
    lst = _kendra_list()
    if lst:
        rows = kendras.nearest(lst.rows, lat, lon, n=n)
        return {"kendras": _with_hours(rows), "source": lst.source, "source_url": lst.source_url, "as_of": lst.fetched_at,
                "official": True, "unavailable": False, "max_km": kendras.MAX_KM, "from": here,
                "note": "From the government's Kendra list. Opening hours are not listed: call before you go."}
    s = await get_settings_row(db, cu.account_id)
    await db.commit()
    if server_offline() or s.offline_mode:
        return {"kendras": [], "unavailable": True, "official": False, "source": None, "as_of": None, "from": here,
                "note": "Offline mode is on, so Kendras near you cannot be looked up."}
    import httpx

    from app.routers.emergency import OVERPASS_MIRRORS
    found: list[dict] = []
    reached = False
    async with httpx.AsyncClient(timeout=10, headers={"User-Agent": "SushrutAI/1.0 (health app)"}) as c:
        for radius in (5000, 15000, 40000):
            data = None
            for url in OVERPASS_MIRRORS:
                try:
                    r = await c.post(url, data={"data": kendras.osm_query(lat, lon, radius)})
                    r.raise_for_status()
                    data = r.json()
                    break
                except (httpx.HTTPError, ValueError) as e:
                    log.info("overpass %s failed: %s", url.split("/")[2], type(e).__name__)
            if data is None:
                break
            reached = True
            found = kendras.from_osm(data, lat, lon, n=n)
            if found:
                break
    return {"kendras": _with_hours(found), "source": kendras.SOURCE_OSM, "source_url": kendras.SOURCE_OSM_URL,
            "as_of": "live", "official": False, "unavailable": not reached, "from": here,
            "note": "From OpenStreetMap, which shows only Kendras someone has mapped, so a nearer one may be "
                    "missing. The official list is at janaushadhi.gov.in/locate-kendra."}


@router.get("/{pid}")
async def get(pid: str, db: AsyncSession = Depends(get_db)):
    p = await db.get(Product, pid)
    if p is None:
        raise HTTPException(404, "Not found")
    return await service.product_out(db, p)


@router.get("/{pid}/alternatives")
async def alternatives(pid: str, db: AsyncSession = Depends(get_db)):
    p = await db.get(Product, pid)
    if p is None:
        raise HTTPException(404, "Not found")
    return {**await service.alternatives(db, p), "disclaimer": disclaimer("en")}


class CompositionQuery(BaseModel):
    text: str = Field(min_length=2, max_length=300, description="e.g. 'Paracetamol 650 mg tablet'")


@router.post("/alternatives/by-composition")
async def alternatives_by_composition(body: CompositionQuery, db: AsyncSession = Depends(get_db)):
    comp = parse_composition(body.text)
    if not comp.ingredients or not all(i.strength for i in comp.ingredients):
        raise HTTPException(422, "Please include each medicine's strength, e.g. 'Paracetamol 650 mg tablet'")
    rows = [p for p in await db.scalars(select(Product).where(Product.composition_key == comp.key))
            if not comp.form or p.form == comp.form]
    rows = [p for p in rows if p.release_type == comp.release]
    prices = await service.latest_prices(db, [p.id for p in rows])
    items = [await service.product_out(db, p, prices.get(p.id)) for p in rows]
    items.sort(key=lambda it: ((it["price"] or {}).get("per_unit_inr") is None,
                               (it["price"] or {}).get("per_unit_inr") or 0))
    return {"composition": comp.as_list(), "form": comp.form, "release_type": comp.release, "alternatives": items,
            "nti": [i.generic for i in comp.ingredients if is_nti(i.generic)]}


def _age(dob: str | None) -> float | None:
    try:
        return (date.today() - date.fromisoformat(dob)).days / 365.25 if dob else None
    except ValueError:
        return None


@router.get("/guidance/{generic}")
async def guidance(generic: str, lang: str = "en", explain: bool = False,
                   cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """Usage, timing, side effects and contraindications, personalised to the user's profile."""
    generic = parse_composition(generic).ingredients[0].generic if parse_composition(generic).ingredients else generic.lower()
    label = await openfda.label(db, generic)
    alerts: list[dict] = []

    # allergy cross-check
    allergies = [cu.cipher.dec(a.substance_enc).lower() for a in await db.scalars(
        select(Allergy).where(Allergy.user_id == cu.id))]
    for a in allergies:
        group = next((g for g, members in ALLERGY_GROUPS.items() if a in members or a.startswith(g)), None)
        if a == generic or (group and generic in ALLERGY_GROUPS[group]):
            alerts.append({"level": "high", "type": "allergy",
                           "text": f"You have recorded an allergy to '{a}'. Do not take {generic} unless your doctor "
                                   f"confirms it is safe."})
        if group == "penicillin" and generic in ALLERGY_GROUPS["cephalosporin"]:
            alerts.append({"level": "moderate", "type": "allergy",
                           "text": "Penicillin allergy: a small cross-reaction risk exists with cephalosporins. "
                                   "Tell your doctor about your allergy."})

    p = await db.get(PatientProfile, cu.id)
    age = _age(cu.cipher.dec(p.dob_enc)) if p else None
    if age is not None and age >= 65 and generic in BEERS_65:
        alerts.append({"level": "moderate", "type": "older_adult", "text": BEERS_65[generic],
                       "source": "AGS Beers Criteria (2023)"})
    if p and p.pregnancy_status in ("pregnant", "possibly_pregnant"):
        alerts.append({"level": "high", "type": "pregnancy",
                       "text": "You are or may be pregnant — confirm with your doctor that this medicine is safe in "
                               "pregnancy before taking it."})
    if is_nti(generic):
        alerts.append({"level": "moderate", "type": "nti",
                       "text": "Narrow-therapeutic-index medicine: take exactly as prescribed, do not switch brands, "
                               "and keep scheduled blood tests."})

    current = []
    for m in await db.scalars(select(Medication).where(Medication.user_id == cu.id, Medication.status == "active")):
        comp = parse_composition(cu.cipher.dec(m.name_enc))
        current += [i.generic for i in comp.ingredients]
    ddi = await service.interactions(db, [generic, *current])
    for d in ddi:
        if d["severity"] not in ddinter.SHOWN:
            continue  # Minor / Unknown pairs would worry people without a clear reason to act
        dd = ddinter.is_ddinter(d["source"])
        alerts.append({"level": "high" if d["severity"] == "Major" else "moderate", "type": "interaction",
                       "text": f"Interaction between {d['a']} and {d['b']} ({d['severity']}). Ask your doctor or "
                               f"pharmacist." + (f" Source: {ddinter.NAME}, {ddinter.LICENCE}." if dd else ""),
                       "source": ddinter.CREDIT if dd else d["source"], "licence": ddinter.LICENCE if dd else None,
                       "url": ddinter.URL if dd else None})

    label_error = (label or {}).get("_error") if isinstance(label, dict) else None
    if label_error:
        label = None
    out = {"generic": generic, "label": label, "alerts": alerts, "disclaimer": disclaimer(lang),
           "note": ("The medicine-label service is busy right now. Alerts from your record are still shown. "
                    "Ask your pharmacist for the package insert." if label_error == "rate_limited" else
                    "The medicine-label service did not answer. Alerts from your record are still shown."
                    if label_error else
                    None if label else
                    "No openFDA label found for this molecule; ask your pharmacist for the package insert.")}
    if explain and label:
        sections = {k: v for k, v in label.items() if k in
                    ("indications", "dosage_and_administration", "contraindications", "warnings",
                     "adverse_reactions", "patient_information", "storage")}
        msgs = [{"role": "system", "content":
                 "You explain medicine labels to patients in India in simple words. Use ONLY the label text given. "
                 "Never give a dose number or tell the user to change a dose — say 'take as prescribed by your "
                 f"doctor'. Answer in {LANG_NAMES.get(lang, 'English')} as JSON."},
                {"role": "user", "content": f"Medicine: {generic}\nLABEL: {sections}"}]
        schema = {"type": "object", "properties": {
            "what_it_is_for": {"type": "string"}, "how_to_take": {"type": "array", "items": {"type": "string"}},
            "with_food": {"type": "string"}, "common_side_effects": {"type": "array", "items": {"type": "string"}},
            "serious_side_effects_see_doctor": {"type": "array", "items": {"type": "string"}},
            "do_not_take_if": {"type": "array", "items": {"type": "string"}},
            "storage": {"type": "string"}},
            "required": ["what_it_is_for", "how_to_take", "common_side_effects", "serious_side_effects_see_doctor",
                         "do_not_take_if"]}
        try:
            out["explanation"] = (await clinical_chat(msgs, schema=schema)).json()
        except (ProviderUnavailable, ValueError) as e:
            out["explanation_error"] = str(e)
    return out


class InteractionQuery(BaseModel):
    medicines: list[str] = Field(min_length=1, max_length=20)


@router.post("/interactions")
async def interactions(body: InteractionQuery, db: AsyncSession = Depends(get_db)):
    generics = []
    for m in body.medicines:
        comp = parse_composition(m)
        generics += [i.generic for i in comp.ingredients] or [m.lower()]
    return {"generics": sorted(set(generics)), "interactions": await service.interactions(db, generics),
            "banned_fdc": await service.banned_check(db, generics),
            "interaction_source": ddinter.credit() if await service.has_interactions(db, "ddinter") else None,
            "note": "Absence of a listed interaction does not guarantee safety — confirm with a pharmacist."}


class StorylineIn(BaseModel):
    names: list[str] = Field(min_length=1, max_length=8)
    printed: list[str] = Field(default_factory=list)  # composition written next to each name, when known
    lang: str = "en"
    given_by_doctor: bool = True


@router.post("/storyline")
async def medicine_storyline(body: StorylineIn, cu: CurrentUser = Depends(current_user), db: AsyncSession = Depends(get_db)):
    """For each medicine: its salt (verified or not), cheaper same-salt options and how it went for this person
    before, told as one short narrative (spoken and shown)."""
    from app.medicine.resolve import resolve
    from app.medicine.storyline import storyline

    out = []
    for i, n in enumerate(body.names):
        r = await resolve(db, n, printed=body.printed[i] if i < len(body.printed) else "")
        out.append(await storyline(db, cu, r, given_by_doctor=body.given_by_doctor))
    if body.lang != "en":
        from app.llm.orchestrator import translate_answer
        holder = {"storylines": out}
        await translate_answer(holder, body.lang)
    return out


@router.get("/{pid}/details")
async def medicine_details(pid: str, db: AsyncSession = Depends(get_db)):
    """What the medicine is for, how and when to take it, side effects, warnings and interactions, for every salt
    in it, quoted from the US FDA label for the same salt and route (or said to be missing)."""
    p = await db.get(Product, pid)
    if p is None:
        raise HTTPException(404, "Not found")
    return {"product_id": p.id, "salts": service.composition_text(p.composition),
            **await monograph.details(db, p.composition, p.form, p.dose_form)}


class TogetherItem(BaseModel):
    name: str = Field(default="", max_length=160)
    product_id: str | None = Field(default=None, max_length=36)
    printed: str = Field(default="", max_length=240)   # the salt written next to the name, when there is one


class TogetherIn(BaseModel):
    medicines: list[TogetherItem] = Field(min_length=1, max_length=12)


async def _salts_of(db: AsyncSession, item: TogetherItem) -> dict:
    """A medicine's salts, from the same lookup as search: the catalogue product when it is known, else the
    composition written next to it or a brand found by name. Never a guess."""
    from app.medicine.resolve import resolve

    p = await db.get(Product, item.product_id) if item.product_id else None
    if p is not None:
        return {"name": item.name or p.name, "product_id": p.id, "product_name": p.name, "composition": p.composition,
                "salts": service.composition_text(p.composition), "source": "catalogue", "verified": True,
                "routes": monograph.routes_for(p.form, p.dose_form)}
    r = await resolve(db, item.name, printed=item.printed, use_model=False)
    prod = r.product or {}
    return {"name": item.name, "product_id": prod.get("id"), "product_name": prod.get("name"),
            "composition": prod.get("composition") or r.composition,
            "salts": prod.get("salts") or r.salt_text or None, "source": r.source, "verified": r.verified,
            "routes": monograph.routes_for(prod.get("form"), prod.get("dose_form")) if prod else ["ORAL"]}


async def _together(db: AsyncSession, items: list[TogetherItem]) -> dict:
    meds = [await _salts_of(db, it) for it in items]
    checked = [{"name": m["name"], "generics": [c.get("generic", "") for c in m["composition"] or []],
                "routes": m["routes"]} for m in meds if m["composition"]]
    res = await monograph.check_together(db, checked)
    return {"medicines": [{k: v for k, v in m.items() if k != "routes"} for m in meds],
            "unknown": [m["name"] for m in meds if not m["composition"]], **res}


@router.post("/check-together")
async def check_together(body: TogetherIn, db: AsyncSession = Depends(get_db)):
    """Several medicines (a prescription, or what someone takes): each one's salts, and what the labels say about
    taking them together: the same salt twice, two of the same kind, named interactions, food and alcohol."""
    return await _together(db, body.medicines)


@router.get("/mine/check")
async def check_mine(with_product: str | None = None, cu: CurrentUser = Depends(current_user),
                     db: AsyncSession = Depends(get_db)):
    """The person's active medicines checked together, and with one more (the medicine page they are on)."""
    items = [TogetherItem(name=cu.cipher.dec(m.name_enc), product_id=m.product_id) for m in await db.scalars(
        select(Medication).where(Medication.user_id == cu.id, Medication.status == "active"))][:11]
    if with_product and not any(i.product_id == with_product for i in items):
        items.append(TogetherItem(product_id=with_product))
    if not items:
        return {"medicines": [], "unknown": [], "findings": [], "avoid": [], "banned_fdc": [], "no_label_for": [],
                "service_unavailable": False, "source": monograph.SOURCE, "licence": monograph.LICENCE,
                "note": None, "disclaimer": monograph.DISCLAIMER}
    return await _together(db, items)
