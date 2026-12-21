"""Well-known dangerous combinations that must be caught even where DDInter is silent.

DDInter publishes downloads for only some drug classes: pairs between two heart, nerve or pain medicines are often
missing (sildenafil + a nitrate, lithium + ibuprofen, digoxin + amiodarone). The pairs below are standard warnings in the
manufacturers' labels and the British National Formulary. NEEDS a pharmacist's review before a public launch; it is a
floor, not a complete list, and only ever tells the person to ask a doctor or pharmacist.
"""
from __future__ import annotations

SOURCE = "core"

NITRATE = {"isosorbide mononitrate", "isosorbide dinitrate", "nitroglycerin", "glyceryl trinitrate", "nicorandil"}
PDE5 = {"sildenafil", "tadalafil", "vardenafil", "avanafil"}
NSAID = {"ibuprofen", "diclofenac", "aceclofenac", "naproxen", "ketorolac", "mefenamic acid", "etoricoxib", "nimesulide",
         "piroxicam", "indomethacin", "lornoxicam", "etodolac"}
ANTICOAGULANT = {"warfarin", "acenocoumarol", "nicoumalone", "rivaroxaban", "apixaban", "dabigatran", "dabigatran etexilate"}
ACE_ARB = {"ramipril", "enalapril", "lisinopril", "perindopril", "captopril", "telmisartan", "losartan", "olmesartan",
           "valsartan", "candesartan", "irbesartan"}
K_SPARING = {"spironolactone", "eplerenone", "amiloride", "triamterene", "potassium chloride"}
SEROTONIN = {"sertraline", "fluoxetine", "escitalopram", "citalopram", "paroxetine", "fluvoxamine", "venlafaxine",
             "desvenlafaxine", "duloxetine", "amitriptyline", "clomipramine"}
OPIOID = {"tramadol", "codeine", "morphine", "tapentadol", "fentanyl", "buprenorphine", "oxycodone"}
SEDATIVE = {"alprazolam", "clonazepam", "lorazepam", "diazepam", "nitrazepam", "zolpidem", "chlordiazepoxide", "midazolam"}
BETA = {"metoprolol", "atenolol", "bisoprolol", "propranolol", "carvedilol", "nebivolol"}
QT_ANTIBIOTIC = {"azithromycin", "clarithromycin", "erythromycin", "levofloxacin", "moxifloxacin", "ciprofloxacin"}

# (one side, other side, severity)
PAIRS: list[tuple[set[str], set[str], str]] = [
    (PDE5, NITRATE, "Major"),                                    # sudden dangerous fall in blood pressure
    (ANTICOAGULANT, NSAID | {"aspirin", "clopidogrel"}, "Major"),  # serious bleeding
    ({"lithium", "lithium carbonate"}, NSAID | ACE_ARB | {"hydrochlorothiazide", "indapamide", "furosemide"}, "Major"),
    ({"digoxin"}, {"amiodarone", "verapamil", "clarithromycin", "quinidine"}, "Major"),
    (ACE_ARB, K_SPARING, "Major"),                               # high potassium
    ({"tramadol", "tapentadol"}, SEROTONIN, "Major"),            # serotonin syndrome, fits
    ({"linezolid", "selegiline", "rasagiline"}, SEROTONIN | {"tramadol", "tapentadol"}, "Major"),
    (OPIOID, SEDATIVE, "Major"),                                 # dangerously slow breathing
    ({"tizanidine"}, {"ciprofloxacin", "fluvoxamine"}, "Major"),
    ({"verapamil", "diltiazem"}, BETA, "Major"),                 # very slow heartbeat
    ({"amiodarone"}, QT_ANTIBIOTIC, "Major"),                    # dangerous heart rhythm
    ({"methotrexate"}, {"trimethoprim", "sulfamethoxazole"}, "Major"),
]
COVERED: set[str] = set().union(*(a | b for a, b, _ in PAIRS))


def pairs(generics: list[str]) -> list[dict]:
    gs = sorted({g.lower() for g in generics})
    out = []
    for i, x in enumerate(gs):
        for y in gs[i + 1:]:
            for left, right, severity in PAIRS:
                if (x in left and y in right) or (y in left and x in right):
                    out.append({"a": x, "b": y, "severity": severity, "source": SOURCE})
                    break
    return out
