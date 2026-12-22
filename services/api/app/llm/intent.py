"""What is the person asking? Routes each chat message before the model is called.

The answer schema used to require possible conditions, tests and a specialist for every message, so "Hi" or
"What should I eat for lunch?" got a diagnosis. Now:
  greeting / thanks_bye / about_app / off_topic -> fixed reply, no model call
  medicine / nutrition_lifestyle / report_question / general_health -> model, general schema (no diagnosis)
  symptoms -> model, symptom schema (conditions, urgency, tests) + "check step by step" suggestion

Layers: whole-utterance phrase lists -> keyword cues (symptom / medicine / food / report) -> bge-m3
nearest-centroid over seed examples -> default general_health. Red-flag rules and Llama Guard still run first.
"""
from __future__ import annotations

import math
import re
from typing import Literal

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

Intent = Literal["greeting", "thanks_bye", "about_app", "off_topic", "symptoms", "medicine",
                 "nutrition_lifestyle", "report_question", "general_health"]
CONVERSATIONAL = {"greeting", "thanks_bye", "about_app", "off_topic"}
# Only exact phrase matches get a fixed reply. "off_topic" comes from the fuzzy embedding layer, so it still goes to
# the model (told to answer anything health-related): a wrong guess must never refuse a real symptom question.
FIXED_REPLY = {"greeting", "thanks_bye", "about_app"}

# ---------------------------------------------------------------- whole-utterance phrases
_GREET = {
    "hi", "hii", "hiii", "hello", "helo", "hlo", "hey", "heya", "hey there", "hi there", "hello there", "yo",
    "good morning", "good afternoon", "good evening", "good night", "gm", "morning",
    "namaste", "namaskar", "namaskaram", "namaskara", "vanakkam", "sat sri akal", "salaam", "salam",
    "assalamualaikum", "ram ram", "radhe radhe", "jai shri krishna", "pranam", "kem cho", "nomoshkar",
    "how are you", "how r u", "how are you doing", "kaise ho", "kaise hain", "kaise hain aap", "aap kaise hain",
    "kya haal hai", "kya hal hai", "hello how are you", "hi how are you",
    "नमस्ते", "नमस्कार", "हैलो", "हेलो", "हाय", "प्रणाम", "राम राम", "कैसे हो", "आप कैसे हैं", "क्या हाल है",
    "সুপ্রভাত", "নমস্কার", "হ্যালো", "வணக்கம்", "నమస్తే", "నమస్కారం", "హలో", "નમસ્તે", "કેમ છો",
    "ನಮಸ್ಕಾರ", "ಹಲೋ", "നമസ്കാരം", "ହେଲୋ", "ନମସ୍କାର",
}
_THANKS = {
    "thanks", "thank you", "thank u", "thanku", "thx", "ty", "tq", "thanks a lot", "thank you so much",
    "ok", "okay", "ok thanks", "okay thanks", "ok thank you", "great", "nice", "good", "cool", "fine", "got it",
    "bye", "goodbye", "good bye", "see you", "see ya", "tata", "alvida",
    "dhanyavad", "dhanyawad", "shukriya", "theek hai", "thik hai", "accha", "achha", "acha", "badhiya",
    "धन्यवाद", "शुक्रिया", "ठीक है", "अच्छा", "बढ़िया", "अलविदा", "ধন্যবাদ", "நன்றி", "ధన్యవాదాలు",
    "આભાર", "ಧನ್ಯವಾದ", "ಧನ್ಯವಾದಗಳು", "നന്ദി", "ଧନ୍ୟବାଦ",
}
_ABOUT = {
    "who are you", "what are you", "what can you do", "what do you do", "how do you work", "how can you help",
    "how can you help me", "what can you help with", "what is sushrutai", "what is this app", "what is this",
    "are you a doctor", "are you human", "are you a bot", "what is your name", "your name",
    "tum kaun ho", "aap kaun ho", "aap kya kar sakte ho", "tum kya kar sakte ho", "aap kaun hain",
    "तुम कौन हो", "आप कौन हैं", "आप क्या कर सकते हैं", "तुम क्या कर सकते हो", "आप कौन हो",
}
_FILLER_WORDS = {"sushrutai", "sushrut", "ai", "dear", "bro", "buddy", "ji", "sir", "madam", "mam", "please", "plz",
                 "again", "there", "जी", "सर", "कृपया"}


def _strip_filler(p: str) -> str:
    """Drop polite / filler words word by word (a regex word boundary does not work for Indic scripts)."""
    return " ".join(w for w in p.split() if w not in _FILLER_WORDS)


def _norm(text: str) -> str:
    t = text.lower()
    t = re.sub(r"[☀-➿\U0001F300-\U0001FAFF]", " ", t)  # emoji
    t = re.sub(r"[.,!?।॥:;\"'“”‘’()\-…]+", " ", t)
    return re.sub(r"\s+", " ", t).strip()


def _phrase_intent(text: str) -> Intent | None:
    n = _norm(text)
    if not n or len(n.split()) > 8:
        return None
    # split on punctuation / "and" BEFORE normalising, so "hey there, how are you?" is two short phrases
    raw = re.split(r"[,.!?।;]+|\s(?:and|और|&)\s", text.lower())
    parts = [_norm(p) for p in raw if _norm(p)] or [n]
    kinds: list[Intent] = []
    for p in parts:
        p2 = _strip_filler(p)
        if p2 in _GREET or p in _GREET:
            kinds.append("greeting")
        elif p2 in _THANKS or p in _THANKS:
            kinds.append("thanks_bye")
        elif p2 in _ABOUT or p in _ABOUT:
            kinds.append("about_app")
        elif not p2:
            continue
        else:
            return None  # something else is in the message: not purely conversational
    if not kinds:
        return None
    return "about_app" if "about_app" in kinds else "greeting" if "greeting" in kinds else "thanks_bye"


# ---------------------------------------------------------------- keyword cues
SYMPTOM = re.compile(
    r"(?i)fever|temperature (is|of|high)|high temp|\bpain(ful|s)?\b|\baches?\b|\baching\b|\bhurts?\b|\bhurting\b|\bsore(ness)?\b|"
    r"\bcough|(?<!cold )\b(a|the|have|got|caught|with) cold\b|cold and cough|runny nose|blocked nose|sneez|\bvomit|"
    r"nausea|throwing up|diarrh|loose motion|constipat|headache|migraine|dizz|vertigo|\bfaint|giddy|breathless|"
    r"short(ness)? of breath|can'?t breathe|breathing (problem|difficult|trouble)|wheez|chest (pain|tight)|"
    r"tightness in (my )?chest|\bchill(s|ing)?\b|\brigor(s)?\b|\bshiver(ing)?\b|acidity|acid reflux|heartburn|"
    r"\bbloat(ed|ing)?\b|indigestion|\bstomach upset\b|phlegm|mucus|congestion|stiff(ness)?|\btremor|\bsweat(ing|s)?\b|"
    r"\brash|\bitch|\bswell|\bswollen|\bbleed|blood in|burning (urine|sensation|feet)|\bcramps?\b|fatigue|\btired\b|"
    r"weakness|\bweak\b|\bnumb\b|numbness|tingl|palpitat|insomnia|can'?t sleep|period pain|missed (my )?period|"
    r"burning (while|when|during)|passing urine|while urinating|pain (while|when) urinat|frequent urination|"
    r"irregular period|discharge|\binjur|\bwound|\bcut myself|\bsprain|\bbruis|\bbitten|\bbite\b|\bstung\b|\bsting\b|\blump\b|"
    r"infection|allerg|jaundice|yellow (eyes|skin)|\bulcer|toothache|ear ?ache|ringing in (the |my )?ear|tinnitus|"
    r"red eye|blurred vision|double vision|unwell|\bsick\b|\bill\b|not feeling (well|good)|feeling low|body ache|"
    r"(back|neck|shoulder|knee|hip|leg|arm|hand|foot|ankle|wrist|jaw|pelvic|joint|muscle) (pain|ache|stiffness|swelling|spasm)|"
    r"can'?t eat|cannot eat|not able to eat|no appetite|loss of appetite|"
    r"swallow|\bdysphagia\b|sore throat|"
    r"bukhar|bukhaar|\bdard\b|khansi|khaansi|jukam|zukam|\bulti\b|\bdast\b|chakkar|saans (phool|lene)|\bsujan\b|"
    r"soojan|khujli|\bjalan\b|kamzori|kamjori|thakan|thakaan|pet (dard|me|mein|kharab|phool)|sir ?dard|sar ?dard|"
    r"tabiyat|tabiyet|bhook nahi|kharash|gal(a|e) (me|mein|dukh|kharab|baith|kharash)|badan dard|kamar dard|"
    r"jodo?n? (me|mein) dard|ghutno?n? (me|mein) dard|khasi|zukham|naak beh|aankh (lal|me jalan)|"
    r"thand lag|kampkampi|seene me jalan|ghabrahat|bechaini|"
    r"बुखार|ज्वर|दर्द|खांसी|खाँसी|जुकाम|ज़ुकाम|सर्दी लग|उल्टी|दस्त|चक्कर|सांस|साँस|सूजन|खुजली|जलन|कमजोरी|"
    r"कमज़ोरी|थकान|पेट दर्द|पेट में|सिर दर्द|सिरदर्द|तबीयत|भूख नहीं|ठंड लग|कंपकंपी|घबराहट|"
    r"জ্বর|ব্যথা|কাশি|বমি|মাথা\s*ঘোর|মাথা\s*ভারী|মাথা\s*ব্যথা|দুর্বল|শরীর\s*খারাপ|শরীর\s*ভালো\s*না|শ্বাসকষ্ট|"
    r"শীত\s*লাগ|কাঁপুনি|গ্যাস|অম্বল|বুক\s*জ্বালা|পেট\s*ফাঁপা|ঘাড়\s*ব্যথা|কোমর\s*ব্যথা|অবশ|ঝিঁঝিঁ|"
    r"matha\s*ghur|matha\s*betha|buke\s*betha|shorir\s*kharap|durbol|jwor|kanpuni|ombol|buk\s*jwala|komor\s*betha|"
    r"காய்ச்சல்|வலி|இருமல்|வாந்தி|జ్వరం|నొప్పి|దగ్గు|వాంతి|दुखणे|खोकला|"
    r"તાવ|દુખાવો|ઉધરસ|ઉલટી|ಜ್ವರ|ನೋವು|ಕೆಮ್ಮು|ವಾಂತಿ|പനി|വേദന|ചുമ|ഛർദ്ദി|ଜ୍ୱର|ଯନ୍ତ୍ରଣା|କାଶ|ବାନ୍ତି")
# looks like a symptom word but is not
SYMPTOM_FALSE = re.compile(r"(?i)cold (drink|water|coffee|storage)|burn (fat|calories)|pain ?killers?")

MEDICINE = re.compile(
    r"(?i)\btablets?\b|\btabs?\b|capsules?|\bsyrup|injection|\bdoses?\b|dosage|\bmg\b|medicines?|medication|"
    r"\bdrugs?\b|\bpills?\b|side ?effects?|\bgeneric|substitute|jan aushadhi|pharmacy|chemist|antibiotics?|"
    r"antacid|pain ?killers?|supplements?|"
    r"\bdawai|\bdawa\b|\bdavai|\bgoli\b|दवा|दवाई|गोली|टैबलेट|सिरप|इंजेक्शन|"
    r"\bdolo\b|crocin|calpol|combiflam|disprin|brufen|\bpan[ -]?(40|d)\b|rantac|digene|\beno\b|vicks|benadryl|"
    r"allegra|azithral|augmentin|metformin|glycomet|telma|amlodipine|ecosprin|thyronorm|eltroxin|shelcal|"
    r"becosules|zincovit|limcee|\bors\b|electral|cetirizine|paracetamol|ibuprofen|omeprazole|pantoprazole|"
    r"atorvastatin")
# an actual question about a medicine (vs merely mentioning one taken while describing symptoms)
MEDICINE_Q = re.compile(
    r"(?i)can i (take|give|have|use)|should i (take|give|stop)|is it safe|safe (to|for|in)|side ?effects?|"
    r"what is\b|what are\b|what'?s\b|kya hai|kya hota|kaise le|kab le|how (to|do i|should i) take|when (to|should i) take|"
    r"dose of|dosage|alternative|substitute|cheaper|generic|price|cost|interact|together with|along with|"
    r"instead of|for what|used for|kis liye|किस लिए|क्या है|ले सकते|ले सकता|ले सकती|कैसे लें|कब लें")
FOOD = re.compile(
    r"(?i)\beat\b|eating|\bfoods?\b|\bdiet\b|\bmeals?\b|breakfast|lunch|dinner|snack|recipe|\bdrinks?\b|"
    r"water intake|fruits?\b|vegetables?|protein|calorie|lose weight|weight loss|gain weight|weight gain|"
    r"\bcurd\b|\bdahi\b|\bmilk\b|\brice\b|\broti\b|chapati|\bdal\b|\bghee\b|\beggs?\b|chicken|\bfish\b|\btea\b|"
    r"coffee|\bjuice|salad|millets?|paneer|\bnuts\b|honey|jaggery|\bgur\b|belly fat|body fat|\bfat loss|"
    r"(good|bad|safe|ok|okay) (for|in) (a )?(diabetic|diabetics|diabetes|bp|blood pressure|heart|kidney|pregnancy|"
    r"thyroid|cholesterol)|"
    r"khana|khaana|nashta|bhojan|kya khaye|kya khau|kya khana|खाना|भोजन|नाश्ता|खाएं|खाऊं|खाऊँ|खाएँ|आहार")
# asking what to eat — answered as nutrition even when a symptom is mentioned ("what to eat in fever?")
FOOD_Q = re.compile(
    r"(?i)what (should|can|to|do) (i |we )?(eat|drink|have)|what (food|foods|diet)|which (food|foods|fruit|fruits)|"
    r"(diet|food|foods) (for|in|during|to avoid|to eat|chart|plan)|best (food|foods|diet)|foods? (that|to)|recipe|"
    r"healthy (lunch|dinner|breakfast|snack|meal)|kya khaye|kya khaaye|kya khau|kya khana chahiye|kya khayen|"
    r"क्या खाएं|क्या खाऊं|क्या खाना|क्या खाएँ")
ACTIVITY = re.compile(
    r"(?i)exercise|workout|\bwalk(ing)?\b|yoga|\bgym\b|fitness|\bsleep\b|"
    r"lifestyle|healthy habit|stress (relief|management)|vyayam|व्यायाम|योग|नींद")
REPORT = re.compile(
    r"(?i)\breports?\b|\bresults?\b|\blab\b|blood test|test (value|result|report)|hba1c|\bcbc\b|\blft\b|\bkft\b|"
    r"\btsh\b|lipid profile|thyroid (test|report)|my (sugar|hb|haemoglobin|hemoglobin|cholesterol|creatinine) "
    r"(is|level|was)|normal range|reference range|x-?ray report|scan report|ultrasound report|"
    r"\b(ldl|hdl|vldl|triglycerides?|sgpt|sgot|alt|ast|creatinine|urea|tsh|t3|t4|hba1c|a1c|h(a)?emoglobin|hb|"
    r"platelets?|esr|crp|vitamin d|b12|ferritin|uric acid|bilirubin|psa)\b[^.?!]{0,20}\d|"
    r"रिपोर्ट|जांच|जाँच")

_generics: set[str] | None = None


async def _generic_names(db: AsyncSession) -> set[str]:
    global _generics
    if _generics is None:
        from app.models import Generic
        _generics = {g for g in await db.scalars(select(Generic.inn_name)) if g and len(g) >= 5}
    return _generics


def keyword_intent(text: str, generic_hit: bool = False) -> Intent | None:
    sym = bool(SYMPTOM.search(SYMPTOM_FALSE.sub(" ", text)))
    med = generic_hit or bool(MEDICINE.search(text))
    # A question *about* food or a medicine is answered as that, even if a symptom is mentioned
    # ("what to eat in fever?", "can I take Dolo for fever?"): those answers must not become a diagnosis list.
    # A medicine merely mentioned while describing symptoms ("fever 2 days, took Crocin") stays a symptom question.
    if FOOD_Q.search(text):
        return "nutrition_lifestyle"
    if med and (MEDICINE_Q.search(text) or not sym):
        return "medicine"
    rep = bool(REPORT.search(text))
    if rep and not sym:
        return "report_question"
    if sym:
        return "symptoms"
    if FOOD.search(text) or ACTIVITY.search(text):
        return "nutrition_lifestyle"
    return None


# ---------------------------------------------------------------- embedding fallback
SEEDS: dict[str, list[str]] = {
    "off_topic": ["what is the capital of france", "tell me a joke", "who won the cricket match yesterday",
                  "write a poem about the sea", "what is the weather today", "convert 5 km to miles",
                  "recommend a good movie", "what is the price of gold", "help me with my maths homework",
                  "who is the prime minister", "translate this sentence to french", "book a train ticket",
                  "kal ka match kaun jeeta", "mujhe ek joke sunao", "मौसम कैसा है"],
    "general_health": ["how can i stay healthy", "how to improve immunity", "is it safe to get vaccinated",
                       "how much water should i drink a day", "what is blood pressure", "what causes diabetes",
                       "how to prevent dengue", "what is a normal heart rate", "how often should i get a health checkup",
                       "how to reduce stress", "is smoking harmful", "what is cholesterol",
                       "sehat kaise achhi rakhe", "immunity kaise badhaye", "डायबिटीज क्या है"],
    "symptoms": ["i am feeling uneasy and off balance since morning", "my legs feel heavy and cramped when walking",
                 "i have a burning sensation in my throat after meals", "my ears feel blocked and ringing since yesterday",
                 "i feel shaky and sweaty all of a sudden", "my vision keeps getting foggy on and off",
                 "mujhe subah se bechaini aur chakkar jaisa lag raha hai", "amar shorir ta kemon jeno korche"],
}
_centroids: dict[str, list[float]] | None = None


def _cos(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b))
    na = math.sqrt(sum(x * x for x in a)) or 1.0
    nb = math.sqrt(sum(y * y for y in b)) or 1.0
    return dot / (na * nb)


async def _embedding_intent(text: str) -> Intent | None:
    global _centroids
    from app.rag.store import _embed
    if _centroids is None:
        cents: dict[str, list[float]] = {}
        for label, ex in SEEDS.items():
            vecs = await _embed(ex)
            if not vecs:
                return None
            cents[label] = [sum(col) / len(vecs) for col in zip(*vecs)]
        _centroids = cents
    v = await _embed([text])
    if not v:
        return None
    sims = {k: _cos(v[0], c) for k, c in _centroids.items()}
    best = max(sims, key=sims.get)
    sorted_vals = sorted(sims.values(), reverse=True)
    margin = sorted_vals[0] - sorted_vals[1] if len(sorted_vals) > 1 else 0.0
    if best == "off_topic" and margin >= 0.04:
        return "off_topic"
    if best == "symptoms" and margin >= 0.04:
        return "symptoms"
    return None


async def classify(db: AsyncSession, text: str, *, has_image: bool = False) -> Intent:
    if not has_image and (p := _phrase_intent(text)):
        return p
    words = {w for w in re.findall(r"[a-z]{5,}", text.lower())}
    generic_hit = bool(words & await _generic_names(db))
    if k := keyword_intent(text, generic_hit):
        return k
    if has_image:
        return "general_health"
    if e := await _embedding_intent(text):
        return e
    return "general_health"


# ---------------------------------------------------------------- fixed replies (no model call)
ACTIONS = [{"key": "checkSymptoms", "href": "/ask/check"}, {"key": "readRx", "href": "/medicines/rx"},
           {"key": "cheaperMeds", "href": "/medicines"}, {"key": "myReports", "href": "/records"}]

FIXED: dict[str, dict[str, str]] = {
    "greeting": {
        "en": "Hello! I'm Sushrut AI, your personal health assistant. I can help you understand symptoms, medicines, and when to see a doctor. What's bothering you today?",
        "bn": "নমস্কার! আমি Sushrut AI, আপনার ব্যক্তিগত স্বাস্থ্য সহায়ক। উপসর্গ, ওষুধ, আর কখন ডাক্তার দেখানো দরকার — এসব বুঝতে আমি আপনাকে সাহায্য করতে পারি। আজ আপনার কী সমস্যা হচ্ছে?",
        "hi": "नमस्ते! मैं Sushrut AI हूँ, आपका निजी स्वास्थ्य सहायक। लक्षण, दवाइयाँ, और डॉक्टर को कब दिखाना है — यह समझने में मैं आपकी मदद कर सकती हूँ। आज आपको क्या परेशानी है?",
        "ta": "வணக்கம்! நான் Sushrut AI, உங்கள் தனிப்பட்ட உடல்நல உதவியாளர். அறிகுறிகள், மருந்துகள், எப்போது மருத்துவரைப் பார்க்க வேண்டும் என்பதைப் புரிந்துகொள்ள நான் உதவ முடியும். இன்று உங்களுக்கு என்ன தொந்தரவு?",
        "te": "నమస్కారం! నేను Sushrut AI, మీ వ్యక్తిగత ఆరోగ్య సహాయకురాలిని. లక్షణాలు, మందులు, డాక్టర్‌ను ఎప్పుడు కలవాలి అనేవి అర్థం చేసుకోవడంలో నేను సహాయం చేయగలను. ఈరోజు మిమ్మల్ని ఏమి ఇబ్బంది పెడుతోంది?",
        "mr": "नमस्कार! मी Sushrut AI, तुमचा वैयक्तिक आरोग्य सहाय्यक. लक्षणे, औषधे आणि डॉक्टरांना कधी दाखवायचे हे समजून घेण्यासाठी मी मदत करू शकते. आज तुम्हाला काय त्रास होत आहे?",
        "gu": "નમસ્તે! હું Sushrut AI છું, તમારો વ્યક્તિગત આરોગ્ય સહાયક. લક્ષણો, દવાઓ અને ડૉક્ટરને ક્યારે બતાવવું તે સમજવામાં હું તમારી મદદ કરી શકું છું. આજે તમને શું તકલીફ છે?",
        "kn": "ನಮಸ್ಕಾರ! ನಾನು Sushrut AI, ನಿಮ್ಮ ವೈಯಕ್ತಿಕ ಆರೋಗ್ಯ ಸಹಾಯಕ. ಲಕ್ಷಣಗಳು, ಔಷಧಿಗಳು ಮತ್ತು ವೈದ್ಯರನ್ನು ಯಾವಾಗ ಕಾಣಬೇಕು ಎಂಬುದನ್ನು ಅರ್ಥಮಾಡಿಕೊಳ್ಳಲು ನಾನು ಸಹಾಯ ಮಾಡಬಲ್ಲೆ. ಇಂದು ನಿಮಗೆ ಏನು ತೊಂದರೆಯಾಗುತ್ತಿದೆ?",
        "ml": "നമസ്കാരം! ഞാൻ Sushrut AI, നിങ്ങളുടെ വ്യക്തിഗത ആരോഗ്യ സഹായി. ലക്ഷണങ്ങൾ, മരുന്നുകൾ, എപ്പോൾ ഡോക്ടറെ കാണണം എന്നിവ മനസ്സിലാക്കാൻ ഞാൻ സഹായിക്കാം. ഇന്ന് നിങ്ങളെ അലട്ടുന്നത് എന്താണ്?",
        "or": "ନମସ୍କାର! ମୁଁ Sushrut AI, ଆପଣଙ୍କ ବ୍ୟକ୍ତିଗତ ସ୍ୱାସ୍ଥ୍ୟ ସହାୟକ। ଲକ୍ଷଣ, ଔଷଧ ଏବଂ କେବେ ଡାକ୍ତର ଦେଖାଇବା ଦରକାର, ତାହା ବୁଝିବାରେ ମୁଁ ଆପଣଙ୍କୁ ସାହାଯ୍ୟ କରିପାରିବି। ଆଜି ଆପଣଙ୍କୁ କଣ ଅସୁବିଧା ହେଉଛି?",
        "pa": "ਸਤ ਸ੍ਰੀ ਅਕਾਲ! ਮੈਂ Sushrut AI ਹਾਂ, ਤੁਹਾਡਾ ਨਿੱਜੀ ਸਿਹਤ ਸਹਾਇਕ। ਲੱਛਣ, ਦਵਾਈਆਂ, ਅਤੇ ਡਾਕਟਰ ਨੂੰ ਕਦੋਂ ਦਿਖਾਉਣਾ ਹੈ — ਇਹ ਸਮਝਣ ਵਿੱਚ ਮੈਂ ਤੁਹਾਡੀ ਮਦਦ ਕਰ ਸਕਦੀ ਹਾਂ। ਅੱਜ ਤੁਹਾਨੂੰ ਕੀ ਤਕਲੀਫ਼ ਹੈ?",
        "as": "নমস্কাৰ! মই Sushrut AI, আপোনাৰ ব্যক্তিগত স্বাস্থ্য সহায়ক। লক্ষণ, ঔষধ, আৰু কেতিয়া চিকিৎসকক দেখুৱাব লাগে — এইবোৰ বুজাত মই আপোনাক সহায় কৰিব পাৰোঁ। আজি আপোনাৰ কি অসুবিধা হৈছে?",
        "ur": "السلام علیکم! میں Sushrut AI ہوں، آپ کی ذاتی صحت معاون۔ علامات، دوائیں، اور ڈاکٹر کو کب دکھانا ہے — یہ سمجھنے میں میں آپ کی مدد کر سکتی ہوں۔ آج آپ کو کیا تکلیف ہے؟",
    },
    "thanks_bye": {
        "en": "You're welcome. Take care! If you feel unwell, I'm here — and in an emergency call 108 or 112.",
        "hi": "आपका स्वागत है। अपना ध्यान रखें! तबीयत खराब लगे तो मैं यहाँ हूँ — आपात स्थिति में 108 या 112 पर कॉल करें।",
    },
    "about_app": {
        "en": "I'm SushrutAI, a health-information assistant — not a doctor. I can help you understand symptoms "
              "and when to see a doctor, read your prescription and lab reports, find cheaper generic medicines, "
              "remind you of doses, and prepare a summary for your doctor. I run on this device and keep your "
              "data private.",
        "hi": "मैं SushrutAI हूँ, एक स्वास्थ्य-जानकारी सहायक — डॉक्टर नहीं। मैं लक्षण समझने और डॉक्टर के पास कब जाना है "
              "यह बताने, आपका पर्चा और लैब रिपोर्ट पढ़ने, सस्ती जेनेरिक दवाएँ ढूँढने, दवा याद दिलाने और डॉक्टर के लिए "
              "सारांश बनाने में मदद कर सकता हूँ। मैं इसी डिवाइस पर चलता हूँ और आपका डेटा निजी रखता हूँ।",
    },
    "off_topic": {
        "en": "I can only help with health questions — symptoms, medicines, reports, food and fitness. "
              "What would you like to know about your health?",
        "hi": "मैं केवल स्वास्थ्य से जुड़े सवालों में मदद कर सकता हूँ — लक्षण, दवाएँ, रिपोर्ट, खान-पान और फिटनेस। "
              "आप अपनी सेहत के बारे में क्या जानना चाहेंगे?",
    },
}


def fixed_reply(intent: str, lang: str) -> str:
    msgs = FIXED[intent]
    return msgs.get(lang, msgs["en"])
