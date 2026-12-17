"""What a medicine is for, how and when to take it, its side effects, warnings and what not to take it with:
quoted from the US FDA drug label (openFDA, public domain) for the same salt and route, never written from memory.

* One label for a fixed-dose combination when the FDA has one ("amoxicillin and clavulanate potassium"), otherwise
  one label per salt. A salt with no US label (aceclofenac, serrapeptase) is said to have none, never filled in.
* The label is chosen for the same way of taking it as the product (a tablet gets an oral label, not the injection).
* Every piece is a sentence from the label, with the label's DailyMed address, so the person can read the source.
  Sentences that give an amount (mg, mL, tablets) are left out: the dose is the one the doctor wrote.
* `check_together` looks across several medicines: the same salt twice (a double dose), two of the same kind (two
  painkillers of the NSAID kind), one label naming the other's salt or kind among its interactions or "do not use",
  and the food, alcohol and supplements the labels say to avoid.
Docs: https://open.fda.gov/apis/drug/label/  ·  Licence: https://open.fda.gov/terms/ (public domain, CC0)
"""
from __future__ import annotations

import asyncio
import logging
import re
from datetime import timedelta
from itertools import combinations

import httpx
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.medicine.cdci import form_code
from app.medicine.inn import to_usan
from app.models import MonographCache
from app.models import _now as utcnow

log = logging.getLogger("sushrut.monograph")
URL = "https://api.fda.gov/drug/label.json"
VERSION = "v2"
TTL_FOUND, TTL_MISSING = timedelta(days=30), timedelta(days=7)
SOURCE = "US FDA drug label, via openFDA (public domain)"
LICENCE = "Public domain (openFDA terms: https://open.fda.gov/terms/)"
DISCLAIMER = ("This is the US FDA label for the same salt, quoted for information. It does not replace your doctor or "
              "pharmacist. Take the dose and timing your doctor prescribed, and ask them before changing anything.")
_LIMIT = asyncio.Semaphore(4)       # openFDA allows 240 calls a minute without a key

# The way the product is taken → openFDA route, so a tablet gets the oral label and not the injection's.
_ROUTES: dict[str, list[str]] = {
    **{c: ["ORAL"] for c in ("TAB", "CAP", "SYP", "SUSP", "SOL", "DRY_SYP", "DROPS", "GRANULES", "POWDER", "LOZENGE",
                             "GUM", "DT", "ODT", "CHW", "EFF")},
    "SL_TAB": ["SUBLINGUAL", "ORAL"], "MOUTHWASH": ["ORAL", "DENTAL"],
    "INJ": ["INTRAVENOUS", "INTRAMUSCULAR", "SUBCUTANEOUS"],
    **{c: ["TOPICAL"] for c in ("CREAM", "OINT", "GEL", "LOTION", "TOP_SOL", "SPRAY", "DUSTING_POWDER", "FOAM",
                                "SHAMPOO", "PASTE")},
    "EYE_DROPS": ["OPHTHALMIC"], "EYE_OINT": ["OPHTHALMIC"], "EAR_DROPS": ["AURICULAR (OTIC)"],
    "NASAL_SPRAY": ["NASAL"], "INHALER": ["RESPIRATORY (INHALATION)"], "ROTACAP": ["RESPIRATORY (INHALATION)"],
    "RESPULE": ["RESPIRATORY (INHALATION)"], "VAG_TAB": ["VAGINAL"], "PESSARY": ["VAGINAL"], "SUPP": ["RECTAL"],
    "PATCH": ["TRANSDERMAL"], "IMPLANT": ["SUBCUTANEOUS"],
}
# label fields kept whole for reading across medicines (what this label says about other drugs)
_RAW = {
    "boxed": ["boxed_warning"],
    "contraindications": ["contraindications", "do_not_use"],
    "interactions": ["drug_interactions", "ask_doctor_or_pharmacist", "when_using"],
    "warnings": ["warnings_and_cautions", "warnings", "precautions", "ask_doctor", "stop_use"],
    "patient": ["information_for_patients", "patient_medication_information", "spl_patient_package_insert",
                "spl_medguide"],
}
_READ = {
    "indications": ["indications_and_usage", "purpose"],
    "dosage": ["dosage_and_administration", "directions"],
    "patient": ["information_for_patients", "patient_medication_information", "spl_patient_package_insert",
                "spl_medguide"],
    "adverse": ["adverse_reactions"],
    "pregnancy": ["pregnancy_or_breast_feeding", "pregnancy", "nursing_mothers", "lactation"],
    "stop_use": ["stop_use"], "ask_doctor": ["ask_doctor"], "do_not_use": ["do_not_use"],
    "storage": ["storage_and_handling"],
}
_WANTED = {k for ks in [*_RAW.values(), *_READ.values()] for k in ks}

# How the labels name a kind of medicine (the FDA's "established pharmacologic class"), so a label that warns about
# "NSAIDs" is read as naming ibuprofen and aceclofenac too.
CLASS_WORDS: dict[str, list[str]] = {
    "nonsteroidal anti-inflammatory drug": ["nsaid", "nonsteroidal anti-inflammatory", "non-steroidal anti-inflammatory"],
    "vitamin k antagonist": ["anticoagulant", "blood thinner", "vitamin k antagonist"],
    "anticoagulant": ["anticoagulant", "blood thinner"],
    "factor xa inhibitor": ["anticoagulant", "factor xa inhibitor", "blood thinner"],
    "direct thrombin inhibitor": ["anticoagulant", "thrombin inhibitor", "blood thinner"],
    "p2y12 platelet inhibitor": ["antiplatelet", "platelet inhibitor"],
    "platelet aggregation inhibitor": ["antiplatelet", "platelet aggregation inhibitor", "platelet inhibitor"],
    "proton pump inhibitor": ["proton pump inhibitor", "ppi"],
    "serotonin reuptake inhibitor": ["ssri", "selective serotonin reuptake inhibitor", "serotonergic"],
    "serotonin and norepinephrine reuptake inhibitor": ["snri", "serotonergic"],
    "monoamine oxidase inhibitor": ["maoi", "monoamine oxidase inhibitor", "mao inhibitor"],
    "opioid agonist": ["opioid", "narcotic"],
    "benzodiazepine": ["benzodiazepine", "cns depressant", "sedative"],
    "corticosteroid": ["corticosteroid", "steroid"],
    "angiotensin converting enzyme inhibitor": ["ace inhibitor", "angiotensin converting enzyme inhibitor"],
    "angiotensin 2 receptor blocker": ["angiotensin receptor blocker", "angiotensin ii receptor blocker", "arb"],
    "thiazide diuretic": ["diuretic", "thiazide"], "loop diuretic": ["diuretic", "loop diuretic"],
    "potassium-sparing diuretic": ["potassium-sparing diuretic", "potassium supplement"],
    "sulfonylurea": ["sulfonylurea", "insulin secretagogue"],
    "insulin": ["insulin"],
    "hmg-coa reductase inhibitor": ["statin", "hmg-coa reductase inhibitor"],
    "macrolide": ["macrolide"], "macrolide antimicrobial": ["macrolide"],
    "azole antifungal": ["azole antifungal", "azole"],
    "fluoroquinolone antibacterial": ["fluoroquinolone", "quinolone"],
    "tricyclic antidepressant": ["tricyclic antidepressant", "tricyclic"],
    "beta adrenergic blocker": ["beta blocker", "beta-blocker", "beta-adrenergic blocking"],
    "calcium channel blocker": ["calcium channel blocker"],
    "histamine-1 receptor antagonist": ["antihistamine"],
    "dipeptidyl peptidase 4 inhibitor": ["dpp-4 inhibitor"],
    "antiepileptic": ["antiepileptic", "anticonvulsant"],
}

# ---------------------------------------------------------------- reading the label text

_REF = re.compile(r"\(\s*[\d.,\s]+\)|\[\s*see [^\]]{0,160}\]|\(\s*see [^)]{0,160}\)|\[\s*\d[\d.,\s]*\]", re.I)
_HEADING = re.compile(r"^\s*\d+(?:\.\d+)*\s+(?:[A-Z][A-Z&,/()'-]*\s+){1,6}(?=[A-Z][a-z]|•|$)")
_CAPS = re.compile(r"^(?:(?:[A-Z][A-Z/,'()-]+|&)\s+){1,6}(?=[A-Z][a-z])")   # "PATIENT INFORMATION Metformin ..."
_SUBNUM = re.compile(r"(?<![\d.])\b\d+\.\d+\s+(?=[A-Z][a-z])")
_SPLIT = re.compile(r"(?<=[.!?])\s+(?=[A-Z•\"(])|\s*[•■▪●]\s*|\s{2,}")
_JUNK = re.compile(r"full prescribing information|report suspected|www\.|1-8\d\d|labeling may have been updated|"
                   r"medwatch|this medication guide|revised:|distributed by|manufactured (by|for)|"
                   r"keep out of reach of children|marketing exclusivity|table \d", re.I)
_AMOUNT = re.compile(r"\b\d+(?:[.,]\d+)?\s*(?:-|to)?\s*\d*\s*(?:mg|mcg|µg|g|gm|ml|mL|units?|iu|meq|mmol|tablets?|"
                     r"capsules?|caplets?|teaspoons?|tablespoons?|drops?|puffs?|sprays?|patch(?:es)?|%)\b|mg/kg|/kg\b",
                     re.I)


def _clean(text: str) -> str:
    text = re.sub(r"\s+", " ", text)
    text = _HEADING.sub("", text)
    text = _REF.sub("", text)
    text = _SUBNUM.sub("", text)
    text = re.sub(r"\s+([.,;:])", r"\1", text)
    return re.sub(r"\s{2,}", " ", text).strip()


def sentences(text: str) -> list[str]:
    out = []
    for s in _SPLIT.split(_clean(text or "")):
        s = _CAPS.sub("", s.strip(" ;:-"))
        s = re.sub(r"(^\d{1,2}[.)]\s+|\s+\d{1,2}\.$)", "", s).strip(" ;:-")
        if 18 <= len(s) <= 420 and not _JUNK.search(s) and re.search(r"[a-z]", s):
            out.append(s if s[-1] in ".!?" else s + ".")
    return out


def _uniq(items: list[str], limit: int) -> list[str]:
    seen, out = set(), []
    for s in items:
        k = re.sub(r"\W+", "", s.lower())[:80]
        if k not in seen:
            seen.add(k)
            out.append(s)
        if len(out) >= limit:
            break
    return out


def _pick(sents: list[str], pattern: str, limit: int, *, no_amounts: bool = False) -> list[str]:
    rx = re.compile(pattern, re.I)
    return _uniq([s for s in sents if rx.search(s) and not (no_amounts and _AMOUNT.search(s))], limit)


_TIMING = [  # (key, pattern) — the first sentence matching each is kept as the evidence
    ("with_or_without_food", r"with or without (food|meals?)|regardless of meals|without regard to (food|meals)"),
    ("before_food", r"empty stomach|before (a |the |your )?(meal|meals|breakfast|eating|food)|"
                    r"\b(hour|hours|minutes) before (a |the )?(meal|breakfast|eating)"),
    ("with_food", r"(?<!or )with (food|meals?|a meal|milk|a snack)|after (a )?(meals?|food|eating)|food or milk|"
                  r"(at the start|beginning) of (a |the )?meal|during (a |the )?meal"),
    ("morning", r"in the morning|morning\b|before breakfast|with breakfast"),
    ("night", r"bedtime|at night|in the evening|evening meal|at bed time"),
    ("same_time", r"(at |around |about )*the same time (each|every) day"),
    ("swallow_whole", r"swallow(ed)? (it |them |the \w+ )?whole|do not (crush|chew|break|split|open)"),
    ("water", r"glass of water|with (plenty of )?(water|fluids?|liquid)|drink (plenty of |extra )?(water|fluids)"),
    ("upright", r"upright|do not lie down|lying down"),
    ("shake", r"shake (well|the bottle)"),
    ("missed_dose", r"missed dose|miss a dose|forget to take"),
]
_INTAKE_VERB = r"\b(take|taken|taking|swallow\w*|chew\w*|dissolve\w*|mix\w*|shake|apply|applied|instil\w*|inhale\w*|spray|given|use)\b"
_INTAKE = (r"\b(food|meals?|empty stomach|breakfast|lunch|dinner|bedtime|night|morning|evening|water|milk|juice|whole|"
           r"crush\w*|same time|each day|every day|daily|hours?|missed|shake|upright|lie down|antacid|before|after|"
           r"swallow\w*|chew\w*|dissolve\w*)\b")
_NOT_INTAKE = (r"monitor|individuali[sz]|titrat|pharmacokinetic|clinical (stud|trial)|in (patients|subjects) (with|who)|"
               r"renal|hepatic impairment|pediatric|geriatric|creatinine|bioavailab|AUC|C ?max|plasma|"
               r"tell your (doctor|healthcare)|read this (information|medication guide)")
_AVOID = (r"\b(alcohol\w*|grapefruit|caffeine|coffee|smok\w*|tobacco|herbal|botanical\w*|st\.? john'?s wort|"
          r"dairy|leafy|vitamin k|sun ?light|sun exposure|sunlamps?|tanning|driv(e|ing)|machinery|antacids?|"
          r"supplements?|salt substitutes?|high-fat|fatty meal)\b")
_NOT_AVOID = (r"clinical impact|AUC|C ?max|plasma|pharmacokinetic|mechanism|stud(y|ies)|^take with|in vitro|"
              r"\bcontains?\b|inactive|excipient|does not affect")
_SERIOUS = (r"call (your|a) (doctor|healthcare provider)|get (medical|emergency) help|seek (immediate )?medical|"
            r"stop (taking|using|use)|go to the nearest|emergency room|right away")
_INTERACT = r"contraindicat|avoid|do not|increase|decrease|risk|monitor|not recommended|ask a doctor|reduce|bleed"


def _common_effects(adverse: list[str], patient: list[str]) -> tuple[list[str], str | None]:
    for s in [*adverse, *patient]:
        m = re.search(r"(most common|most commonly|commonly reported|common side effects|common adverse reactions)"
                      r"[^:]*?(?:are|include|were|:)\s*:?\s*(.+)", s, re.I)
        if not m:
            continue
        items = [re.sub(r"^(and|or)\s+", "", x.strip(" .;()")) for x in re.split(r",|;|\band\b|\bor\b", m.group(2))]
        items = [x for x in items if 2 < len(x) <= 48 and not re.search(r"\d+%|incidence|placebo", x, re.I)]
        if items:
            return _uniq(items, 12), s
    return [], None


def extract(raw: dict[str, str]) -> dict:
    """The parts of one label that people read, as sentences quoted from it."""
    S = {k: sentences(v) for k, v in raw.items()}
    every = [s for v in S.values() for s in v]
    how = [x for x in [*S.get("dosage", []), *S.get("patient", [])]
           if re.search(_INTAKE_VERB, x, re.I) and not re.search(_NOT_INTAKE, x, re.I)]
    intake = _pick(how, _INTAKE, 10, no_amounts=True)
    timing = []
    for key, pat in _TIMING:
        hit = next((s for s in [*S.get("dosage", []), *S.get("patient", [])]
                    if re.search(pat, s, re.I) and not _AMOUNT.search(s)), None)
        hit = hit or next((s for s in [*S.get("dosage", []), *S.get("patient", [])] if re.search(pat, s, re.I)), None)
        if hit and not (key == "with_food" and any(t["key"] == "with_or_without_food" for t in timing)):
            timing.append({"key": key, "quote": hit})
    common, common_quote = _common_effects(S.get("adverse", []), S.get("patient", []))
    overview = _pick(S.get("indications", []), r"indicated|used|use[sd]? (to|for)|relieve|treat|reduce|prevent|for ",
                     3) or S.get("indications", [])[:2]
    return {
        "overview": overview,
        "how_to_take": intake,
        "timing": timing,
        "common_side_effects": common,
        "common_side_effects_quote": common_quote,
        "see_doctor_if": _uniq([*S.get("stop_use", [])[:6], *_pick(S.get("patient", []), _SERIOUS, 6)], 8),
        "boxed_warning": S.get("boxed", [])[:4],
        "do_not_use": _uniq([*S.get("contraindications", [])[:5], *S.get("do_not_use", [])[:4]], 6),
        "ask_doctor_first": _uniq([*S.get("ask_doctor", [])[:6], *S.get("warnings", [])[:6]], 8),
        "pregnancy": S.get("pregnancy", [])[:3],
        "interactions": _pick(S.get("interactions", []), _INTERACT, 8),
        "avoid": _pick([x for x in every if not re.search(_NOT_AVOID, x, re.I)], _AVOID, 8),
        "storage": S.get("storage", [])[:2],
    }


# ---------------------------------------------------------------- fetching and caching

def routes_for(form: str | None, dose_form: str | None = None) -> list[str]:
    code = (form or "").upper()
    if code not in _ROUTES:
        code = form_code(dose_form or form or "")
    return _ROUTES.get(code, [])


def _parts(name: str) -> list[str]:
    return [p.strip() for p in re.split(r"\s+AND\s+|,\s*", name.upper()) if p.strip()]


def _stem(usan: str) -> str:
    """'clavulanic acid' → 'CLAVULA' (the FDA writes 'clavulanate potassium'); 'acetaminophen' → 'ACETAMINOP'."""
    word = max(usan.upper().replace(" ACID", "").split(), key=len)
    return word[:max(5, len(word) - 3)]


def _names(usan: str) -> list[str]:
    """How the FDA may write one salt: 'clavulanic acid' is also 'clavulanate'."""
    out = [usan]
    if usan.endswith("ic acid"):
        out.append(usan[: -len("ic acid")] + "ate")
    if m := re.fullmatch(r"(sodium|potassium|calcium|magnesium) (\w+)", usan):
        out.append(f"{m.group(2)} {m.group(1)}")
    return out


def _best(results: list[dict], usans: list[str]) -> dict | None:
    stems = [_stem(u) for u in usans]

    def fits(r: dict) -> bool:
        names = r.get("openfda", {}).get("generic_name") or []
        if not names:
            return False
        parts = _parts(names[0])
        return len(parts) == len(usans) and all(any(st in p for p in parts) for st in stems)
    fit = [r for r in results if fits(r)]
    fit.sort(key=lambda r: (-sum(1 for k in _WANTED if k in r), -int(r.get("effective_time") or 0)))
    if not fit:
        return None
    best = dict(fit[0])
    if not best.get("openfda", {}).get("pharm_class_epc"):   # some labels leave the kind out; another one names it
        epc = next((r["openfda"]["pharm_class_epc"] for r in fit if r.get("openfda", {}).get("pharm_class_epc")), [])
        best["openfda"] = {**best.get("openfda", {}), "pharm_class_epc": epc}
    return best


async def _search(client: httpx.AsyncClient, search: str) -> list[dict] | None:
    params = {"search": search, "limit": 25}
    if key := get_settings().openfda_api_key:
        params["api_key"] = key
    async with _LIMIT:
        try:
            r = await client.get(URL, params=params)
        except httpx.HTTPError as e:
            log.warning("openFDA unreachable: %s", e)
            return None
    if r.status_code == 404:
        return []
    if r.status_code >= 400:
        log.warning("openFDA %s for %s", r.status_code, search)
        return None
    return r.json().get("results", [])


def _classes(best: dict) -> list[str]:
    """The kind of medicine: the FDA's class when the label carries one, else the kinds its own opening words name
    ("Warfarin sodium is an anticoagulant", "a proton pump inhibitor (PPI) indicated for")."""
    out = [re.sub(r"\s*\[epc\]$", "", c.lower()) for c in best.get("openfda", {}).get("pharm_class_epc", [])]
    text = " ".join([" ".join(best.get("indications_and_usage", []))[:1500],
                     " ".join(best.get("description", []))[:800],
                     " ".join(best.get("mechanism_of_action", []))[:600]]).lower()
    for kind in CLASS_WORDS:
        if kind not in out and re.search(rf"(\b(is|are)|,) (an?|the) {re.escape(kind)}", text):
            out.append(kind)
    if "anticoagulant" not in out and re.search(r"(\b(is|are)|,) an? (oral )?anticoagulant", text):
        out.append("anticoagulant")
    return out


def _payload(best: dict, generics: list[str], route: str | None) -> dict:
    raw = {}
    for k, keys in {**_RAW, **_READ}.items():
        texts = [" ".join(best[x]) for x in keys if best.get(x)]
        if texts:
            raw[k] = " ".join(texts)[:16000]
    ofda = best.get("openfda", {})
    return {
        "found": True,
        "covers": generics,
        "raw": {k: _clean(raw[k]) for k in _RAW if k in raw},
        "read": extract(raw),
        "classes": _classes(best),
        "meta": {
            "source": SOURCE, "licence": LICENCE,
            "us_name": (ofda.get("generic_name") or [""])[0].title(),
            "us_brand": (ofda.get("brand_name") or [""])[0].title() or None,
            "route": (ofda.get("route") or [route or ""])[0].title() or None,
            "kind": "prescription" if "PRESCRIPTION" in " ".join(ofda.get("product_type", [])) else "over the counter",
            "set_id": best.get("set_id"), "effective_time": best.get("effective_time"),
            "url": f"https://dailymed.nlm.nih.gov/dailymed/lookup.cfm?setid={best.get('set_id')}",
        },
    }


async def label_for(db: AsyncSession, generics: list[str], routes: list[str]) -> dict | None:
    """One FDA label covering exactly these salts, for one of these routes when the FDA has one. {"found": False}
    when there is none; None when openFDA could not be asked (busy or unreachable), so nothing is cached."""
    generics = sorted({g.lower() for g in generics if g})
    if not generics:
        return {"found": False}
    key = f"{VERSION}:{'+'.join(generics)}:{'|'.join(routes)}"[:120]
    cached = (await db.scalars(select(MonographCache).where(MonographCache.generic == key))).first()
    if cached and cached.payload:
        ttl = TTL_FOUND if cached.payload.get("found") else TTL_MISSING
        if utcnow() - cached.fetched_at < ttl:
            return cached.payload
    usans = [to_usan(g) for g in generics]
    query = " AND ".join("(" + " ".join(f'openfda.generic_name:"{n}"' for n in _names(u)) + ")" for u in usans)
    tries = ([f"{query} AND ({' '.join(f'openfda.route:{chr(34)}{r}{chr(34)}' for r in routes)})"] if routes else [])
    tries.append(query)
    best, asked = None, False
    async with httpx.AsyncClient(timeout=20) as client:
        for q in tries:
            results = await _search(client, q)
            if results is None:
                continue
            asked = True
            if best := _best(results, usans):
                break
    if not asked:
        return cached.payload if cached and cached.payload else None
    payload = _payload(best, generics, routes[0] if routes else None) if best else {"found": False, "covers": generics}
    if cached:
        cached.payload, cached.fetched_at, cached.source = payload, utcnow(), "openfda"
    else:
        db.add(MonographCache(generic=key, payload=payload, source="openfda"))
    await db.commit()
    return payload


async def labels_for(db: AsyncSession, generics: list[str], routes: list[str]) -> tuple[list[dict], list[str], bool]:
    """Labels covering every salt: the combination's own label when there is one, otherwise one per salt.
    Returns (labels, salts with no label, whether openFDA could be asked)."""
    gs = list(dict.fromkeys(g.lower() for g in generics if g))
    if not gs:
        return [], [], True
    if len(gs) > 1:
        combo = await label_for(db, gs, routes)
        if combo and combo.get("found"):
            return [combo], [], True
    singles = [await label_for(db, [g], routes) for g in gs]   # one at a time: they share one database session
    labels = [s for s in singles if s and s.get("found")]
    missing = [g for g, s in zip(gs, singles) if s is not None and not s.get("found")]
    return labels, missing, all(s is not None for s in singles)


def _label_out(lab: dict) -> dict:
    return {"covers": lab["covers"], **lab["read"], **lab["meta"]}


async def details(db: AsyncSession, composition: list[dict], form: str | None, dose_form: str | None) -> dict:
    generics = [c.get("generic", "") for c in composition or []]
    labels, missing, asked = await labels_for(db, generics, routes_for(form, dose_form))
    return {"labels": [_label_out(lab) for lab in labels], "no_label_for": missing,
            "service_unavailable": not asked, "source": SOURCE, "licence": LICENCE, "disclaimer": DISCLAIMER}


# ---------------------------------------------------------------- several medicines together

def _terms(generic: str, lab: dict | None) -> list[str]:
    words = {generic.lower(), to_usan(generic)}
    if lab and lab.get("found"):
        for c in lab.get("classes", []):
            words |= {c, *CLASS_WORDS.get(c, [])}
    return sorted(w for w in words if len(w) >= 3)


def _mention(text: str, terms: list[str]) -> tuple[str, str] | None:
    """The first sentence of `text` that names one of `terms`, with the term."""
    for s in sentences(text):
        for t in terms:
            if re.search(rf"(?<![\w-]){re.escape(t)}(?:s|es)?(?![\w-])", s, re.I):
                return s, t
    return None


def _severity(section: str, sentence: str) -> str:
    if section in ("contraindications", "boxed") or re.search(
            r"contraindicat|do not (use|take|give)|must not|should not be (used|taken|given)", sentence, re.I):
        return "avoid"
    return "caution"


_LOCAL = {"TOPICAL": "topical", "OPHTHALMIC": "eye", "NASAL": "nose", "AURICULAR (OTIC)": "ear"}


def _site(routes: list[str]) -> str:
    """'topical', 'eye', 'nose' or 'ear' when a medicine is only used there; '' when it reaches the whole body
    (by mouth, injection, patch, inhaler…) or the route is not known."""
    sites = {_LOCAL.get(r) for r in routes}
    return sites.pop() if len(sites) == 1 and None not in sites else ""


async def check_together(db: AsyncSession, meds: list[dict]) -> dict:
    """meds: [{"name": shown name, "generics": [...], "routes": [...]}] → findings across them, each with the label
    sentence it rests on. Within one medicine its own salts are not compared (they were combined on purpose)."""
    from app.medicine import service

    per_med: list[list[tuple[str, dict | None]]] = []
    for m in meds:
        rows = []
        for g in dict.fromkeys(x.lower() for x in m.get("generics", []) if x):
            lab = await label_for(db, [g], m.get("routes") or [])
            if not (lab and lab.get("found")) and len(m.get("generics", [])) > 1:
                combo = await label_for(db, m["generics"], m.get("routes") or [])
                lab = combo if combo and combo.get("found") else lab
            rows.append((g, lab))
        per_med.append(rows)

    findings: list[dict] = []
    seen: set[tuple] = set()

    def add(f: dict) -> None:
        k = (f["kind"], tuple(sorted([(f["a"], f.get("salt_a")), (f["b"], f.get("salt_b"))])))
        if k not in seen:
            seen.add(k)
            findings.append(f)

    for i, j in combinations(range(len(meds)), 2):
        a_name, b_name = meds[i]["name"], meds[j]["name"]
        for ga, la in per_med[i]:
            for gb, lb in per_med[j]:
                if ga == gb:
                    add({"kind": "same_salt", "severity": "avoid", "a": a_name, "b": b_name, "salt_a": ga,
                         "salt_b": gb, "text": f"Both contain {ga}. Taking both can double the dose of {ga}."})
                    continue
                ca = set((la or {}).get("classes", []))
                cb = set((lb or {}).get("classes", []))
                if shared := sorted(ca & cb):
                    add({"kind": "same_kind", "severity": "caution", "a": a_name, "b": b_name, "salt_a": ga,
                         "salt_b": gb, "kind_name": shared[0],
                         "text": f"{ga.capitalize()} and {gb} are both a {shared[0]}, so they add to each other.",
                         "url": (la or {}).get("meta", {}).get("url")})
                for (src, lab, other, other_lab, x_name, y_name, gx, gy) in (
                        ("a", la, gb, lb, a_name, b_name, ga, gb), ("b", lb, ga, la, b_name, a_name, gb, ga)):
                    if not (lab and lab.get("found")):
                        continue
                    terms = _terms(other, other_lab)
                    for section in ("boxed", "contraindications", "interactions", "warnings", "patient"):
                        hit = _mention(lab.get("raw", {}).get(section, ""), terms)
                        if hit:
                            add({"kind": "label_mentions", "severity": _severity(section, hit[0]), "a": x_name,
                                 "b": y_name, "salt_a": gx, "salt_b": gy, "term": hit[1], "section": section,
                                 "quote": hit[0], "label": lab["meta"]["us_name"], "url": lab["meta"]["url"]})
                            break

    every = [g for rows in per_med for g, _ in rows]
    # DDInter pairs: only between two different medicines, only Major or Moderate, credited with its licence.
    from app.medicine import ddinter
    from app.medicine.inn import interaction_key

    where: dict[str, list[tuple[int, str]]] = {}
    for i, rows in enumerate(per_med):
        site = _site(meds[i].get("routes") or [])
        for g, _ in rows:
            where.setdefault(interaction_key(f"{g}@{site}" if site else g), []).append((i, g))
    for d in await service.interactions(db, list(where)):
        if d["severity"] not in ddinter.SHOWN:
            continue
        from_ddinter = ddinter.is_ddinter(d["source"])
        for i, ga in where.get(d["a"], []):
            for j, gb in where.get(d["b"], []):
                if i == j:
                    continue  # salts combined in one medicine on purpose
                add({"kind": "listed_interaction", "severity": "avoid" if d["severity"] == "Major" else "caution",
                     "a": meds[i]["name"], "b": meds[j]["name"], "salt_a": ga, "salt_b": gb, "level": d["severity"],
                     "source": ddinter.CREDIT if from_ddinter else d["source"],
                     "licence": ddinter.LICENCE if from_ddinter else None,
                     "url": ddinter.URL if from_ddinter else None})
    has_ddinter = await service.has_interactions(db, "ddinter")
    banned = await service.banned_check(db, every)

    avoid = []
    for m, rows in zip(meds, per_med):
        for g, lab in rows:
            if lab and lab.get("found"):
                for s in lab["read"].get("avoid", [])[:4]:
                    avoid.append({"medicine": m["name"], "salt": g, "quote": s, "url": lab["meta"]["url"]})
    order = {"avoid": 0, "caution": 1}
    findings.sort(key=lambda f: (order.get(f["severity"], 2), f["kind"] != "same_salt"))
    no_label = sorted({g for rows in per_med for g, lab in rows if lab is not None and not lab.get("found")})
    unavailable = any(lab is None for rows in per_med for _, lab in rows)
    return {"findings": findings, "avoid": _uniq_dicts(avoid, 12), "banned_fdc": banned, "no_label_for": no_label,
            "service_unavailable": unavailable, "source": SOURCE, "licence": LICENCE,
            "interaction_source": ddinter.credit() if has_ddinter else None,
            "note": (("Only what the labels and DDInter's major and moderate pairs say is shown. " if has_ddinter
                      else "Only what the labels say is shown. ")
                     + "No warning here does not mean the medicines are safe together: "
                     "ask your doctor or pharmacist before taking them together."),
            "disclaimer": DISCLAIMER}


def _uniq_dicts(items: list[dict], limit: int) -> list[dict]:
    seen, out = set(), []
    for it in items:
        k = re.sub(r"\W+", "", it["quote"].lower())[:80]
        if k not in seen:
            seen.add(k)
            out.append(it)
    return out[:limit]
