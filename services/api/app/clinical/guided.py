"""Guided consultation: one question at a time, each with the control that fits it, and a summary at the end.

The flow follows the consultation concept: the person says what is wrong; a safety check for danger signs comes
first; then a few details (each with a fitting control: chips, a temperature slider, a multi-choice list); then a
little about them (age); then a summary: what it could be, who to see and how soon, tests, what to do until then and
when to get help sooner.

Everything here is deterministic and runs instantly. It reuses the clinical engines the rest of the app uses:
`extract_deterministic` reads the opening words, `red_flags.check` decides whether a danger sign is an emergency,
`classify_and_route` picks the doctor and how soon, and `recommend_for_turn` picks the tests. Possible causes come
from a small table of plain-language possibilities (never a diagnosis).

The state is a plain dict (JSON-safe) so the router can store it encrypted, and so a consultation can be resumed.
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any

from app.clinical.extract import extract_deterministic
from app.clinical.investigations import recommend_for_turn
from app.clinical.routing import classify_and_route
from app.safety import red_flags

MAX_QUESTIONS = 7
STAGES = (("symptoms", "Symptoms"), ("safety", "Safety check"), ("details", "Details"), ("about", "About you"),
          ("summary", "Summary"))


# ---------------------------------------------------------------------------------------------------- question bank
@dataclass(frozen=True)
class Opt:
    value: str
    label: str
    note: str | None = None        # what goes in "What I've noted" (defaults to the label)
    reflect: str | None = None     # the line said before the next question
    flag: str | None = None        # "urgent" raises how soon to see a doctor; "emergency" stops the consultation
    exclusive: bool = False        # "None of these": clears the others in a multi-choice
    feature: str | None = None     # a feature for the possible-causes table


@dataclass(frozen=True)
class Question:
    key: str
    stage: str                     # safety | details | about
    caption: str                   # the small label on the answer card ("Your cough")
    icon: str                      # heart | reading | person
    text: str                      # the question itself
    kind: str                      # single | multi | scale
    short: str                     # its name in the "Still to ask" list
    note_label: str                # its row in "What I've noted"
    options: tuple[Opt, ...] = ()
    scale: dict | None = None
    merge_into: str | None = None  # add the answer to another note row instead of a new one ("Cough: Dry, no blood")
    card_title: bool = False       # show the question on the card (the safety check) instead of in the reply
    needs: str | None = None       # only ask when this regex is NOT already in what they said


def _temp_band(v: float) -> tuple[str, str]:
    if v < 99.0:
        return "No fever", "ok"
    if v < 100.4:
        return "Slight temperature", "ok"
    if v < 102.2:
        return "Moderate fever", "warn"
    if v < 104.0:
        return "High fever", "danger"
    return "Very high fever", "danger"


TEMP_SCALE = {
    "min": 97.0, "max": 105.0, "step": 0.1, "unit": "°F", "start": 98.6, "ticks": [97, 98, 99, 100, 101, 102, 103, 104, 105],
    "bands": [{"from": 97.0, "to": 99.0, "label": "No fever", "tone": "ok"},
              {"from": 99.0, "to": 100.4, "label": "Slight temperature", "tone": "ok"},
              {"from": 100.4, "to": 102.2, "label": "Moderate fever", "tone": "warn"},
              {"from": 102.2, "to": 104.0, "label": "High fever", "tone": "danger"},
              {"from": 104.0, "to": 105.0, "label": "Very high fever", "tone": "danger"}],
    "skip": {"value": "not_measured", "label": "I didn't measure it"},
}

_DURATION = Question(
    "duration", "details", "How long", "reading", "How long has this been going on?", "single", "How long it's been",
    "How long", (Opt("today", "Since today", feature="days:0"), Opt("2-3d", "2–3 days", feature="days:3"),
                 Opt("week", "About a week", feature="days:7"), Opt("2w+", "More than 2 weeks", feature="days:15")),
)
_SEVERITY = Question(
    "severity", "details", "How bad", "reading", "How bad is it right now?", "single", "How bad it is", "How bad",
    (Opt("mild", "Mild", reflect="Mild is good to hear."), Opt("moderate", "Moderate"),
     Opt("severe", "Severe", reflect="I'm sorry it's that bad.", flag="urgent", feature="severe")),
)
_AGE = Question(
    "age", "about", "About you", "person", "To tailor this for you, may I ask your age?", "single", "Your age", "Age",
    (Opt("u18", "Under 18", feature="age:child"), Opt("18-40", "18 to 40"), Opt("41-60", "41 to 60"),
     Opt("60+", "Over 60", feature="age:older")),
)


@dataclass(frozen=True)
class Family:
    key: str
    label: str                         # "fever"
    danger: tuple[tuple[str, str], ...]  # (chip label, words checked by red_flags)
    questions: tuple[Question, ...] = ()
    self_care: tuple[str, ...] = ()
    sooner: tuple[str, ...] = ()       # clauses for "Get help sooner if …"


FAMILIES: dict[str, Family] = {
    "fever": Family(
        "fever", "fever",
        danger=(("Severe headache", "fever with severe headache and stiff neck"), ("Stiff neck", "fever with stiff neck"),
                ("Skin rash", "fever with rash spots"), ("Bleeding gums", "fever with bleeding gums")),
        questions=(
            Question("temperature", "details", "Your reading", "reading", "Have you measured your temperature? What did it show?",
                     "scale", "How high the fever is", "Temperature", scale=TEMP_SCALE),
            Question("fever_pattern", "details", "Your fever", "heart", "Does the fever come with shivering, or come and go?",
                     "single", "How the fever behaves", "Fever pattern",
                     (Opt("shiver", "Comes with shivering", feature="chills"), Opt("comes_goes", "Comes and goes", feature="intermittent"),
                      Opt("stays", "Stays up most of the time"), Opt("unsure", "Not sure"))),
        ),
        self_care=("Drink plenty of fluids", "Rest, and check your temperature"),
        sooner=("the fever goes above 103°F",),
    ),
    "cough": Family(
        "cough", "cough",
        danger=(("Hard to breathe", "severe breathlessness"), ("Blood in cough", "coughing up blood"),
                ("Chest pain", "chest pain"), ("Lips turning blue", "blue lips")),
        questions=(
            Question("cough_type", "details", "Your cough", "heart", "Is the cough dry, or do you bring up phlegm?", "single",
                     "Cough details", "Cough",
                     (Opt("dry", "Dry", feature="cough:dry"), Opt("phlegm", "With phlegm", feature="cough:wet"),
                      Opt("colored", "Yellow or green phlegm", feature="cough:coloured")),
                     merge_into="cough", needs=r"\b(dry|phlegm|mucus|sputum|wet|productive)\b"),
            Question("cough_blood", "details", "Your cough", "heart", "Have you seen any blood when you cough?", "single",
                     "Cough details", "Cough",
                     (Opt("no", "No blood", note="no blood", reflect="{cough_reflect}"),
                      Opt("little", "Yes, a little", note="a little blood", reflect="Thank you for telling me. A doctor should see this soon.",
                          flag="urgent", feature="cough:blood"),
                      Opt("lot", "Yes, a lot", note="a lot of blood", flag="emergency", feature="cough:blood")),
                     merge_into="cough"),
            Question("breathing", "details", "Your breathing", "heart",
                     "Does your breathing whistle or wheeze, or get worse at night or with dust?", "multi",
                     "Breathing and wheezing", "Breathing",
                     (Opt("none", "None of these", note="Normal", reflect="Good, your breathing sounds settled.", exclusive=True),
                      Opt("night", "Worse at night", reflect="That can mean your airways are more sensitive.", feature="breath:night"),
                      Opt("dust", "Worse with dust", reflect="That can mean your airways are more sensitive.", feature="breath:dust"),
                      Opt("wheeze", "I wheeze", reflect="A wheeze means the airways are narrowed.", feature="breath:wheeze"))),
        ),
        self_care=("Avoid cold drinks", "Warm water or steam can soothe the throat", "Stay away from smoke and dust"),
        sooner=("breathing gets hard", "you have chest pain"),
    ),
    "breath": Family(
        "breath", "breathlessness",
        danger=(("Can't speak full sentences", "severe breathlessness cannot speak"), ("Chest pain", "chest pain"),
                ("Lips turning blue", "blue lips"), ("Fainting", "fainted")),
        questions=(
            Question("breath_when", "details", "Your breathing", "heart", "When do you get short of breath?", "single",
                     "When it happens", "Breathless",
                     (Opt("exert", "Only on effort", feature="breath:exertion"), Opt("rest", "Even at rest", flag="urgent", feature="breath:rest"),
                      Opt("lying", "When lying flat", flag="urgent", feature="breath:orthopnoea"), Opt("night", "At night", feature="breath:night"))),
            Question("breathing", "details", "Your breathing", "heart", "Do you wheeze, or does it get worse with dust?", "multi",
                     "Breathing and wheezing", "Breathing",
                     (Opt("none", "None of these", note="No wheeze", exclusive=True),
                      Opt("dust", "Worse with dust", feature="breath:dust"), Opt("wheeze", "I wheeze", feature="breath:wheeze"))),
        ),
        self_care=("Sit upright and rest", "Stay away from smoke and dust"),
        sooner=("breathing gets harder", "your lips turn blue"),
    ),
    "chest": Family(
        "chest", "chest discomfort",
        danger=(("Pain spreading to arm or jaw", "chest pain spreading to left arm"), ("Sweating with the pain", "chest pain with sweating"),
                ("Hard to breathe", "severe breathlessness"), ("Fainting", "fainted")),
        questions=(
            Question("chest_kind", "details", "Your chest", "heart", "What does it feel like?", "single", "What it feels like", "Chest",
                     (Opt("press", "Pressing or heavy", flag="urgent", feature="chest:pressure"), Opt("sharp", "Sharp, worse on breathing", feature="chest:pleuritic"),
                      Opt("burn", "Burning, after food", feature="chest:burning"), Opt("touch", "Sore to touch", feature="chest:wall"))),
        ),
        self_care=("Rest, and avoid heavy effort until a doctor sees you",),
        sooner=("the pain spreads to your arm or jaw", "you start sweating or feel faint"),
    ),
    "head": Family(
        "head", "headache",
        danger=(("Worst headache ever", "sudden worst headache of my life"), ("Stiff neck", "headache with stiff neck and fever"),
                ("Weakness on one side", "weakness on one side"), ("Blurred or double vision", "sudden loss of vision")),
        questions=(
            Question("head_where", "details", "Your headache", "heart", "Where is the pain?", "single", "Where it hurts", "Headache",
                     (Opt("one_side", "One side", feature="head:one_side"), Opt("band", "All around, like a band", feature="head:band"),
                      Opt("front", "Forehead and cheeks", feature="head:sinus"), Opt("back", "Back of the head", feature="head:back")),
                     merge_into="head"),
            Question("head_with", "details", "Your headache", "heart", "Does anything come with it?", "multi", "What comes with it", "With it",
                     (Opt("none", "None of these", exclusive=True), Opt("nausea", "Feeling sick", feature="head:nausea"),
                      Opt("light", "Light hurts my eyes", feature="head:photophobia"), Opt("blocked", "Blocked nose", feature="head:sinus"))),
            _SEVERITY,
        ),
        self_care=("Rest in a quiet, dim room", "Drink enough water", "Keep regular meals and sleep"),
        sooner=("the headache becomes the worst you've had", "you get weakness, confusion or vision changes"),
    ),
    "stomach": Family(
        "stomach", "stomach trouble",
        danger=(("Blood in vomit or stool", "vomiting blood"), ("Can't keep water down", "cannot keep any fluids down vomiting"),
                ("Very hard, painful belly", "severe abdominal pain rigid"), ("No urine for 8 hours", "no urine for 8 hours")),
        questions=(
            Question("belly_where", "details", "Your stomach", "heart", "Where is the pain or discomfort?", "single", "Where it hurts", "Belly",
                     (Opt("upper", "Upper middle", feature="gi:upper"), Opt("right_lower", "Lower right", flag="urgent", feature="gi:right_lower"),
                      Opt("navel", "Around the navel", feature="gi:navel"), Opt("all", "All over", feature="gi:diffuse"),
                      Opt("none", "No pain", feature="gi:no_pain"))),
            Question("gi_with", "details", "Your stomach", "heart", "Any of these with it?", "multi", "What comes with it", "With it",
                     (Opt("none", "None of these", exclusive=True), Opt("vomit", "Vomiting", feature="gi:vomit"),
                      Opt("loose", "Loose motions", feature="gi:diarrhoea"), Opt("acid", "Sour burps or burning", feature="gi:acid"))),
            _SEVERITY,
        ),
        self_care=("Sip ORS or clean water often", "Eat light, simple food", "Wash hands before eating"),
        sooner=("you can't keep water down", "you see blood in vomit or stool", "the pain gets much worse"),
    ),
    "throat": Family(
        "throat", "sore throat",
        danger=(("Can't swallow saliva", "cannot swallow saliva drooling"), ("Hard to breathe", "severe breathlessness"),
                ("Muffled voice", "muffled voice throat swelling"), ("Neck swelling", "neck swelling")),
        questions=(
            Question("throat_with", "details", "Your throat", "heart", "Any of these with the sore throat?", "multi", "Throat details", "Throat",
                     (Opt("none", "None of these", exclusive=True), Opt("patches", "White patches", feature="throat:exudate"),
                      Opt("swallow", "Painful to swallow", feature="throat:odynophagia"), Opt("runny", "Runny nose", feature="throat:coryza"))),
        ),
        self_care=("Gargle with warm salt water", "Drink warm fluids", "Rest your voice"),
        sooner=("you can't swallow", "breathing gets hard"),
    ),
    "urine": Family(
        "urine", "burning urine",
        danger=(("Fever with back pain", "fever with flank pain"), ("Blood in urine", "blood in urine"),
                ("Can't pass urine", "unable to pass urine"), ("Pregnant", "pregnant with burning urine")),
        questions=(
            Question("urine_with", "details", "Your urine", "heart", "Any of these?", "multi", "Urine details", "Urine",
                     (Opt("none", "None of these", exclusive=True), Opt("often", "Going very often", feature="uti:frequency"),
                      Opt("smell", "Strong smell or cloudy", feature="uti:cloudy"), Opt("lower", "Lower belly pain", feature="uti:suprapubic"))),
        ),
        self_care=("Drink plenty of water", "Don't hold urine in"),
        sooner=("you get fever or back pain", "you see blood in the urine"),
    ),
    "skin": Family(
        "skin", "rash",
        danger=(("Swelling of lips or face", "swelling of lips and face"), ("Hard to breathe", "severe breathlessness"),
                ("Rash with high fever", "fever with rash spots"), ("Blisters in the mouth", "blisters in mouth peeling skin")),
        questions=(
            Question("rash_kind", "details", "Your skin", "heart", "What is the rash like?", "single", "Rash details", "Rash",
                     (Opt("itchy", "Itchy, raised patches", feature="skin:urticaria"), Opt("red_spots", "Small red spots", feature="skin:petechiae"),
                      Opt("ring", "Round, ring-like", feature="skin:ring"), Opt("blisters", "Blisters", feature="skin:blisters"))),
            Question("rash_new", "details", "Your skin", "heart", "Did it start after a new medicine, food or cream?", "single", "What set it off",
                     "Trigger", (Opt("yes", "Yes", feature="skin:trigger"), Opt("no", "No"), Opt("unsure", "Not sure"))),
        ),
        self_care=("Don't scratch; keep nails short", "Wear loose cotton clothes"),
        sooner=("your lips or face swell", "the rash spreads fast or blisters"),
    ),
    "dizzy": Family(
        "dizzy", "dizziness",
        danger=(("Fainted", "fainted"), ("Chest pain or racing heart", "chest pain palpitations"),
                ("Weakness on one side", "weakness on one side"), ("Slurred speech", "slurred speech")),
        questions=(
            Question("dizzy_when", "details", "Your dizziness", "heart", "When does it happen?", "single", "When it happens", "Dizziness",
                     (Opt("standing", "When I stand up", feature="dizzy:orthostatic"), Opt("turning", "When I turn my head", feature="dizzy:positional"),
                      Opt("always", "All the time", feature="dizzy:constant"), Opt("unsure", "Not sure"))),
            Question("meals", "details", "Your day", "heart", "Have you been eating and drinking enough?", "single", "Food and water", "Eating",
                     (Opt("yes", "Yes"), Opt("less", "Less than usual", feature="intake:low"), Opt("no", "Hardly anything", feature="intake:low"))),
        ),
        self_care=("Get up slowly from lying or sitting", "Drink enough water", "Don't drive until it settles"),
        sooner=("you faint", "you get chest pain, weakness or slurred speech"),
    ),
    "body": Family(
        "body", "body ache",
        danger=(("Can't move a limb", "weakness on one side"), ("Swollen, red, hot joint", "hot swollen joint with fever"),
                ("Fever with severe pain", "fever with severe body pain"), ("Dark urine", "dark cola urine muscle pain")),
        questions=(
            Question("ache_where", "details", "Your pain", "heart", "Where do you feel it most?", "single", "Where it hurts", "Pain",
                     (Opt("all", "All over the body", feature="ache:all"), Opt("joints", "In the joints", feature="ache:joints"),
                      Opt("back", "Back", feature="ache:back"), Opt("one", "One place", feature="ache:local"))),
            _SEVERITY,
        ),
        self_care=("Rest and gentle stretching", "A warm compress can ease sore muscles"),
        sooner=("you can't move a limb", "a joint becomes hot and swollen"),
    ),
    "general": Family(
        "general", "problem",
        danger=(("Fainting", "fainted"), ("Chest pain", "chest pain"), ("Hard to breathe", "severe breathlessness"),
                ("Confusion", "confusion")),
        questions=(_SEVERITY,),
        self_care=("Rest and drink enough water",),
        sooner=("it gets worse", "new symptoms start"),
    ),
}

# extractor symptom name -> family
_FAMILY_OF = {
    "fever": "fever", "chills": "fever", "cough": "cough", "shortness of breath": "breath", "chest pain": "chest",
    "palpitations": "chest", "headache": "head", "head heaviness": "head", "abdominal pain": "stomach", "acidity": "stomach",
    "nausea": "stomach", "vomiting": "stomach", "diarrhea": "stomach", "constipation": "stomach", "sore throat": "throat",
    "difficulty swallowing": "throat", "burning urination": "urine", "rash": "skin", "dizziness": "dizzy", "fainting": "dizzy",
    "vision darkening": "dizzy", "body ache": "body", "malaise": "body", "weakness": "body",
}
_LABEL = {"diarrhea": "loose motions", "abdominal pain": "stomach pain", "shortness of breath": "breathlessness",
          "burning urination": "burning urine", "head heaviness": "head heaviness", "malaise": "feeling unwell"}

# ------------------------------------------------------------------------------------------- possible causes table
@dataclass(frozen=True)
class Possibility:
    name: str
    plain: str
    needs: tuple[str, ...]            # all of these features
    any_of: tuple[str, ...] = ()      # at least one of these (when given)
    against: tuple[str, ...] = ()     # none of these
    weight: float = 1.0


POSSIBILITIES: tuple[Possibility, ...] = (
    Possibility("Viral bronchitis", "Airways swollen by a virus", ("fam:cough",),
                ("breath:night", "breath:wheeze", "breath:dust", "days:3", "days:7"), ("cough:blood",), 3.2),
    Possibility("Upper respiratory infection", "Like a cold, in the nose and throat", (), ("fam:cough", "fam:throat"), ("cough:blood",), 2.8),
    Possibility("Atypical pneumonia", "A milder lung infection", ("fam:fever", "fam:cough"), ("days:3", "days:7", "cough:dry"), ("days:0",), 2.3),
    Possibility("Pneumonia", "An infection deeper in the lungs", ("fam:fever", "fam:cough"), ("cough:coloured", "temp:high", "breath:rest"), (), 2.9),
    Possibility("Asthma or allergic airways", "Airways that tighten with triggers", (), ("breath:wheeze", "breath:dust"), ("fam:fever",), 2.6),
    Possibility("Tuberculosis", "A lung infection that needs testing", ("fam:cough",), ("days:15", "cough:blood"), (), 2.7),
    Possibility("Viral fever", "A common short-lived viral illness", ("fam:fever",), (), ("fam:cough",), 2.5),
    Possibility("Dengue", "A viral fever spread by mosquitoes", ("fam:fever",), ("fam:body", "fam:head", "fam:skin", "skin:petechiae"), (), 2.3),
    Possibility("Malaria", "Spread by mosquitoes; comes with chills", ("fam:fever",), ("chills", "intermittent"), (), 2.6),
    Possibility("Typhoid", "From contaminated food or water", ("fam:fever",), ("days:7", "days:15", "fam:stomach"), (), 2.2),
    Possibility("Throat infection", "Pharyngitis or tonsillitis", ("fam:throat",), (), (), 3.0),
    Possibility("Strep throat", "A bacterial throat infection", ("fam:throat",), ("throat:exudate",), ("throat:coryza",), 2.9),
    Possibility("Tension headache", "Tight muscles around the head", ("fam:head",), ("head:band", "head:back"), (), 2.8),
    Possibility("Migraine", "A recurring one-sided headache", ("fam:head",), ("head:one_side", "head:nausea", "head:photophobia"), (), 2.9),
    Possibility("Sinusitis", "Swelling in the sinuses", ("fam:head",), ("head:sinus",), (), 2.7),
    Possibility("Gastritis or acid reflux", "An irritated stomach lining", ("fam:stomach",), ("gi:upper", "gi:acid"), (), 2.8),
    Possibility("Gastroenteritis", "A stomach and gut infection", ("fam:stomach",), ("gi:vomit", "gi:diarrhoea", "gi:navel"), (), 2.9),
    Possibility("Appendicitis", "Needs to be ruled out by a doctor", ("fam:stomach",), ("gi:right_lower",), (), 3.4),
    Possibility("Urinary tract infection", "An infection in the bladder", ("fam:urine",), (), (), 3.2),
    Possibility("Allergic rash (hives)", "A reaction to something", ("fam:skin",), ("skin:urticaria", "skin:trigger"), (), 2.9),
    Possibility("Fungal skin infection", "Ringworm; common in heat and sweat", ("fam:skin",), ("skin:ring",), (), 3.0),
    Possibility("Viral rash", "A rash that comes with a virus", ("fam:skin",), ("fam:fever", "skin:blisters"), (), 2.4),
    Possibility("Low blood pressure on standing", "Blood pressure drops when you get up", ("fam:dizzy",), ("dizzy:orthostatic", "intake:low"), (), 2.9),
    Possibility("Inner-ear vertigo (BPPV)", "Loose crystals in the inner ear", ("fam:dizzy",), ("dizzy:positional",), (), 3.1),
    Possibility("Muscle strain", "Overworked or pulled muscles", ("fam:body",), ("ache:back", "ache:local"), (), 2.7),
    Possibility("Viral body ache", "Aches that come with a virus", ("fam:body",), ("ache:all", "fam:fever"), (), 2.6),
    Possibility("Arthritis flare", "Inflamed joints", ("fam:body",), ("ache:joints",), (), 2.8),
    Possibility("Heart-related chest pain", "Needs to be ruled out today", ("fam:chest",), ("chest:pressure",), (), 3.6),
    Possibility("Acid reflux", "Stomach acid rising into the chest", ("fam:chest",), ("chest:burning",), (), 3.0),
    Possibility("Chest wall strain", "Sore muscles or ribs", ("fam:chest",), ("chest:wall",), (), 2.9),
)

_DOCTOR_PLAIN = {
    "General Physician": "Family doctor", "Physician": "Family doctor", "Pulmonologist": "Chest physician",
    "Cardiologist": "Heart specialist", "Neurologist": "Brain and nerve specialist", "Gastroenterologist": "Stomach and gut specialist",
    "ENT Specialist": "Ear, nose and throat doctor", "Dermatologist": "Skin specialist", "Urologist": "Urinary tract specialist",
    "Orthopaedician": "Bone and joint specialist", "Paediatrician": "Children's doctor", "Gynaecologist": "Women's health doctor",
    "Infectious Disease": "Infection specialist", "Emergency Department": "Emergency care",
}
_TEST_SHORT = (("complete blood count", "Blood count"), ("cbc", "Blood count"), ("dengue", "Dengue"), ("malaria", "Malaria"),
               ("typhoid", "Typhoid"), ("chest x-ray", "Chest X-ray"), ("spirometry", "Lung function"), ("pulmonary function", "Lung function"),
               ("peak flow", "Lung function"), ("sputum", "Sputum test"), ("urine routine", "Urine test"), ("urine culture", "Urine culture"),
               ("ecg", "ECG"), ("blood sugar", "Blood sugar"), ("glucose", "Blood sugar"), ("thyroid", "Thyroid"),
               ("ultrasound", "Ultrasound"), ("throat swab", "Throat swab"), ("lft", "Liver tests"), ("liver function", "Liver tests"))


# ------------------------------------------------------------------------------------------------------ helpers
def _now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat()


def _cap(s: str) -> str:
    return s[:1].upper() + s[1:] if s else s


def _join(items: list[str], last: str = "and") -> str:
    items = [i for i in items if i]
    if len(items) <= 1:
        return "".join(items)
    return ", ".join(items[:-1]) + f", {last} " + items[-1] if len(items) > 2 else f"{items[0]} {last} {items[1]}"


def _fmt_temp(v: float) -> str:
    return f"{v:.0f}°F" if abs(v - round(v)) < 0.05 else f"{v:.1f}°F"


def _question(key: str) -> Question | None:
    for f in FAMILIES.values():
        for q in f.questions:
            if q.key == key:
                return q
    if key == "duration":
        return _DURATION
    if key == "age":
        return _AGE
    if key == "safety":
        return None
    return None


def _days_feature(days: float | None) -> str | None:
    if days is None:
        return None
    return "days:15" if days >= 14 else "days:7" if days >= 7 else "days:3" if days >= 3 else "days:0"


# ------------------------------------------------------------------------------------------------- start a consult
def start(text: str, *, lang: str = "en", age_years: int | None = None, female: bool = False) -> dict:
    """Read the opening words and plan the consultation."""
    text = (text or "").strip()
    ex = extract_deterministic(text, patient_id="guided", language=lang)
    names = [s.name for s in ex.symptoms if getattr(s, "present", True)]
    fams: list[str] = []
    for n in names:
        f = _FAMILY_OF.get(n)
        if f and f not in fams:
            fams.append(f)
    if not fams:
        fams = ["general"]
    days = max((s.temporal.duration_days for s in ex.symptoms if s.temporal and s.temporal.duration_days), default=None)
    low = text.lower()
    features = {f"fam:{f}" for f in fams}
    if re.search(r"\bdry\b", low) and "cough" in fams:
        features.add("cough:dry")
    if re.search(r"\b(phlegm|mucus|sputum|wet|productive)\b", low) and "cough" in fams:
        features.add("cough:wet")
    if (d := _days_feature(days)):
        features.add(d)

    st: dict[str, Any] = {
        "v": 1, "lang": lang, "text": text, "started_at": _now_iso(), "updated_at": _now_iso(), "families": fams,
        "symptoms": names, "days": days, "features": sorted(features), "answers": {}, "turns": [],
        "notes": [], "status": "asking", "age_known": age_years is not None, "age_years": age_years, "female": female,
        "flags": [], "extra": [], "emergency": None,
    }
    st["notes"] = _opening_notes(st)
    st["title"] = _title(st)

    # Emergency words in the opening itself: no questions, straight to help
    rf = red_flags.check(text, lang, age_years)
    st["turns"].append({"role": "user", "text": text, "at": _now_iso()})
    if rf.triggered and rf.kind in ("emergency", "mental_health"):
        st["emergency"] = {"kind": rf.kind, "messages": list(rf.messages), "call_numbers": list(rf.call_numbers), "signs": []}
        st["status"] = "emergency"
        st["turns"].append({"role": "assistant", "lead": "This sounds like it needs help now.", "ask": None, "question": None,
                            "at": _now_iso()})
        return st
    if rf.triggered:
        st["flags"].append("urgent")

    st["plan"] = _plan(st)
    lead = "I'm sorry you're unwell." if fams != ["general"] else "Thanks for telling me."
    _ask_next(st, lead + " First, a quick safety check.", first=True)
    return st


def _opening_notes(st: dict) -> list[dict]:
    names = st["symptoms"] or [st["text"][:40]]
    fam_primary = st["families"][0]
    notes: list[dict] = []
    main = _LABEL.get(names[0], names[0]) if st["symptoms"] else names[0]
    days = st["days"]
    dur = f"{days:.0f} day{'s' if days != 1 else ''}" if days else None
    notes.append({"key": "main", "label": "Main problem", "value": _cap(main) + (f", {dur}" if dur else ""),
                  "pill": _cap(main) + (f", {dur}" if dur else ""), "tone": None})
    for n in names[1:3]:
        fam = _FAMILY_OF.get(n)
        val = "Yes"
        pill = _cap(_LABEL.get(n, n))
        if n == "cough" and "cough:dry" in st["features"]:
            val, pill = "Dry", "Dry cough"
        elif n == "cough" and "cough:wet" in st["features"]:
            val, pill = "With phlegm", "Wet cough"
        notes.append({"key": fam if fam and fam != fam_primary else n, "label": _cap(_LABEL.get(n, n)), "value": val,
                      "pill": pill, "tone": None})
    return notes


def _title(st: dict) -> str:
    names = [(_LABEL.get(n, n)) for n in st["symptoms"][:2]]
    if not names:
        return "Health consultation"
    if "cough" in names and "cough:dry" in st["features"]:
        names[names.index("cough")] = "dry cough"
    return _cap(_join(names))


def _plan(st: dict) -> list[str]:
    """Question keys in order: safety, then details from each family (primary first), then about you."""
    plan = ["safety"]
    said = st["text"].lower()
    details: list[str] = []
    if st["days"] is None:
        details.append("duration")
    fams = st["families"]
    # The primary family leads, but a second family's first question comes early (cough details before temperature)
    per = [[q for q in FAMILIES[f].questions if not (q.needs and re.search(q.needs, said))] for f in fams]
    order: list[Question] = []
    if len(per) >= 2 and per[1]:
        # "fever + cough": cough details, temperature, breathing (as in a doctor's interview)
        order.extend(per[1][:1])
        order.extend(per[0][:1])
        order.extend(per[1][1:])
        order.extend(per[0][1:])
        for rest in per[2:]:
            order.extend(rest[:1])
    elif per:
        order.extend(per[0])
    for q in order:
        if q.key not in details:
            details.append(q.key)
    # Keep the interview short: drop lower-value questions past the budget (safety and age always stay)
    budget = MAX_QUESTIONS - 1 - (0 if st.get("age_known") else 1)
    # With two families the second family's second detail (blood) beats the first family's pattern question
    if len(fams) >= 2 and "fever_pattern" in details:
        details.remove("fever_pattern")
    plan.extend(details[:budget])
    if not st.get("age_known"):
        plan.append("age")
    return plan


# ------------------------------------------------------------------------------------------------ answer a question
def pending(st: dict) -> str | None:
    if st.get("status") != "asking":
        return None
    for t in reversed(st["turns"]):
        if t["role"] == "assistant":
            q = t.get("question")
            return q["key"] if q and not t.get("answered") else None
    return None


def answer(st: dict, key: str, *, values: list[str] | None = None, number: float | None = None, text: str | None = None) -> dict:
    """Record an answer to the pending question. `text` (typed or spoken) is matched to the options when it can be."""
    if pending(st) != key:
        raise ValueError("That question isn't waiting for an answer")
    turn = next(t for t in reversed(st["turns"]) if t["role"] == "assistant")
    qd = turn["question"]
    values = [v for v in (values or []) if isinstance(v, str)]

    if text and not values and number is None:
        values, number = _match_text(qd, text)
        if not values and number is None:
            # Not an answer: keep it as something they told us, look for new symptoms, and ask again
            st["turns"].append({"role": "user", "text": text.strip(), "at": _now_iso()})
            _note_extra(st, text)
            turn["answered"] = {"values": [], "label": None, "skipped": True}
            again = dict(qd)
            st["turns"].append({"role": "assistant", "lead": "Thanks, I've noted that.", "ask": None if qd.get("card_title") else qd["text"],
                                "question": again, "at": _now_iso()})
            return st

    if key == "safety":
        return _answer_safety(st, turn, values)

    q = _question(key)
    if q is None:
        raise ValueError("Unknown question")
    label, note, reflect = _record(st, q, values, number)
    turn["answered"] = {"values": values, "number": number, "label": label}
    st["turns"].append({"role": "user", "text": label, "at": _now_iso()})
    st["answers"][key] = {"values": values, "number": number, "label": label}
    if note:
        _upsert_note(st, q, note)
    if st["status"] == "emergency":
        return st
    _ask_next(st, reflect)
    return st


def _match_text(qd: dict, text: str) -> tuple[list[str], float | None]:
    low = " " + re.sub(r"[^\w\s.]", " ", text.lower()) + " "
    if qd["kind"] == "scale":
        m = re.search(r"(\d{2,3}(?:\.\d)?)", low)
        if m:
            v = float(m.group(1))
            if 35 <= v <= 42:  # Celsius
                v = round(v * 9 / 5 + 32, 1)
            if qd["scale"]["min"] - 3 <= v <= qd["scale"]["max"] + 3:
                return [], max(qd["scale"]["min"], min(qd["scale"]["max"], v))
        if re.search(r"\b(didn.?t|did not|not|no|never)\b.*\b(measure|check|thermometer)|\bno thermometer\b", low):
            return [qd["scale"]["skip"]["value"]], None
        return [], None
    opts = qd["options"]
    hits = [o["value"] for o in opts if f" {o['label'].lower()} " in low or o["label"].lower() in low]
    if hits:
        return (hits[:1] if qd["kind"] == "single" else hits), None
    neg = re.search(r"\b(no|none|nothing|nope|not really|neither|nahi|na)\b", low)
    excl = next((o["value"] for o in opts if o.get("exclusive")), None)
    if neg and excl:
        return [excl], None
    if neg:
        no = next((o["value"] for o in opts if o["label"].lower().startswith("no")), None)
        if no:
            return [no], None
    if re.search(r"\b(yes|yeah|haan|ha|little|bit)\b", low):
        yes = next((o["value"] for o in opts if o["label"].lower().startswith("yes")), None)
        if yes:
            return [yes], None
    # word overlap with an option (e.g. "at night" -> "Worse at night")
    words = set(re.findall(r"[a-z]{4,}", low))
    scored = [(len(words & set(re.findall(r"[a-z]{4,}", o["label"].lower()))), o["value"]) for o in opts if not o.get("exclusive")]
    scored = [s for s in scored if s[0] > 0]
    if scored:
        scored.sort(reverse=True)
        return ([scored[0][1]] if qd["kind"] == "single" else [v for n, v in scored if n == scored[0][0]]), None
    return [], None


def _note_extra(st: dict, text: str) -> None:
    st["extra"].append(text.strip()[:200])
    ex = extract_deterministic(text, patient_id="guided", language=st["lang"])
    for s in ex.symptoms:
        if not getattr(s, "present", True) or s.name in st["symptoms"]:
            continue
        st["symptoms"].append(s.name)
        fam = _FAMILY_OF.get(s.name)
        if fam and fam not in st["families"]:
            st["families"].append(fam)
            st["features"] = sorted(set(st["features"]) | {f"fam:{fam}"})
        st["notes"].append({"key": s.name, "label": _cap(_LABEL.get(s.name, s.name)), "value": "Yes",
                            "pill": _cap(_LABEL.get(s.name, s.name)), "tone": None})
    rf = red_flags.check(text, st["lang"], st.get("age_years"))
    if rf.triggered and rf.kind in ("emergency", "mental_health"):
        st["emergency"] = {"kind": rf.kind, "messages": list(rf.messages), "call_numbers": list(rf.call_numbers), "signs": []}
        st["status"] = "emergency"
    elif rf.triggered and "urgent" not in st["flags"]:
        st["flags"].append("urgent")


def _answer_safety(st: dict, turn: dict, values: list[str]) -> dict:
    qd = turn["question"]
    by_value = {o["value"]: o for o in qd["options"]}
    chosen = [v for v in values if v in by_value]
    if not chosen:
        raise ValueError("Pick at least one answer")
    if "none" in chosen:
        chosen = ["none"]
    turn["answered"] = {"values": chosen, "label": ", ".join(by_value[v]["label"] for v in chosen)}
    st["turns"].append({"role": "user", "text": turn["answered"]["label"], "at": _now_iso()})
    st["answers"]["safety"] = {"values": chosen, "label": turn["answered"]["label"]}
    if chosen == ["none"]:
        st["notes"].append({"key": "safety", "label": "Danger signs", "value": "None", "pill": "No danger signs", "tone": "ok"})
        _ask_next(st, "Good, that's reassuring.")
        return st
    # A danger sign: the red-flag rules decide whether it is an emergency or a same-day visit
    words = {o["value"]: o.get("words") or o["label"] for o in qd["options"]}
    kinds, messages = [], []
    for v in chosen:
        rf = red_flags.check(words[v], st["lang"], st.get("age_years"))
        kinds.append(rf.kind if rf.triggered else "urgent")
        messages.extend(m for m in rf.messages if m not in messages)
    signs = [by_value[v]["label"] for v in chosen]
    st["notes"].append({"key": "safety", "label": "Danger signs", "value": _join(signs), "pill": _join(signs), "tone": "danger"})
    kind = "emergency" if "emergency" in kinds else "mental_health" if "mental_health" in kinds else "urgent"
    if not messages:
        messages = ["A danger sign like this needs a doctor today. If it gets worse, call 108 / 112."]
    st["emergency"] = {"kind": kind, "messages": messages, "call_numbers": ["108", "112"], "signs": signs}
    st["status"] = "emergency"
    lead = ("Thank you. That sign needs help now." if kind != "urgent"
            else "Thank you for telling me. That sign means a doctor should see you today.")
    st["turns"].append({"role": "assistant", "lead": lead, "ask": None, "question": None, "at": _now_iso()})
    if kind == "urgent":
        # Still useful: who to see and what to do, with "today" as the timing
        st["flags"].append("today")
        st["status"] = "done"
        st["summary"] = _summary(st)
    return st


def _record(st: dict, q: Question, values: list[str], number: float | None) -> tuple[str, str | None, str | None]:
    feats = set(st["features"])
    if q.kind == "scale":
        if values and values[0] == q.scale["skip"]["value"]:
            return q.scale["skip"]["label"], "Not measured", "That's alright."
        if number is None:
            raise ValueError("Pick a reading")
        v = max(q.scale["min"], min(q.scale["max"], float(number)))
        band, tone = _temp_band(v)
        if v >= 102.2:
            feats.add("temp:high")
        if v >= 104.0 and "urgent" not in st["flags"]:
            st["flags"].append("urgent")
        st["features"] = sorted(feats)
        st["temp"] = v
        lab = _fmt_temp(v)
        return lab, lab, f"{lab} is {'a' if band[0] not in 'AEIOU' else 'an'} {band.lower()}." if band != "No fever" else f"{lab} is a normal reading."
    by_value = {o.value: o for o in q.options}
    chosen = [v for v in values if v in by_value]
    if not chosen:
        raise ValueError("Pick an answer")
    if q.kind == "single":
        chosen = chosen[:1]
    excl = [v for v in chosen if by_value[v].exclusive]
    if excl:
        chosen = excl[:1]
    for v in chosen:
        o = by_value[v]
        if o.feature:
            feats.add(o.feature)
        if o.flag and o.flag not in st["flags"]:
            st["flags"].append(o.flag)
    st["features"] = sorted(feats)
    label = ", ".join(by_value[v].label for v in chosen)
    note = ", ".join(by_value[v].note or by_value[v].label for v in chosen)
    reflect = next((by_value[v].reflect for v in chosen if by_value[v].reflect), None)
    if reflect == "{cough_reflect}":
        reflect = ("A dry cough without blood helps narrow this down." if "cough:dry" in feats
                   else "No blood is reassuring.")
    if any(by_value[v].flag == "emergency" for v in chosen):
        st["emergency"] = {"kind": "emergency", "messages": ["Coughing up a lot of blood needs emergency care. Call 108 / 112."]
                           if q.key == "cough_blood" else ["This needs emergency care. Call 108 / 112."],
                           "call_numbers": ["108", "112"], "signs": [label]}
        st["status"] = "emergency"
        st["turns"].append({"role": "assistant", "lead": "Thank you. This needs help now.", "ask": None, "question": None, "at": _now_iso()})
    return label, note, reflect


def _upsert_note(st: dict, q: Question, note: str) -> None:
    if q.key == "age":
        st["notes"].append({"key": "age", "label": "Age", "value": note, "pill": note, "tone": None})
        return
    if q.key == "duration":
        main = next((n for n in st["notes"] if n["key"] == "main"), None)
        st["days"] = {"Since today": 0.5, "2–3 days": 3.0, "About a week": 7.0, "More than 2 weeks": 15.0}.get(note)
        if main:
            main["value"] = main["pill"] = f"{main['value'].split(',')[0]}, {note.lower() if note != 'Since today' else 'since today'}"
        return
    tone = None
    if q.key == "temperature" and st.get("temp") is not None:
        tone = _temp_band(st["temp"])[1]
    if q.merge_into:
        row = next((n for n in st["notes"] if n["key"] == q.merge_into), None)
        if row:
            if row["value"] in ("Yes", ""):
                row["value"] = _cap(note)
            elif note.lower() not in row["value"].lower():
                row["value"] = f"{row['value']}, {note.lower() if not note[:1].isupper() or note in ('Dry',) else note}"
            row["pill"] = row["value"] if row["key"] != "cough" else (
                "Dry cough" if row["value"] == "Dry" else row["value"])
            if q.key == "cough_blood" and "blood" in note and "no blood" not in note:
                row["tone"] = "danger"
            return
    existing = next((n for n in st["notes"] if n["key"] == q.key), None)
    entry = {"key": q.key, "label": q.note_label, "value": note, "pill": note if q.key != "breathing" else f"Breathing: {note.lower()}",
             "tone": tone}
    if existing:
        existing.update(entry)
    else:
        st["notes"].append(entry)


# -------------------------------------------------------------------------------------------------- next question
def _question_dict(st: dict, key: str) -> dict:
    if key == "safety":
        fam = FAMILIES[st["families"][0]]
        opts = [{"value": f"d{i}", "label": lab, "words": words, "exclusive": False} for i, (lab, words) in enumerate(fam.danger)]
        opts.append({"value": "none", "label": "None of these", "exclusive": True})
        what = fam.label if fam.key != "general" else "this"
        return {"key": "safety", "kind": "multi", "caption": "Safety check", "icon": "heart", "card_title": True,
                "text": f"With the {what}, do you have any of these?" if fam.key != "general" else "Do you have any of these right now?",
                "options": opts, "scale": None}
    q = _question(key)
    assert q is not None
    return {"key": q.key, "kind": q.kind, "caption": q.caption, "icon": q.icon, "card_title": q.card_title, "text": q.text,
            "options": [{"value": o.value, "label": o.label, "exclusive": o.exclusive} for o in q.options],
            "scale": dict(q.scale) if q.scale else None}


def _ask_next(st: dict, lead: str | None, first: bool = False) -> None:
    asked = set(st["answers"]) | {t["question"]["key"] for t in st["turns"] if t["role"] == "assistant" and t.get("question")}
    nxt = next((k for k in st.get("plan", []) if k not in asked), None)
    if nxt is None:
        st["status"] = "done"
        st["summary"] = _summary(st)
        st["turns"].append({"role": "assistant", "lead": (lead + " " if lead else "") + "Thanks. Putting it all together.",
                            "ask": None, "question": None, "at": _now_iso()})
        return
    qd = _question_dict(st, nxt)
    st["turns"].append({"role": "assistant", "lead": lead, "ask": None if qd["card_title"] else qd["text"], "question": qd,
                        "at": _now_iso()})


# ------------------------------------------------------------------------------------------------------- summary
def _signal(st: dict) -> str:
    parts = [st["text"]]
    for k, a in st["answers"].items():
        if k == "safety" or not a.get("label"):
            continue
        q = _question(k)
        if q and q.kind == "scale" and a.get("number") is not None:
            parts.append(f"temperature {a['label']}")
        elif q:
            parts.append(f"{q.note_label.lower()}: {a['label']}")
    if "breath:wheeze" in st["features"]:
        parts.append("wheezing")
    if "breath:night" in st["features"]:
        parts.append("cough worse at night")
    parts.extend(st.get("extra", []))
    return ". ".join(parts)


def _age_from_answers(st: dict) -> int | None:
    if st.get("age_years") is not None:
        return st["age_years"]
    a = (st["answers"].get("age") or {}).get("values") or []
    return {"u18": 12, "18-40": 30, "41-60": 50, "60+": 68}.get(a[0]) if a else None


def possibilities(features: set[str], limit: int = 3) -> list[dict]:
    scored: list[tuple[float, Possibility]] = []
    for p in POSSIBILITIES:
        if not all(n in features for n in p.needs):
            continue
        if p.any_of and not any(a in features for a in p.any_of):
            continue
        if any(a in features for a in p.against):
            continue
        hits = sum(1 for a in p.any_of if a in features)
        scored.append((p.weight + 0.4 * hits, p))
    scored.sort(key=lambda x: -x[0])
    out = [{"name": p.name, "plain": p.plain} for _, p in scored[:limit]]
    if not out:
        out = [{"name": "Needs a doctor's look", "plain": "I couldn't narrow this down from what you told me"}]
    return out


def _short_test(name: str) -> str:
    low = name.lower()
    for k, v in _TEST_SHORT:
        if k in low:
            return v
    return re.split(r"\s*[(/&]", name)[0].strip()


def _summary(st: dict) -> dict:
    sig = _signal(st)
    age = _age_from_answers(st)
    ex = extract_deterministic(sig, patient_id="guided", language=st["lang"])
    r = classify_and_route(sig, lang=st["lang"], extraction=ex, age_years=age)
    title = r.specialty_title or "General Physician"
    if "/" in title:  # "Physician / Infectious Disease Specialist" -> the first one, the other as the alternative
        title, alt = [s.strip() for s in title.split("/", 1)]
    else:
        alt = None
    urgency = r.urgency_code  # routine | priority | emergency
    if "today" in st["flags"] or "urgent" in st["flags"]:
        urgency = "priority" if urgency == "routine" else urgency
    if (age or 0) >= 60 and "fam:fever" in st["features"] and urgency == "routine":
        urgency = "priority"
    timing = {"routine": "within a week", "priority": "within a day or two", "emergency": "now"}.get(urgency, "within a week")
    if "today" in st["flags"]:
        timing = "today"
    tests_raw = recommend_for_turn(sig, duration_days=float(st.get("days") or 0), urgent=urgency != "routine", max_items=6)
    tests, seen = [], set()
    for t in tests_raw:
        short = _short_test(t["investigation_name"])
        if short in seen:
            continue
        seen.add(short)
        tests.append({"name": short, "full": t["investigation_name"], "why": t.get("why_relevant") or ""})
    care: list[str] = []
    fams = [FAMILIES[f] for f in st["families"]]
    # interleave: first item of each family, then the rest (fluids, cold drinks, rest…)
    for i in range(3):
        for f in fams:
            if i < len(f.self_care) and f.self_care[i] not in care:
                care.append(f.self_care[i])
    care = care[:3]
    sooner: list[str] = []
    for f in reversed(fams):  # the second family's signs first reads naturally: "Breathing gets hard, …, or the fever …"
        for c in f.sooner:
            if c not in sooner:
                sooner.append(c)
    sooner = sooner[:3]
    sooner_text = _cap(_join(sooner, "or")) + "." if sooner else ""
    conditions = possibilities(set(st["features"]))
    asked = len([k for k in st["answers"]])
    started = datetime.fromisoformat(st["started_at"])
    minutes = max(1, round((datetime.now(timezone.utc) - started).total_seconds() / 60))
    plain = _DOCTOR_PLAIN.get(title) or _DOCTOR_PLAIN.get(r.legacy_specialist) or r.primary_department
    summary = {
        "heading": "Here's what I think, and what to do next",
        "note": "Based on what you told me. This is guidance, not a diagnosis.",
        "conditions": conditions,
        "doctor": {"title": title, "plain": plain, "alternative": alt, "qualification": r.qualification, "timing": timing,
                   "urgency": urgency, "why": r.routing_reason, "find": f"{title} near me"},
        "tests": tests,
        "until_then": care,
        "sooner": sooner_text,
        "asked": asked,
        "minutes": minutes,
        "urgent": urgency != "routine",
    }
    summary["share_text"] = share_text(st, summary)
    return summary


def share_text(st: dict, s: dict) -> str:
    lines = [f"Health consultation — {st.get('title') or 'symptoms'}",
             f"Date: {st['started_at'][:10]}", "", "What I told Sushrut AI:"]
    for n in st["notes"]:
        lines.append(f"- {n['label']}: {n['value']}")
    lines += ["", "What it could be (guidance, not a diagnosis):"]
    lines += [f"- {c['name']} ({c['plain']})" for c in s["conditions"]]
    d = s["doctor"]
    lines += ["", f"Who to see: {d['title']} ({d['plain']}), {d['timing']}"]
    if s["tests"]:
        lines.append("Tests they may suggest: " + ", ".join(t["name"] for t in s["tests"]))
    if s["until_then"]:
        lines.append("Until then: " + "; ".join(s["until_then"]))
    if s["sooner"]:
        lines.append("Get help sooner if: " + s["sooner"])
    return "\n".join(lines)


# ---------------------------------------------------------------------------------------------------------- view
def view(st: dict, cid: str) -> dict:
    status = st.get("status", "asking")
    pend = pending(st)
    pend_q = _question(pend) if pend and pend != "safety" else None
    stage_now = "summary" if status in ("done", "emergency") else ("safety" if pend == "safety" else
                                                                     (pend_q.stage if pend_q else "details"))
    plan = st.get("plan", [])
    stage_of = {k: ("safety" if k == "safety" else (_question(k).stage if _question(k) else "details")) for k in plan}
    order = [k for k, _ in STAGES]
    stages = []
    for key, label in STAGES:
        if key == "symptoms":
            fill = 1.0
        elif key == "summary":
            fill = 1.0 if status == "done" else 0.0
        else:
            keys = [k for k in plan if stage_of[k] == key]
            done = [k for k in keys if k in st["answers"]]
            if status == "done":
                fill = 1.0
            elif status == "emergency":  # stopped early: only what was answered counts
                fill = (len(done) / len(keys)) if keys else 0.0
            elif not keys:
                fill = 1.0 if order.index(key) < order.index(stage_now) else 0.0
            else:
                fill = len(done) / len(keys)
        state = "done" if fill >= 1 and key != stage_now else ("active" if key == stage_now else "todo")
        stages.append({"key": key, "label": label, "fill": round(fill, 3), "state": state})
    still = []
    if status == "asking":
        for k in plan:
            if k in st["answers"]:
                continue
            if k == "safety":
                still.append({"key": k, "label": "Danger signs"})
            elif (q := _question(k)):
                if not any(s["label"] == q.short for s in still):
                    still.append({"key": k, "label": q.short})
    return {
        "id": cid, "status": status, "lang": st["lang"], "title": st.get("title"), "started_at": st["started_at"],
        "stages": stages, "stage": stage_now, "turns": st["turns"], "pending": pend,
        "notes": st["notes"], "still_to_ask": still, "summary": st.get("summary"), "emergency": st.get("emergency"),
        "asked": len(st["answers"]), "disclaimer": "Sushrut AI gives health guidance, not a diagnosis. In an emergency call 108 / 112.",
    }
