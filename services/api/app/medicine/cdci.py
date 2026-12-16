"""Common Drug Codes for India (CDCI): the government's brand -> salt list, read into catalogue rows.

CDCI is published by NRCeS at C-DAC, Pune for the Ministry of Health (MoHFW) as a flat-file package of tab-separated
masters. Licence: Creative Commons Attribution 4.0 (CC BY 4.0); the package may be redistributed and used to build
products and services within India. Credit "Common Drug Codes for India, © C-DAC / NRCeS, CC BY 4.0" wherever the
data is shown. Brand names belong to their owners. C-DAC does not warrant that the content is complete or current.
See services/api/catalogue/cdci/License.txt.

Every brand row names its salts and strengths in full, in one fixed pattern:

    Flucret (caffeine and chlorphenamine maleate and paracetamol and phenylephrine hydrochloride)
        30 mg + 4 mg + 500 mg + 10 mg oral tablet

so the composition is read from the brand row itself (one strength per salt, in the same order), and the generic
row it points to (a SNOMED CT clinical drug: the same salts, strengths and dose form) is kept as `generic_ref`.
Brands with the same generic_ref are the same medicine; across sources (Jan Aushadhi) the composition key, dose
form and release type decide, as for every other source.

Pure Python (no database) so it can be tested and reused offline.
"""
from __future__ import annotations

import csv
import gzip
import io
import re
from dataclasses import dataclass, field
from pathlib import Path

from app.medicine.parse import _SALTS, _norm_unit, clean_generic

SOURCE = "cdci"
CREDIT = "Common Drug Codes for India (CDCI), © C-DAC / NRCeS, CC BY 4.0"
SOURCE_URL = "https://www.nrces.in/services/national-releases"

_UNIT = (r"(?:million\s+units?|million\s+iu|lakh\s+units?|miu|mg|mcg|micrograms?|ng|nanograms?|ug|µg|ul|"
         r"microlitres?|nl|g|grams?|iu|units?|%|mmol|ml|meq|kiu|u|cfu)")
_PER = (r"(?:ml|g|vial|ampoule|ampule|dose|actuation|spray|sachet|cartridge|application|drop|tablet|capsule|unit|"
        r"pre-?filled\s+syringe|syringe|bottle|l|litre|mg|cm2|hour|hr|patch|pen|puff|lozenge|suppository|pessary|"
        r"kit|bag|piece)")
_TOK = rf"\d+(?:\.\d+)?\s*{_UNIT}(?:\s*(?:w/w|w/v|v/v))?(?:\s*/\s*(?:\d+(?:\.\d+)?\s*)?{_PER}\b)?"
_STRENGTHS = re.compile(rf"^((?:{_TOK})(?:\s*\+\s*(?:{_TOK}))*)\s*(.*)$", re.I)
_ONE = re.compile(rf"(\d+(?:\.\d+)?)\s*({_UNIT})(\s*(?:w/w|w/v|v/v))?(?:\s*/\s*(\d+(?:\.\d+)?)?\s*({_PER}))?", re.I)
# brand name, then the salts in brackets, then strengths and dose form
_BRAND = re.compile(r"^(.*?)\s*\((.*)\)\s*(.*)$")

# dose form as CDCI words it -> the catalogue's form code (app/medicine/parse.py FORMS); first match wins
_FORM_CODES: list[tuple[str, str]] = [
    ("eye ointment", "EYE_OINT"), ("ear and eye", "DROPS"), ("eye and nose", "DROPS"), ("eye", "EYE_DROPS"),
    ("ear drops", "EAR_DROPS"), ("nasal spray", "NASAL_SPRAY"), ("nasal", "DROPS"),
    ("powder for oral suspension", "DRY_SYP"), ("granules for oral suspension", "DRY_SYP"), ("for oral syrup", "DRY_SYP"),
    ("for oral solution", "POWDER"), ("for injection", "INJ"), ("for infusion", "INJ"), ("injection", "INJ"),
    ("infusion", "INJ"), ("nebuli", "RESPULE"), ("pressurized", "INHALER"), ("powder for inhalation", "ROTACAP"),
    ("vapor inhalation", "INHALER"), ("inhalation", "RESPULE"), ("mouthwash", "MOUTHWASH"), ("gargle", "MOUTHWASH"),
    ("vaginal tablet", "VAG_TAB"), ("pessary", "PESSARY"), ("suppository", "SUPP"), ("sublingual", "SL_TAB"),
    ("lozenge", "LOZENGE"), ("tablet", "TAB"), ("capsule", "CAP"), ("oral syrup", "SYP"), ("syrup", "SYP"),
    ("oral suspension", "SUSP"), ("oral solution", "SOL"), ("oral emulsion", "SOL"), ("oral drops", "DROPS"),
    ("cutaneous cream", "CREAM"), ("cream", "CREAM"), ("ointment", "OINT"), ("gel", "GEL"), ("lotion", "LOTION"),
    ("shampoo", "SHAMPOO"), ("patch", "PATCH"), ("cutaneous solution", "TOP_SOL"), ("cutaneous spray", "SPRAY"),
    ("cutaneous powder", "DUSTING_POWDER"), ("foam", "FOAM"), ("granules", "GRANULES"), ("powder", "POWDER"),
    ("suspension", "SUSP"), ("solution", "SOL"), ("drops", "DROPS"), ("spray", "SPRAY"), ("gum", "GUM"),
    ("implant", "IMPLANT"), ("paste", "PASTE"),
]
# release type, from the dose form words only (the brand's own suffix is not trusted for this)
_RELEASE_CODES: list[tuple[str, str]] = [
    ("prolonged-release", "SR"), ("extended-release", "SR"), ("modified-release", "MR"), ("gastro-resistant", "DR"),
    ("orodispersible", "ODT"), ("dispersible", "DT"), ("effervescent", "EFF"), ("chewable", "CHW"),
]
# salt words that do not change what the medicine is (water of crystallisation, pharmacopoeia marks)
_NOT_A_SALT = {"dihydrate", "monohydrate", "trihydrate", "anhydrous", "ip", "bp", "usp"}
# salt forms the shared parser does not list; folded to the word it does know before reading
_MORE_SALTS = [(re.compile(r"\b(di|mono)hydrochloride\b", re.I), "hydrochloride"),
               (re.compile(r"\b(hyclate|malate|embonate|bisulfate|bisulphate|hemifumarate|erbumine)\b", re.I), "")]


# what is left when the metal is stripped from an inorganic salt: then the whole name is the medicine
# ("calcium carbonate" and "magnesium carbonate" must not both become "carbonate")
_ANIONS = {"carbonate", "hydroxide", "oxide", "chloride", "citrate", "sulfate", "sulphate", "phosphate", "gluconate",
           "lactate", "acetate", "bicarbonate", "trisilicate", "iodide", "fumarate", "ascorbate", "aspartate",
           "glycinate", "bisglycinate", "orotate", "succinate", "picolinate", "pidolate", "glycerophosphate",
           "polymaltose", "sucrose", "hydroxide polymaltose", "bromide", "fluoride", "nitrate", "silicate"}


def generic_of(label: str) -> str:
    """The medicine a label names, without its salt form: 'pantoprazole sodium' -> 'pantoprazole'."""
    folded = _fold_salts(label)[0]
    g = clean_generic(folded)
    if not g or g in _ANIONS or g.split()[-1] in _ANIONS and len(g.split()) == 1:
        g = re.sub(r"\b(dihydrate|monohydrate|trihydrate|anhydrous)\b", " ", label.lower())
        g = re.sub(r"\s+", " ", g).strip()
    return g


def _fold_salts(label: str) -> tuple[str, list[str]]:
    """Returns the label with salt words the shared parser does not know folded or removed, and those words."""
    extra: list[str] = []
    for pat, repl in _MORE_SALTS:
        extra += [m.group(0).lower() for m in pat.finditer(label)] if not repl else []
        label = pat.sub(repl, label)
    return label, extra


def form_code(dose_form: str) -> str:
    t = dose_form.lower()
    return next((code for words, code in _FORM_CODES if words in t), "")


def release_code(dose_form: str) -> str:
    t = dose_form.lower()
    if "conventional release and prolonged-release" in t:
        return "SR"  # bilayer: one part now, one part slowly
    return next((code for words, code in _RELEASE_CODES if words in t), "IR")


def salt_words(label: str) -> str:
    """'metoprolol succinate' -> 'succinate'; 'paracetamol' -> ''. Two medicines with the same salt but a
    different salt form (metoprolol succinate and metoprolol tartrate) are not the same medicine."""
    label, extra = _fold_salts(label)
    words = {m.group(1).lower() for m in _SALTS.finditer(label)} | set(extra)
    words = {"hydrochloride" if w == "hcl" else "sulfate" if w == "sulphate" else w for w in words} - _NOT_A_SALT
    return " ".join(sorted(words))


def _strength(token: str) -> dict:
    m = _ONE.search(token)
    if not m:
        return {"strength": None, "unit": None, "per": None}
    value, unit = float(m.group(1)), re.sub(r"\s+", " ", m.group(2).lower())
    unit = {"microgram": "mcg", "micrograms": "mcg", "ug": "mcg", "µg": "mcg", "nanogram": "ng", "nanograms": "ng",
            "gram": "g", "grams": "g", "microlitre": "ul", "microlitres": "ul", "unit": "iu", "units": "iu",
            "u": "iu"}.get(unit, unit)
    if not unit.startswith(("million", "lakh")) and unit != "miu":
        unit = _norm_unit(unit + (m.group(3) or ""))
    if unit.startswith("million") or unit == "miu":
        value, unit = value * 1_000_000, "iu"
    elif unit.startswith("lakh unit"):
        value, unit = value * 100_000, "iu"
    elif unit == "g":
        value, unit = value * 1000, "mg"
    elif unit == "mcg" and value >= 1000:
        value, unit = value / 1000, "mg"
    per = None
    if m.group(5):
        per_unit = re.sub(r"\s+", "", m.group(5).lower())
        if per_unit in ("ml", "g", "l", "litre", "dose", "actuation", "spray", "puff", "drop", "cm2", "hour", "hr"):
            per = f"{float(m.group(4) or 1):g}{per_unit}"
        # "per vial", "per tablet", "per sachet": the amount in one unit, which is what a strength already means
    return {"strength": round(value, 6), "unit": unit, "per": per}


def ingredient_key(i: dict) -> str:
    """Same format as app.medicine.parse.Ingredient.key(), so Jan Aushadhi and CDCI keys compare."""
    if i.get("strength") is None:
        return i["generic"]
    s = f"{i['strength']:g}{i['unit']}"
    return f"{i['generic']}:{s}/{i['per']}" if i.get("per") else f"{i['generic']}:{s}"


@dataclass
class CdciBrand:
    id: str                      # SNOMED CT id of the branded product
    brand: str                   # "Crocin Advance"
    full_name: str               # the row as published
    composition: list[dict] = field(default_factory=list)   # generic, label, salt, strength, unit, per
    dose_form: str = ""          # "prolonged-release oral tablet"
    form: str = ""               # TAB, CAP, SYP …
    release: str = "IR"
    generic_ref: str = ""        # SNOMED CT id of the generic (clinical drug)
    generic_name: str = ""
    manufacturer: str = ""
    updated_on: str = ""

    @property
    def composition_key(self) -> str:
        return "+".join(sorted(ingredient_key(i) for i in self.composition))

    @property
    def complete(self) -> bool:
        """Every salt has a strength: only then can it be compared with other medicines."""
        return bool(self.composition) and all(i.get("strength") is not None for i in self.composition)


def parse_brand_name(full: str, supplier: str = "") -> tuple[str, list[dict], str] | None:
    """'Pan-D (domperidone and pantoprazole sodium) 30 mg + 40 mg gastro-resistant … capsule'
    -> ('Pan-D', [{domperidone 30 mg}, {pantoprazole sodium 40 mg}], 'gastro-resistant … capsule')."""
    m = _BRAND.match(full.strip())
    if not m:
        return None
    brand, salts, rest = m.group(1).strip(), m.group(2), m.group(3).strip()
    s = _STRENGTHS.match(rest)
    if not s:
        return None
    labels = [x.strip() for x in re.split(r"\s+and\s+", salts) if x.strip()]
    tokens = [x.strip() for x in re.split(r"\s*\+\s*", s.group(1)) if x.strip()]
    if not brand or not labels or len(labels) != len(tokens):
        return None
    dose_form = s.group(2).strip()
    if supplier and dose_form.lower().endswith(supplier.lower()):
        dose_form = dose_form[: -len(supplier)].strip()       # a few rows carry the supplier after the form
    comp = []
    for label, tok in zip(labels, tokens):
        generic = generic_of(label)
        comp.append({"generic": generic, "label": label.lower(), "salt": salt_words(label), **_strength(tok)})
    return brand, comp, dose_form


def _open(folder: Path, stem: str) -> io.TextIOBase:
    for name in (f"{stem}.txt", f"{stem}.txt.gz", f"{stem}.tsv", f"{stem}.tsv.gz"):
        p = folder / name
        if p.exists():
            raw = gzip.open(p, "rb") if name.endswith(".gz") else p.open("rb")
            return io.TextIOWrapper(raw, encoding="utf-8-sig", newline="")
    raise FileNotFoundError(f"{stem}.txt not found in {folder}")


def _rows(folder: Path, stem: str) -> list[dict]:
    with _open(folder, stem) as f:
        return [{k.strip(): (v or "").strip() for k, v in r.items() if k is not None and isinstance(v, (str, type(None)))}
                for r in csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE)]


def read_cdci(folder: Path | str) -> tuple[list[CdciBrand], dict]:
    """Read BrandMaster, GenericMaster and SupplierMaster from an unpacked CDCI flat-file package (plain or .gz).
    Returns the brands that could be read in full, and counts of what was skipped and why."""
    folder = Path(folder)
    generics = {r["Identifier"]: r for r in _rows(folder, "GenericMaster")}
    suppliers = {r["Identifier"]: r.get("Supplier Name", "") for r in _rows(folder, "SupplierMaster")}
    out: list[CdciBrand] = []
    stats = {"rows": 0, "read": 0, "unreadable": 0, "no_strength": 0}
    for r in _rows(folder, "BrandMaster"):
        stats["rows"] += 1
        full = r.get("Brand Name", "")
        supplier = suppliers.get(r.get("Supplier Identifier", ""), "")
        parsed = parse_brand_name(full, supplier)
        if not parsed:
            stats["unreadable"] += 1
            continue
        brand, comp, dose_form = parsed
        g = generics.get(r.get("Generic Identifier", ""), {})
        b = CdciBrand(id=r["Identifier"], brand=brand, full_name=full, composition=comp, dose_form=dose_form,
                      form=form_code(dose_form), release=release_code(dose_form),
                      generic_ref=r.get("Generic Identifier", ""), generic_name=g.get("Generic Name", ""),
                      manufacturer=supplier, updated_on=r.get("last_updated_on", ""))
        if not b.complete:
            stats["no_strength"] += 1
        stats["read"] += 1
        out.append(b)
    return out, stats
