"""Phase 2 & 3: Intelligent Medical Category Classification & Indian Specialist Routing.

Classifies complaints across 27+ medical specialties using multi-factor clinical context
(symptom combinations, duration, severity, history, age/sex, and differential hypotheses —
never isolated keywords alone), then routes to the appropriate Indian medical qualification
tier: MBBS (Primary Care), MD/MS/DNB (Postgraduate Specialist), or DM/MCh (Super-Specialist).
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field

from app.clinical.schema import ClinicalExtractionPayload
from app.memory.context import MemoryContext
from app.safety.clinical_safety import SafetyAssessment
from app.clinical.specialist_kb import (
    CREDENTIAL_VERIFY_NOTE,
    MULTI_SYSTEM_PATTERNS,
    _GP,
    glossary_for,
    match_multi_system,
    number_words_to_digits,
    specialist_for,
    vague_complaint_specialty,
)

SPECIALTY_CATALOG: tuple[str, ...] = (
    "General Medicine",
    "Internal Medicine",
    "General Surgery",
    "Orthopaedics",
    "Cardiology",
    "Neurology",
    "Neurosurgery",
    "Gastroenterology",
    "Hepatology",
    "Nephrology",
    "Urology",
    "Pulmonology",
    "Dermatology",
    "ENT",
    "Ophthalmology",
    "Gynaecology",
    "Obstetrics",
    "Paediatrics",
    "Psychiatry",
    "Endocrinology",
    "Oncology",
    "Rheumatology",
    "Infectious Disease",
    "Haematology",
    "Emergency Medicine",
    "Physical Medicine and Rehabilitation",
    "Dentistry",
)

CREDENTIAL_NOTICE = (
    "SushrutAI never invents doctor names, registration numbers, hospital affiliations, or availability. "
    "Verify any specific doctor's credentials through the official NMC Indian Medical Register (IMR) or State Medical Council."
)

_DOCTOR_QUERY_RE = re.compile(
    r"(?i)\b(?:which\s+doctor|doctor\s+name|best\s+doctor|recommend\s+a\s+doctor|hospital\s+name|registration\s+number|verify\s+doctor|nmc|imr)\b"
)


# Targeted care sends every problem to its specialist, with one exception: a common complaint that is new, mild and has no
# warning sign (a headache since morning, a cold) usually settles at home, and a General Physician is the right doctor if
# it does not. A neurologist for a first mild headache frightens people and costs them a wasted visit.
_EVERYDAY = re.compile(
    r"(?i)head ?ache|\bcommon cold\b|\b(?:have|has|got|caught|having) (?:a |the )?(?:bad |mild |slight )?cold\b|runny nose|blocked nose|stuffy nose|sneez|sore throat|throat pain|\bcough|"
    r"mild fever|slight fever|low fever|acidity|\bgas\b|indigestion|loose motions?|upset stomach|body ?ache|"
    r"सिर ?दर्द|सर्दी|ज़ुकाम|जुकाम|नज़ला|छींक|गले में (?:दर्द|खराश)|खांसी|खाँसी|हल्का बुखार|एसिडिटी|गैस|दस्त|बदन ?दर्द|"
    r"\b(?:sir ?dard|sar ?dard|sardi|zukam|jukam|nazla|khansi|gale me)|"
    r"মাথা ?ব্যথা|মাথা ধর|সর্দি|হাঁচি|গলা ?ব্যথা|কাশি|হালকা জ্বর|অম্বল|গ্যাস|পাতলা পায়খানা|গা ?ব্যথা")
_NOT_EVERYDAY = re.compile(
    r"(?i)sever|worst|sudden|unbearable|intense|terrible|very bad|high fever|blood|weight loss|losing weight|numb|weak|vision|blurr|\bfits?\b|seiz|stiff|"
    r"confus|faint|unconscious|breathless|short(?:ness)? of breath|breath|wheez|chest|jaundice|yellow|pregnan|migraine|one side|half of|recurr|again and again|every (?:day|week|month)|"
    r"often|keeps? (?:coming|happening)|chronic|for (?:months|years|weeks)|night sweat|swell|swollen|lump|dehydrat|not passing urine|injur|accident|fell|hit my head|"
    r"diabet|heart|kidney|cancer|\bhiv\b|\btb\b|asthma|copd|"
    r"तेज़|तेज|बहुत|अचानक|खून|वज़न|वजन|सुन्न|कमज़ोर|कमजोर|धुंधला|अकड़|बेहोश|सांस|साँस|सीने|पीलिया|गर्भ|बार-बार|बार बार|आधे सिर|हफ्त|हफ़्त|महीन|साल|चोट|"
    r"\b(?:tez|bahut|achanak|khoon|wazan|vazan|baar ?baar|hafte|hafton|mahine|saal|chot)\b|"
    r"তীব্র|প্রচণ্ড|খুব|হঠাৎ|রক্ত|ওজন|অবশ|দুর্বল|ঝাপসা|অজ্ঞান|শ্বাস|বুকে|জন্ডিস|গর্ভ|বারবার|বার বার|সপ্তাহ|মাস|বছর|আঘাত")
_EVERYDAY_MAX_DAYS = 7


def is_everyday_complaint(signal: str, days: float) -> bool:
    """New (a week at most), common and without anything that calls for a specialist."""
    return days <= _EVERYDAY_MAX_DAYS and bool(_EVERYDAY.search(signal)) and not _NOT_EVERYDAY.search(signal)


@dataclass(frozen=True)
class SpecialtyProfile:
    specialty: str
    primary_cues: tuple[str, ...]
    combo_cues: tuple[tuple[str, ...], ...]  # multi-symptom/history combinations for higher confidence
    dm_mch_cues: tuple[str, ...] = ()        # strict super-specialist escalation triggers
    min_days_for_specialist: float = 0.0


_PROFILES: tuple[SpecialtyProfile, ...] = (
    SpecialtyProfile(
        specialty="Emergency Medicine",
        primary_cues=("chest pain", "unconscious", "fainting", "seizure", "severe bleeding", "cannot breathe", "suicidal", "stroke", "paralysis"),
        combo_cues=(("chest pain", "sweating"), ("shortness of breath", "blue lips"), ("sudden weakness", "slurred speech")),
    ),
    SpecialtyProfile(
        specialty="Cardiology",
        primary_cues=("chest pain", "chest discomfort", "chest tightness", "palpitation", "angina", "heart", "exertional breathlessness", "swollen ankles", "syncope", "বুক ধড়ফড়", "सीने में दर्द"),
        combo_cues=(("chest pain", "sweating"), ("palpitation", "fainting"), ("bp", "breathlessness"),
                    ("chest", "walking"), ("chest", "climbing"), ("chest", "exertion"), ("chest", "diabetes")),
        dm_mch_cues=("heart failure", "arrhythmia", "angina", "coronary", "stent", "pacemaker", "valve", "cardiomyopathy", "recurrent fainting"),
        min_days_for_specialist=2.0,
    ),
    SpecialtyProfile(
        specialty="Neurosurgery",
        primary_cues=("brain tumor", "intracranial", "subdural", "aneurysm", "spinal cord compression", "severe head injury", "hydrocephalus"),
        combo_cues=(("head injury", "vomiting"), ("progressive weakness", "back pain", "urine retention")),
        dm_mch_cues=("brain tumor", "aneurysm", "spinal cord compression", "intracranial", "disc prolapse with deficit", "subdural"),
    ),
    SpecialtyProfile(
        specialty="Neurology",
        primary_cues=("seizure", "convulsion", "numbness", "tingling", "migraine", "tremor", "stroke", "slurred speech", "vertigo", "memory loss", "one side", "recurrent headache", "মাথা ঘোর", "झुनझुनी"),
        combo_cues=(("headache", "blurry vision"), ("numbness", "weakness"), ("dizziness", "turning head"), ("weakness", "one side"), ("headache", "vomiting")),
        dm_mch_cues=("epilepsy", "refractory seizure", "parkinson", "multiple sclerosis", "myasthenia", "neuropathy", "stroke"),
        min_days_for_specialist=5.0,
    ),
    SpecialtyProfile(
        specialty="Pulmonology",
        primary_cues=("wheezing", "asthma", "copd", "shortness of breath", "breathless", "chronic cough", "persistent cough", "coughing blood", "blood in sputum", "pleuritic", "chest tightness", "সাঁস", "শ্বাসকষ্ট", "दमा"),
        combo_cues=(("cough", "fever", "night sweats"), ("breathlessness", "wheezing"), ("cough", "breathless"), ("cough", "smok")),
        dm_mch_cues=("interstitial lung", "pulmonary fibrosis", "severe copd", "pleural effusion", "haemoptysis"),
        min_days_for_specialist=7.0,
    ),
    SpecialtyProfile(
        specialty="Hepatology",
        primary_cues=("jaundice", "yellow eyes", "cirrhosis", "ascites", "hepatitis", "fatty liver", "জন্ডিস", "पीलिया"),
        combo_cues=(("jaundice", "abdominal swelling"), ("jaundice", "dark urine")),
        dm_mch_cues=("cirrhosis", "ascites", "hepatic encephalopathy", "chronic hepatitis", "portal hypertension"),
    ),
    SpecialtyProfile(
        specialty="Gastroenterology",
        primary_cues=("abdominal pain", "vomiting", "diarrhea", "acidity", "reflux", "constipation", "blood in stool", "black stool", "dysphagia", "পেট ব্যথা", "पेट दर्द"),
        combo_cues=(("abdominal pain", "vomiting"), ("weight loss", "blood in stool")),
        dm_mch_cues=("crohn", "ulcerative colitis", "ibd", "gi bleed", "chronic pancreatitis", "celiac", "dysphagia"),
        min_days_for_specialist=7.0,
    ),
    SpecialtyProfile(
        specialty="Nephrology",
        primary_cues=("kidney", "creatinine", "reduced urine", "foamy urine", "facial puffiness", "dialysis", "ckd"),
        combo_cues=(("diabetes", "swelling", "urine"), ("hypertension", "creatinine")),
        dm_mch_cues=("ckd", "chronic kidney", "dialysis", "nephrotic", "glomerulonephritis", "rising creatinine"),
    ),
    SpecialtyProfile(
        specialty="Urology",
        primary_cues=("kidney stone", "flank pain", "blood in urine", "urine retention", "prostate", "difficulty urinating", "testicular pain"),
        combo_cues=(("flank pain", "burning urination"), ("blood in urine", "pain")),
        dm_mch_cues=("prostate", "ureteric", "stricture", "bladder tumor", "recurrent stone", "renal calculus"),
    ),
    SpecialtyProfile(
        specialty="Endocrinology",
        primary_cues=("diabetes", "thyroid", "hba1c", "hypoglycaemia", "insulin", "pcos", "hormone", "goitre", "সুগার", "थायराइड"),
        combo_cues=(("diabetes", "tingling"), ("weight gain", "fatigue", "thyroid"), ("sweating", "shakiness", "diabetes")),
        dm_mch_cues=("brittle diabetes", "insulin pump", "pituitary", "adrenal", "thyroid storm", "uncontrolled hba1c"),
        min_days_for_specialist=7.0,
    ),
    SpecialtyProfile(
        specialty="Orthopaedics",
        primary_cues=("fracture", "joint pain", "knee pain", "back pain", "sprain", "dislocation", "neck stiffness", "bone pain", "হাঁটু ব্যথা", "जोड़ों में दर्द"),
        combo_cues=(("fall", "swelling", "cannot walk"), ("back pain", "leg numbness")),
        min_days_for_specialist=3.0,
    ),
    SpecialtyProfile(
        specialty="Physical Medicine and Rehabilitation",
        primary_cues=("rehab", "physiotherapy", "post stroke recovery", "chronic mobility", "stiffness after fracture", "spasticity"),
        combo_cues=(("stroke", "walking difficulty"), ("chronic back pain", "posture")),
        min_days_for_specialist=14.0,
    ),
    SpecialtyProfile(
        specialty="General Surgery",
        primary_cues=("hernia", "appendix", "appendicitis", "abscess", "ulcer", "lump", "gallstone", "piles", "fistula", "diabetic foot"),
        combo_cues=(("right lower abdominal pain", "fever"), ("swelling", "pus")),
    ),
    SpecialtyProfile(
        specialty="Dermatology",
        primary_cues=("rash", "itching", "eczema", "psoriasis", "acne", "fungal", "hives", "skin lesion", "hair loss", "চুলকানি", "खुजली"),
        combo_cues=(("rash", "blisters"), ("itching", "scaling")),
        min_days_for_specialist=5.0,
    ),
    SpecialtyProfile(
        specialty="ENT",
        primary_cues=("ear pain", "hearing loss", "tinnitus", "sinus", "tonsils", "hoarseness", "nosebleed", "ear discharge", "কানে ব্যথা", "कान दर्द"),
        combo_cues=(("ear fullness", "ringing"), ("sore throat", "difficulty swallowing")),
        min_days_for_specialist=5.0,
    ),
    SpecialtyProfile(
        specialty="Ophthalmology",
        primary_cues=("blurry vision", "eye pain", "red eye", "vision loss", "floaters", "cataract", "glaucoma", "চোখে ব্যথা", "आँख में दर्द"),
        combo_cues=(("eye pain", "blurry vision"), ("diabetes", "blurry vision")),
    ),
    SpecialtyProfile(
        specialty="Obstetrics",
        primary_cues=("pregnant", "pregnancy", "trimester", "prenatal", "labour", "fetal movement", "গর্ভবতী", "गर्भवती"),
        combo_cues=(("pregnant", "bleeding"), ("pregnant", "swelling", "headache")),
    ),
    SpecialtyProfile(
        specialty="Gynaecology",
        primary_cues=("menstrual", "heavy periods", "missed period", "pelvic pain", "vaginal discharge", "menopause", "ovarian"),
        combo_cues=(("heavy periods", "weakness"), ("pelvic pain", "discharge")),
        min_days_for_specialist=3.0,
    ),
    SpecialtyProfile(
        specialty="Paediatrics",
        primary_cues=("child", "infant", "baby", "toddler", "newborn", "paediatric", "শিশু", "बच्चा"),
        combo_cues=(("child", "fever"), ("baby", "poor feeding")),
    ),
    SpecialtyProfile(
        specialty="Psychiatry",
        primary_cues=("anxiety", "depression", "panic", "insomnia", "hallucination", "suicidal", "self harm", "obsessive", "ঘুম হচ্ছে না", "चिंता"),
        combo_cues=(("low mood", "insomnia"), ("panic", "palpitation")),
        min_days_for_specialist=7.0,
    ),
    SpecialtyProfile(
        specialty="Oncology",
        primary_cues=("cancer", "chemotherapy", "malignancy", "biopsy confirmed", "tumor", "lymphoma", "carcinoma"),
        combo_cues=(("unexplained weight loss", "persistent lump", "night sweats"),),
        dm_mch_cues=("cancer", "chemotherapy", "malignancy", "metastatic", "carcinoma", "lymphoma"),
    ),
    SpecialtyProfile(
        specialty="Rheumatology",
        primary_cues=("morning stiffness", "multiple joint swelling", "lupus", "rheumatoid", "autoimmune", "vasculitis", "gout"),
        combo_cues=(("symmetric joint pain", "morning stiffness"), ("rash", "joint pain", "fever")),
        dm_mch_cues=("lupus", "sle", "vasculitis", "rheumatoid", "ankylosing spondylitis"),
        min_days_for_specialist=14.0,
    ),
    SpecialtyProfile(
        specialty="Infectious Disease",
        primary_cues=("dengue", "malaria", "typhoid", "tuberculosis", "tb", "hiv", "leptospirosis", "prolonged fever", "ডেঙ্গু", "मलेरिया"),
        combo_cues=(("high fever", "body ache", "rash"), ("fever", "weight loss", "cough")),
        dm_mch_cues=("drug resistant tb", "hiv", "opportunistic infection", "fever of unknown origin"),
        min_days_for_specialist=5.0,
    ),
    SpecialtyProfile(
        specialty="Haematology",
        primary_cues=("anaemia", "anemia", "low platelets", "thrombocytopenia", "bleeding gums", "thalassemia", "sickle cell", "leukemia"),
        combo_cues=(("pale", "fatigue", "breathless"), ("fever", "petechiae", "bleeding")),
        dm_mch_cues=("thalassemia", "sickle cell", "leukemia", "aplastic", "coagulopathy", "pancytopenia"),
        min_days_for_specialist=7.0,
    ),
    SpecialtyProfile(
        specialty="Internal Medicine",
        primary_cues=("multisystem", "multiple chronic", "unexplained weight loss", "persistent fatigue", "complex fever"),
        combo_cues=(("diabetes", "hypertension", "weakness"),),
        min_days_for_specialist=7.0,
    ),
    SpecialtyProfile(
        specialty="Dentistry",
        primary_cues=("toothache", "gum swelling", "wisdom tooth", "dental", "jaw pain", "দাঁত ব্যথা", "दांत दर्द"),
        combo_cues=(("toothache", "facial swelling"),),
    ),
)

_PROFILE_BY_NAME = {p.specialty: p for p in _PROFILES}


def _extract_max_days(extraction: ClinicalExtractionPayload, mem: MemoryContext, text: str) -> float:
    max_days = 0.0
    for s in extraction.symptoms:
        days = getattr(getattr(s, "temporal", None), "duration_days", None)
        if days:
            max_days = max(max_days, float(days))
    for s in mem.short_term.get("active_symptoms", []):
        dtxt = str(s.get("duration") or "")
        if m := re.search(r"(\d+(?:\.\d+)?)\s*(day|week|month|year)", dtxt, re.I):
            val = float(m.group(1))
            u = m.group(2).lower()
            mult = 365 if u.startswith("y") else 30 if u.startswith("m") else 7 if u.startswith("w") else 1
            max_days = max(max_days, val * mult)
    text = number_words_to_digits(text)
    if m := re.search(r"(\d+(?:\.\d+)?)\s*(day|days|week|weeks|month|months|দিন|সপ্তাহ|মাস|दिन|हफ़्ते|महीने)", text, re.I):
        val = float(m.group(1))
        u = m.group(2).lower()
        mult = 30 if u in ("month", "months", "মাস", "महीने") else 7 if u in ("week", "weeks", "সপ্তাহ", "हफ़्ते") else 1
        max_days = max(max_days, val * mult)
    return max_days


def _age_from_demographics(demo: dict) -> float | None:
    age = demo.get("age")
    if isinstance(age, (int, float)):
        return float(age)
    dob = str(demo.get("dob") or "")
    if m := re.match(r"(\d{4})-(\d{2})-(\d{2})", dob):
        from datetime import date
        try:
            born = date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
        except ValueError:
            return None
        today = date.today()
        return float(today.year - born.year - ((today.month, today.day) < (born.month, born.day)))
    return None


@dataclass
class RoutingDecision:
    """Flat routing summary used by the CDSS / 12-layer pipeline and SpecialtyRecommendationService."""
    primary_department: str = "General Medicine"
    primary_department_local: str = "General Medicine"
    specialty_title: str = "General Physician"
    qualification: str = "MBBS / MD General Medicine"
    routing_reason: str = "Initial primary care evaluation"
    primary_reason: str = "Initial primary care evaluation"
    initial_vs_specialist: str = ""
    secondary_departments: list[str] = field(default_factory=list)
    urgency_level: int = 3          # 1 emergency · 2 priority (24–48 h) · 3 routine
    urgency_code: str = "routine"
    urgency_api: str = "see_doctor_week"
    urgency_advice: str = ""
    matched_factors: list[str] = field(default_factory=list)
    legacy_specialist: str = "General Physician"
    details: dict = field(default_factory=dict)  # the full SpecialistRoutingEngine output

    def as_dict(self) -> dict:
        from dataclasses import asdict
        return asdict(self)


_LEGACY_SPECIALIST = {
    "General Medicine": "General Physician", "Internal Medicine": "Internal Medicine", "General Surgery": "General Surgery",
    "Orthopaedics": "Orthopaedician", "Cardiology": "Cardiologist", "Neurology": "Neurologist", "Neurosurgery": "Neurosurgeon",
    "Gastroenterology": "Gastroenterologist", "Hepatology": "Hepatologist", "Nephrology": "Nephrologist", "Urology": "Urologist",
    "Pulmonology": "Pulmonologist", "Dermatology": "Dermatologist", "ENT": "ENT Specialist", "Ophthalmology": "Ophthalmologist",
    "Gynaecology": "Gynaecologist", "Obstetrics": "Obstetrics", "Paediatrics": "Paediatrician", "Psychiatry": "Psychiatrist",
    "Endocrinology": "Endocrinologist", "Oncology": "Oncologist", "Rheumatology": "Rheumatologist",
    "Infectious Disease": "Infectious Disease", "Haematology": "Haematologist", "Emergency Medicine": "Emergency Department",
    "Physical Medicine and Rehabilitation": "Physical Medicine and Rehabilitation", "Dentistry": "Dentist",
}

_URGENCY_API = {"emergency": "emergency", "priority": "see_doctor_24h", "routine": "see_doctor_week"}
_URGENCY_LEVEL = {"emergency": 1, "priority": 2, "routine": 3}


_PSYCH_CORE = re.compile(r"(?i)(?:depress|anxi|panic|suicid|self.?harm|hallucin|obsess|low mood|hopeless|worthless|voices|উদ্বেগ|বিষণ্ণ|অবসাদ|आत्महत्या|अवसाद|चिंता|घबराहट)")
_PHYSICAL = re.compile(r"(?i)(?:pain|ache|weak|fever|vomit|diarr|breath|cough|bleed|blood|weight loss|swell|numb|walk|dizz|faint|rash|burning|nausea|stool|urine|জ্বর|ব্যথা|দুর্বল|বমি|बुखार|दर्द|कमज़ोर|कमजोर|उल्टी)")


def classify_and_route(
    text: str,
    *,
    lang: str = "en",
    extraction: ClinicalExtractionPayload | None = None,
    safety: SafetyAssessment | None = None,
    mem: MemoryContext | None = None,
    age_years: int | None = None,
    pregnant: bool = False,
    comorbidities: list[str] | None = None,
    red_flag_triggered: bool = False,
    red_flag_kind: str | None = None,
    differentials: list[dict] | None = None,
    **_ignored,
) -> RoutingDecision:
    """One-call classification + routing for callers that only have text and a few patient facts."""
    from dataclasses import replace

    from app.clinical.extract import extract_deterministic
    from app.safety.clinical_safety import evaluate_safety

    ext = extraction or extract_deterministic(text or "", patient_id="turn", encounter_id=None, language=lang, raw_transcript=text or "")
    saf = safety or evaluate_safety(text or "", lang=lang, age_years=age_years, extraction=ext)
    if red_flag_triggered and not saf.escalate_now:
        saf = replace(saf, escalate_now=True, severity="emergency", interrupt_questioning=True)
    if mem is None:
        mem = MemoryContext(
            short_term={"active_symptoms": []},
            long_term={
                "demographics": {"age": age_years, "pregnant": pregnant},
                "conditions": [{"name": c} for c in (comorbidities or []) if c],
                "medications": [],
                "allergies": [],
            },
        )
    clf = MedicalCategoryClassifier().classify(user_text=text or "", extraction=ext, mem=mem, safety=saf, differentials=differentials)
    rt = SpecialistRoutingEngine().route(classification=clf, user_text=text or "", safety=saf, mem=mem)
    urg = str(rt.get("urgency") or "routine")
    factors = list(clf.get("reasoning_factors") or [])
    if days := clf.get("max_duration_days"):
        factors.append(f"duration~{int(days)}d")
    if mem.long_term.get("demographics", {}).get("pregnant") or pregnant:
        factors.append("pregnancy_context")
    primary = str(rt.get("primary_specialty") or "General Medicine")
    return RoutingDecision(
        primary_department=str(rt.get("department") or primary),
        primary_department_local=str(rt.get("department") or primary),
        specialty_title=str(rt.get("doctor_title") or rt.get("recommended_title") or "General Physician"),
        qualification=str(rt.get("recommended_qualification") or ""),
        routing_reason=str(rt.get("why_appropriate") or ""),
        primary_reason=str(rt.get("first_consult_reason") or rt.get("why_appropriate") or ""),
        initial_vs_specialist=str((rt.get("gp_first") or {}).get("note") or ""),
        secondary_departments=list(rt.get("secondary_specialties") or []),
        urgency_level=_URGENCY_LEVEL.get(urg, 3),
        urgency_code=urg,
        urgency_api=_URGENCY_API.get(urg, "see_doctor_week"),
        urgency_advice=str(rt.get("consult_timing") or ""),
        matched_factors=factors,
        legacy_specialist=_LEGACY_SPECIALIST.get(primary, "General Physician") if rt.get("qualification_tier") != "mbbs" else "General Physician",
        details=rt,
    )


class MedicalCategoryClassifier:
    """Multi-factor specialty classifier (symptom combinations, duration, history, severity, differentials)."""

    def classify(
        self,
        *,
        user_text: str,
        extraction: ClinicalExtractionPayload,
        mem: MemoryContext,
        safety: SafetyAssessment,
        differentials: list[dict] | None = None,
    ) -> dict:
        sym_names = [s.name for s in extraction.symptoms] + mem.active_symptom_names
        triggers = [t for s in extraction.symptoms for t in s.triggers]
        history_conds = [c.get("name", "") for c in mem.long_term.get("conditions", []) if c.get("name")]
        meds = [m.get("name", "") for m in mem.long_term.get("medications", []) if m.get("name")]
        demo = mem.long_term.get("demographics", {})
        age = _age_from_demographics(demo)
        pregnant = bool(demo.get("pregnant")) or str(demo.get("pregnancy_status") or "") in ("pregnant", "possibly_pregnant") or any(
            w in (user_text or "").lower() for w in ("pregnant", "pregnancy", "trimester", "গর্ভবতী", "गर्भवती"))
        diff_names = [d.get("explanation", "") for d in (differentials or [])]

        signal = " ".join([
            user_text or "",
            " ".join(sym_names),
            " ".join(triggers),
            " ".join(history_conds),
            " ".join(meds),
            " ".join(safety.positive_findings),
            " ".join(diff_names),
        ]).lower()

        max_days = _extract_max_days(extraction, mem, user_text or "")
        scores: list[tuple[int, SpecialtyProfile, list[str]]] = []

        for prof in _PROFILES:
            score = 0
            reasons: list[str] = []

            matched_cues = [c for c in prof.primary_cues if c in signal]
            if matched_cues:
                score += len(matched_cues) * 2
                reasons.append(f"Clinical cues: {', '.join(matched_cues[:3])}")

            for combo in prof.combo_cues:
                if all(part in signal for part in combo):
                    score += 4
                    reasons.append(f"Symptom/history combination: {' + '.join(combo)}")

            if prof.specialty == "Paediatrics" and age is not None and age < 18:
                score += 6
                reasons.append(f"Patient age ({int(age)} yrs)")
            if prof.specialty == "Obstetrics" and pregnant:
                score += 7
                reasons.append("Pregnancy context")
            if prof.specialty == "Emergency Medicine" and safety.escalate_now:
                score += 8
                reasons.append("Emergency red-flag criteria triggered")
            if prof.specialty == "Psychiatry" and safety.severity == "mental_health":
                score += 6
                reasons.append("Mental-health safety concern")

            if score > 0:
                if max_days >= 14 and prof.specialty not in ("Emergency Medicine",):
                    score += 1
                scores.append((score, prof, reasons))

        scores.sort(key=lambda x: x[0], reverse=True)

        if not scores:
            return {
                "primary_specialty": "General Medicine",
                "secondary_specialties": [],
                "multidisciplinary": False,
                "max_duration_days": max_days,
                "reasoning_factors": ["Undifferentiated initial complaint without organ-specific red flags"],
                "_signal": signal,
                "_top_score": 0,
            }

        primary = scores[0]
        primary_name = primary[1].specialty
        reasons = primary[2][:4]
        # Secondary specialties only when they have meaningful independent evidence
        secondary: list[str] = []
        base_top = primary[0] - (8 if primary_name == "Emergency Medicine" and safety.escalate_now else 0)
        threshold = max(4, base_top // 2)
        for sc, prof, _ in scores[1:4]:
            if prof.specialty != primary_name and sc >= threshold:
                secondary.append(prof.specialty)

        # Multi-system presentations follow a deliberate referral order rather than the highest keyword score
        pattern = match_multi_system(signal)
        if pattern and primary_name != "Emergency Medicine":
            primary_name = pattern.primary
            secondary = [r.specialty for r in pattern.secondary]
            reasons = [f"Multi-system pattern: {pattern.why_first}"] + reasons[:2]

        # Physical first: sleep trouble or tiredness next to pain, weakness, fever and the like is worked up by a physician
        # before it is called a mental-health problem; Psychiatry leads only on a core mental-health cue or a safety concern
        physical_first = (primary_name == "Psychiatry" and safety.severity != "mental_health"
                          and not _PSYCH_CORE.search(signal) and bool(_PHYSICAL.search(signal)))
        if physical_first:
            primary_name = "General Medicine"
            secondary = [s for s in dict.fromkeys(["Psychiatry"] + secondary) if s != "General Medicine"][:3]
            reasons = ["Physical symptoms are checked first; sleep trouble alone doesn't point to a mental-health cause"] + reasons[:2]

        return {
            "primary_specialty": primary_name,
            "secondary_specialties": secondary,
            "multidisciplinary": len(secondary) > 0,
            "max_duration_days": max_days,
            "reasoning_factors": reasons,
            "multi_system_pattern": pattern.key if pattern else None,
            "_signal": signal,
            "_top_score": primary[0],
            "_ranked": [p.specialty for _, p, _ in scores if not (physical_first and p.specialty == "Psychiatry")],
        }


# Specialities whose specialist, by definition, holds a super-speciality degree (DM / MCh / DrNB).
# For these, "see the specialist" means "see the super-specialist", so the real decision is
# physician-first vs. direct referral — never "MD Cardiology" (no such degree exists).
_SUPER_BY_DEFINITION = frozenset({
    "Cardiology", "Neurology", "Nephrology", "Gastroenterology", "Hepatology", "Endocrinology",
    "Haematology", "Rheumatology", "Urology", "Neurosurgery",
})
# Organ systems a specialist sees directly, without a physician first, once the specialty is clear.
_DIRECT_ACCESS = frozenset({
    "Paediatrics", "Obstetrics", "Gynaecology", "Ophthalmology", "General Surgery", "Dentistry", "ENT",
    "Dermatology", "Orthopaedics", "Psychiatry", "Urology", "Neurosurgery",
})


def _consult_timing(urgency: str) -> str:
    return {
        "emergency": "Now — go to the nearest emergency department or call 108 / 112. Do not wait for an outpatient appointment or for tests.",
        "priority": "Within the next 24–48 hours. Go sooner if any warning sign below appears.",
    }.get(urgency, "Book an outpatient visit within the next week, or sooner if symptoms worsen.")


def _short_qual(q: str | None) -> str:
    """'MD / DNB Respiratory Medicine (also titled …)' -> 'MD / DNB Respiratory Medicine' for titles."""
    s = re.sub(r"\s*\([^()]*\)", "", q or "").strip()
    return re.sub(r"\s{2,}", " ", s)


# Presentations that need same-day evaluation even when the safety layer did not escalate them.
_PRIORITY_FLOOR = (
    (("one side", "one-sided", "half of the body", "face droop"), ("weakness", "numbness", "drooping", "slurred")),
    (("chest",), ("exertion", "walking", "climbing", "stairs")),
    (("blood in sputum", "coughing blood", "blood in stool", "black stool", "blood in urine"), ("",)),
    (("jaundice", "yellow eyes"), ("confus", "drows", "vomit")),
    (("pregnan",), ("bleeding", "headache", "blurred", "reduced movement")),
)


def _priority_floor(signal: str) -> bool:
    return any(any(a in signal for a in grp_a) and any(b in signal for b in grp_b) for grp_a, grp_b in _PRIORITY_FLOOR)


def _ref(spec_key: str, when: str) -> dict:
    kb = specialist_for(spec_key)
    return {
        "specialty": spec_key,
        "doctor_title": kb.doctor_title,
        "qualification": kb.super_qualification or kb.specialist_qualification,
        "when": when,
    }


class SpecialistRoutingEngine:
    """Routes to the right doctor and qualification: General Physician (MBBS / MD Medicine), broad-speciality
    specialist (MD / MS / DNB), or super-specialist (DM / MCh / DrNB) — only when the problem needs it."""

    def route(
        self,
        *,
        classification: dict,
        user_text: str,
        safety: SafetyAssessment,
        mem: MemoryContext,
    ) -> dict:
        primary = classification.get("primary_specialty") or "General Medicine"
        secondary = list(classification.get("secondary_specialties") or [])
        max_days = float(classification.get("max_duration_days") or 0.0)
        signal = str(classification.get("_signal") or user_text or "").lower()
        top_score = int(classification.get("_top_score", 0) or 0)
        reasons = list(classification.get("reasoning_factors") or [])
        prof = _PROFILE_BY_NAME.get(primary)
        kb = specialist_for(primary)
        pattern = next((p for p in MULTI_SYSTEM_PATTERNS if p.key == classification.get("multi_system_pattern")), None)
        asks_specific_doctor = bool(_DOCTOR_QUERY_RE.search(user_text or ""))
        credential = CREDENTIAL_NOTICE if asks_specific_doctor else None
        urgency = "priority" if (safety.severity in ("urgent", "mental_health") or _priority_floor(signal)) else "routine"
        best_guess = False  # set when the specialist is chosen from weak evidence (wording only, never "preliminary")

        def base(**kw) -> dict:
            organ = specialist_for(kw.get("_organ") or primary)
            out = {
                "primary_specialty": primary,
                "secondary_specialties": secondary,
                "credential_notice": credential,
                "verify_note": CREDENTIAL_VERIFY_NOTE,
                "multi_system_pattern": pattern.key if pattern else None,
                "possible_considerations": list(pattern.considerations) if pattern else [],
                "carry_to_visit": list(dict.fromkeys([*organ.carry, "A list of all current medicines (or the strips)", "Any previous reports related to this problem"]))[:6],
                "emergency_warning_signs": list(organ.emergency_signs or _GENERAL_EMERGENCY_SIGNS),
                "reasoning_factors": reasons,
                "duration_days": max_days or None,
            }
            kw.pop("_organ", None)
            out.update(kw)
            out["consult_timing"] = _consult_timing(out.get("urgency", urgency))
            out["confidence"] = "best_guess" if best_guess else "strong"
            if out.get("qualification_tier") != "emergency":
                # Targeted care: go straight to the specialist; a general doctor is only a fallback
                out["gp_first"] = {"appropriate": False, "note": (
                    "Go directly to the specialist named above. A General Physician is only a fallback if no "
                    "specialist appointment is available soon.")}
            out["qualification_glossary"] = glossary_for(
                str(out.get("recommended_qualification") or ""),
                *[str(r.get("qualification") or "") for r in out.get("referral_plan") or []],
                str((out.get("alternative") or {}).get("qualification") or ""),
            )
            return out

        # ---------------------------------------------------------------- 1. Emergency overrides everything
        if safety.escalate_now or primary == "Emergency Medicine":
            organ_key = (pattern.primary if pattern else None) or next(
                (s for s in [primary, *secondary] if s not in ("Emergency Medicine", "General Medicine")), None)
            em = specialist_for("Emergency Medicine")
            plan = [_ref(organ_key, "After emergency assessment and stabilisation, for ongoing care.")] if organ_key else []
            return base(
                _organ=organ_key or "Emergency Medicine",
                qualification_tier="emergency",
                tier_label="Emergency Care",
                recommended_title=em.doctor_title,
                doctor_title=em.doctor_title,
                department=em.department,
                recommended_qualification=em.specialist_qualification,
                qualification_pathway=em.pathway,
                urgency="emergency",
                why_appropriate="Warning signs in what you described need immediate in-person emergency evaluation rather than an outpatient specialist appointment.",
                first_consult_reason="Emergency departments can check vital signs, run urgent tests (ECG, blood tests, scans) and start treatment immediately.",
                gp_first={"appropriate": False, "note": em.gp_first_note},
                super_specialist={"needed": False, "note": "The emergency team will call the right specialist (e.g. a Cardiologist or Neurologist) if needed."},
                alternative=None,
                referral_plan=plan,
                next_steps=["Call 108 / 112 or go to the nearest emergency department now.", "Do not drive yourself if you feel faint, breathless or have chest pain.", "Carry your medicine list if it is at hand — do not delay to collect reports."],
                escalation_triggers=["Call 108 / 112 or visit the nearest emergency department immediately."],
            )

        # ---------------------------------------------------------------- 2. A new, mild, everyday complaint: home care first
        demo = mem.long_term.get("demographics", {})
        age = _age_from_demographics(demo)
        if (urgency == "routine" and not pattern and primary not in ("Paediatrics", "Obstetrics") and not mem.long_term.get("conditions")
                and not demo.get("pregnant") and (age is None or age >= 5) and is_everyday_complaint(signal, max_days)):
            primary, secondary, best_guess = "General Medicine", [], False
            why = "This is a common, mild problem that is new and has no warning signs. It usually settles at home within a few days."
            out = base(
                qualification_tier="mbbs",
                tier_label="General Physician",
                recommended_title=_GP.doctor_title,
                doctor_title=_GP.doctor_title,
                department=_GP.department,
                recommended_qualification="MBBS or MD General Medicine",
                qualification_pathway=_GP.pathway,
                urgency=urgency,
                why_appropriate=why,
                first_consult_reason=why,
                super_specialist={"needed": False, "note": "Not needed for this problem."},
                alternative=None,
                referral_plan=[],
                next_steps=["Rest, drink enough water and watch how it changes.",
                            "See a General Physician if it is not better in 3 days, or sooner if it gets worse."],
                escalation_triggers=["Seek emergency care immediately if any warning sign below appears."],
            )
            out["consult_timing"] = "Only if it is not better in 3 days, or sooner if it gets worse or a warning sign appears."
            out["everyday"] = True
            out["gp_first"] = {"appropriate": True, "note": _GP.gp_first_note}
            return out

        # ---------------------------------------------------------------- 3. Targeted care: always a specialist
        # No General Physician / "physician first" step. When the evidence is weak, the best-matching specialist
        # is still named (marked best_guess for wording only).
        if primary in ("General Medicine", "Internal Medicine"):
            ranked = [x for x in (classification.get("_ranked") or [])
                      if x not in ("General Medicine", "Internal Medicine", "Emergency Medicine")]
            guess = ranked[0] if ranked else vague_complaint_specialty(signal)
            if guess:
                primary = guess
                secondary = [x for x in secondary if x != guess]
            best_guess = True
            prof = _PROFILE_BY_NAME.get(primary)
            kb = specialist_for(primary)
        elif top_score < 4 and not pattern:
            best_guess = True

        # ---------------------------------------------------------------- 4. Specialist: broad vs super-speciality
        has_dm_trigger = bool(prof and any(c in signal for c in prof.dm_mch_cues))
        has_complex_history = len(mem.long_term.get("conditions", [])) >= 2 and max_days >= 14
        strong_evidence = top_score >= 4 or bool(pattern and pattern.primary == primary)
        sec_plan = [
            _ref(r.specialty, r.when) for r in (pattern.secondary if pattern else ())
        ] or [_ref(s, "If your doctor finds features that involve this system as well.") for s in secondary[:2]]

        if primary in _SUPER_BY_DEFINITION:
            if True:  # targeted care: the specialist for this organ system IS the super-specialist
                # Clear organ-specific picture: the right doctor IS the super-specialist
                why = (
                    f"{'; '.join(reasons[:2]) or 'Your symptom pattern'} points clearly to {kb.department.lower()}. "
                    f"A {kb.doctor_title} ({kb.super_qualification}) is trained to evaluate exactly this."
                )
                return base(
                    qualification_tier="dm_mch",
                    tier_label="DM / MCh / DrNB Super-Specialist",
                    recommended_title=f"{kb.doctor_title} — {_short_qual(kb.super_qualification)}",
                    doctor_title=kb.doctor_title,
                    department=kb.department,
                    recommended_qualification=kb.super_qualification,
                    qualification_pathway=kb.pathway,
                    urgency=urgency,
                    why_appropriate=why,
                    first_consult_reason=(pattern.why_first if pattern else kb.super_when or why),
                    gp_first={"appropriate": False, "note": kb.gp_first_note},
                    super_specialist={"needed": True, "note": kb.super_when or "This organ system is managed by a super-specialist."},
                    alternative=_ref("Internal Medicine", "If a specialist appointment is not available within the advised time, an MD physician can start the evaluation and tests."),
                    referral_plan=sec_plan,
                    next_steps=[
                        f"Book an appointment with a {kb.doctor_title} in the {kb.department} department.",
                        "Carry the reports and medicine list below — they save repeat tests.",
                        "Ask the specialist which of the suggested tests are needed before or after the examination.",
                    ],
                    escalation_triggers=["Seek emergency care immediately if any warning sign below appears before your visit."],
                )
        # Broad-speciality specialist (MD / MS / DNB), super-specialist only on explicit triggers
        needs_super = bool(kb.super_qualification and has_dm_trigger)
        qual = kb.super_qualification if needs_super else kb.specialist_qualification
        why = (
            f"{'; '.join(reasons[:2]) or 'Your symptom pattern'} — this fits {kb.department.lower()}, "
            f"so a {kb.doctor_title} — {_short_qual(qual)} — is the appropriate doctor."
        )
        alt = sec_plan[0] if sec_plan else _ref(
            "Internal Medicine", "Only if this specialist is not available soon — an MD physician can start the evaluation.")
        return base(
            qualification_tier="dm_mch" if needs_super else "md_ms_dnb",
            tier_label="DM / MCh / DrNB Super-Specialist" if needs_super else "MD / MS / DNB Specialist",
            recommended_title=f"{kb.doctor_title} — {_short_qual(qual)}",
            doctor_title=kb.doctor_title,
            department=kb.department,
            recommended_qualification=qual,
            qualification_pathway=kb.pathway,
            urgency=urgency,
            why_appropriate=why,
            first_consult_reason=why,
            gp_first={"appropriate": kb.gp_first_ok and primary not in _DIRECT_ACCESS, "note": kb.gp_first_note},
            super_specialist={
                "needed": needs_super,
                "note": (kb.super_when if needs_super else (f"Not needed now. {kb.super_qualification} is considered only if: {kb.super_when}" if kb.super_qualification and kb.super_when else "Not needed for this problem.")),
            },
            alternative=alt,
            referral_plan=sec_plan,
            next_steps=[
                f"Book an appointment with a {kb.doctor_title} in the {kb.department} department.",
                "Carry the reports and medicine list below.",
                "Ask which of the suggested tests are needed after the examination.",
            ],
            escalation_triggers=[
                f"Further referral to {kb.super_qualification} if: {kb.super_when}" if kb.super_qualification and kb.super_when
                else "Escalate to emergency care if red-flag symptoms develop."
            ],
        )


_GENERAL_EMERGENCY_SIGNS = (
    "Chest pain or pressure",
    "Severe breathlessness or blue lips",
    "Fainting, confusion or a seizure",
    "Sudden weakness, numbness or drooping on one side of the body",
)
