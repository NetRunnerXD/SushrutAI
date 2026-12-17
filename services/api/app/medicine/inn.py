"""Name normalisation between Indian (INN/BP-style) names and US (USAN) names used by openFDA.

Indian labels follow INN / Indian Pharmacopoeia naming; openFDA uses USAN. Only well-established
synonyms are listed (WHO INN vs USAN). Spelling variants common on Indian strips are folded in.
"""

import re

INN_TO_USAN = {
    "paracetamol": "acetaminophen",
    "salbutamol": "albuterol",
    "levosalbutamol": "levalbuterol",
    "glibenclamide": "glyburide",
    "adrenaline": "epinephrine",
    "noradrenaline": "norepinephrine",
    "lignocaine": "lidocaine",
    "rifampicin": "rifampin",
    "mesalazine": "mesalamine",
    "pethidine": "meperidine",
    "isoprenaline": "isoproterenol",
    "ciclosporin": "cyclosporine",
    "frusemide": "furosemide",
    "bendroflumethiazide": "bendroflumethiazide",
    "thyroxine": "levothyroxine",
    "orciprenaline": "metaproterenol",
    "dicycloverine": "dicyclomine",
    "chlorphenamine": "chlorpheniramine",
    "colecalciferol": "cholecalciferol",
    "aciclovir": "acyclovir",
    "valaciclovir": "valacyclovir",
    "amoxicillin": "amoxicillin",
    "cefalexin": "cephalexin",
    "sulfamethoxazole": "sulfamethoxazole",
    "co-trimoxazole": "sulfamethoxazole and trimethoprim",
    "beclometasone": "beclomethasone",
    "dexamethasone": "dexamethasone",
    "betamethasone": "betamethasone",
    "oxetacaine": "oxethazaine",
    "hyoscine butylbromide": "scopolamine butylbromide",
    "methylthioninium": "methylene blue",
    "phytomenadione": "phytonadione",
    "pentazocine": "pentazocine",
    "dothiepin": "dosulepin",
}

# Spelling variants on Indian labels -> INN
VARIANTS = {
    # Indian-label / BAN names -> the names DDInter and INN use (so interactions match)
    "acetylsalicylic acid": "aspirin",
    "levocetrizine": "levocetirizine",  # misspelling used in the CDSCO gazette list
    "cetrizine": "cetirizine",
    "paracetamole": "paracetamol",
    "lignocaine": "lidocaine",
    "adrenaline": "epinephrine",
    "noradrenaline": "norepinephrine",
    "sulphamethoxazole": "sulfamethoxazole",
    "sulphasalazine": "sulfasalazine",
    "sulphadiazine": "sulfadiazine",
    "diethyl carbamazine": "diethylcarbamazine",
    "oestradiol": "estradiol",
    "cephalexin monohydrate": "cefalexin",
    "amoxycillin": "amoxicillin",
    "cephalexin": "cefalexin",
    "levothyroxine": "levothyroxine",
    "thyroxine sodium": "levothyroxine",
    "frusemide": "furosemide",
    "clavulanic acid": "clavulanic acid",
    "clavulanate": "clavulanic acid",
    "acetaminophen": "paracetamol",
    "albuterol": "salbutamol",
    "glyburide": "glibenclamide",
    "vitamin d3": "colecalciferol",
    "cholecalciferol": "colecalciferol",
    "metformin": "metformin",
    "pantoprazole": "pantoprazole",
    "esomeprazole magnesium": "esomeprazole",
    "rabeprazole": "rabeprazole",
    "domperidone": "domperidone",
    "cetirizine": "cetirizine",
    "levocetirizine": "levocetirizine",
    "ors": "oral rehydration salts",
    # US (USAN) and older Indian names -> the INN that the CDCI catalogue uses, so NPPA ceiling prices and
    # Jan Aushadhi prices meet the same brands. Salt or ester words CDCI keeps on some names are folded too.
    "acyclovir": "aciclovir",
    "valacyclovir": "valaciclovir",
    "cyclosporine": "ciclosporin",
    "cyclosporin": "ciclosporin",
    "dicyclomine": "dicycloverine",
    "phenobarbitone": "phenobarbital",
    "thiopentone": "thiopental",
    "cytosine arabinoside": "cytarabine",
    "leuprolide": "leuprorelin",
    "tenofovir disproxil": "tenofovir disoproxil",
    "vitamin a": "retinol",
    "carboxymethyl cellulose": "carmellose",
    "carboxymethylcellulose": "carmellose",
    "clomiphene": "clomifene",
    "clomiphenecitrate": "clomifene",
    "dabigatran": "dabigatran etexilate",
    "meglumine diatrizoate": "meglumine amidotrizoate",
    "n-acetylcysteine": "acetylcysteine",
    "n-acetyl cysteine": "acetylcysteine",
    "actinomycin d": "dactinomycin",
    "amphotericin b liposomal": "amphotericin b liposome",
    "amphotericin b lipid": "amphotericin b lipid complex",
    "desferrioxamine": "deferoxamine",
    "d-penicillamine": "penicillamine",
    "glycopyrrolate": "glycopyrronium",
    "hydroxy propylmethyl cellulose": "hypromellose",
    "hydroxypropyl methylcellulose": "hypromellose",
    "hydroxyurea": "hydroxycarbamide",
    "hyoscine butylbromide": "scopolamine butylbromide",
    "irinotecan hcltrihydrate": "irinotecan",
    "lithium": "lithium carbonate",
    "magnesium sulphate": "magnesium sulfate",
    "pralidoxime chloride pam": "pralidoxime chloride",
    "proparacaine": "proxymetacaine",
    "salicylicacid": "salicylic acid",
    "succinylcholine": "succinylcholine chloride",
    "suxamethonium": "succinylcholine chloride",
    "all-trans retinoic acid": "tretinoin",
    "silver sulphadiazine": "silver sulfadiazine",
    "chlorthalidone": "chlortalidone",
    "methylcobalamin": "mecobalamin",
    "vitamin d": "colecalciferol",
    "chlorpheniramine": "chlorphenamine",
    "chlorpheniramine maleate": "chlorphenamine",
    "thyroxine": "levothyroxine",
    "beclomethasone": "beclometasone",
    "torsemide": "torasemide",
    "serratiopeptidase": "serrapeptase",
    "l-methylfolate": "levomefolic acid",
    "simethicone": "simeticone",
    "activated dimethicone": "simeticone",
    "dimethicone": "dimeticone",
    "acebrophylline": "ambroxol acefyllinate",
    "tazobactum": "tazobactam",
    "duloxetin": "duloxetine",
    "s amlodipine": "levamlodipine",
    "s-amlodipine": "levamlodipine",
    "nicoumalone acenocoumarol": "acenocoumarol",
    "nicoumalone": "acenocoumarol",
    "etophyllin": "etofylline",
    "etophylline": "etofylline",
    "arteether": "alpha beta-arteether",
    "alpha lipoic acid": "lipoic acid",
    "dapagliflozin propanediol": "dapagliflozin",
    "olmesartan medoxomil": "olmesartan",
    "salmeterol xinafoate": "salmeterol",
    "leucovorin": "folinic acid",
    "calcium leucovorin": "folinic acid",
}

# Narrow-therapeutic-index drugs: never suggest switching brands without a doctor.
NTI = {
    "levothyroxine", "warfarin", "acenocoumarol", "phenytoin", "carbamazepine", "valproic acid",
    "sodium valproate", "lithium", "lithium carbonate", "digoxin", "tacrolimus", "ciclosporin", "cyclosporine", "theophylline",
    "aminophylline", "mycophenolate", "sirolimus", "everolimus", "methotrexate", "flecainide", "amiodarone",
    "clozapine", "lamotrigine", "phenobarbital",
}


def canonical_generic(name: str) -> str:
    n = name.strip().lower()
    return VARIANTS.get(n, n)


USAN_TO_INN = {v: k for k, v in INN_TO_USAN.items() if " and " not in v}
# Salt and hydrate words that don't change which drug it is (DDInter names the base drug).
_SALT_WORDS = {
    "hydrochloride", "hcl", "dihydrochloride", "hydrobromide", "sodium", "potassium", "calcium", "magnesium",
    "maleate", "mesylate", "mesilate", "besylate", "besilate", "tartrate", "bitartrate", "succinate", "sulphate",
    "sulfate", "phosphate", "citrate", "fumarate", "acetate", "propionate", "dipropionate", "valerate", "furoate",
    "monohydrate", "dihydrate", "trihydrate", "anhydrous", "bromide", "chloride", "nitrate", "lactate", "gluconate",
    "trometamol", "tromethamine", "embonate", "pamoate", "xinafoate", "disodium", "dipotassium", "hyclate",
    "estolate", "stearate", "palmitate", "decanoate", "enanthate", "ip", "bp", "usp", "axetil", "proxetil",
    "medoxomil", "propanediol", "micronized", "micronised", "acetonide", "diethylammonium", "diethylamine",
    "carbonate", "butyrate", "bisulphate", "bisulfate", "bisulfite", "hemihydrate", "hyclate",
}


# where the "salt" word is the medicine itself (calcium carbonate is not calcium chloride)
_MINERALS = {"zinc", "magnesium", "calcium", "sodium", "potassium", "ferrous", "ferric", "iron", "silver", "lithium",
             "aluminium", "aluminum", "edetate", "estrone", "bismuth", "strontium"}
_SAME_DRUG = {
    "sodium valproate": "valproic acid", "valproate": "valproic acid", "divalproex": "valproic acid",
    "valproate sodium": "valproic acid", "potassium clavulanate": "clavulanic acid", "clavulanate": "clavulanic acid",
    "acetylsalicylic acid": "aspirin", "glyceryl trinitrate": "nitroglycerin", "chlortalidone": "chlorthalidone",
}


_SITE = {"topical": "topical", "topiclal": "topical", "ophthalmic": "eye", "eye": "eye", "nasal": "nose",
         "nose": "nose", "otic": "ear", "ear": "ear"}
_SITE_RE = re.compile(r"^(.*?)\s*(?:\(([^()]*)\)|@(\w+))\s*$")


def interaction_key(name: str) -> str:
    """One spelling per drug for matching interaction pairs: Indian, INN and US names and salt forms all meet
    here ("Amlodipine Besilate" and "amlodipine besylate" -> "amlodipine", "acetaminophen" -> "paracetamol").
    A key, not a display name. A medicine used on the skin, eye, nose or ear gets its own key ("aciclovir@topical"),
    as DDInter lists those uses apart from the same drug taken by mouth."""
    n = " ".join(name.lower().replace(",", " ").split())
    site = ""
    if (m := _SITE_RE.match(n)) and _SITE.get((m.group(2) or m.group(3) or "").strip()):
        n, site = m.group(1), "@" + _SITE[(m.group(2) or m.group(3)).strip()]
    words = n.split()
    while len(words) > 1 and words[-1] in _SALT_WORDS and words[0] not in _MINERALS:
        words.pop()
    while len(words) > 1 and words[0] in _SALT_WORDS - {"sodium", "potassium", "calcium", "magnesium"}:
        words.pop(0)
    n = canonical_generic(" ".join(words))
    n = _SAME_DRUG.get(n, n)
    return USAN_TO_INN.get(n, n) + site


def to_usan(inn: str) -> str:
    return INN_TO_USAN.get(inn.lower(), inn.lower())


def is_nti(generic: str) -> bool:
    return generic.lower() in NTI
