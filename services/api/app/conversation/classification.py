"""Clinical conversation classification and consultation-stage management.

Every finalized patient utterance and every SushrutAI reply gets three independent labels from controlled enums:

  * Conversation category — WHAT is being discussed (symptoms, history, tests, possible conditions …)
  * Consultation stage    — WHERE the consultation is (symptom collection, targeted follow-up, assessment …)
  * Response type         — WHAT KIND of turn it is (clarifying question, test explanation, emergency instruction …)

Design rules:
  * Deterministic and auditable: multilingual (English / Bengali / Hindi / code-switched) phrase rules plus the
    turn's clinical signals (safety assessment, extracted symptoms, the interview's pending question, the
    structured answer). The LLM never invents a label; every value is validated against the enums.
  * Context-aware: "আর কী কী পরীক্ষা করতে হবে?" in an ongoing dizziness consultation is a tests question, and
    "what should I eat?" during a diarrhoea consultation is guidance, not general nutrition education.
  * Stages are not a fixed pipeline: corrections and new symptoms move the consultation back; emergencies
    override everything.
  * This layer never diagnoses. It labels the conversation; clinical reasoning lives elsewhere.
"""
from __future__ import annotations

import re
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from enum import Enum
from typing import Any, Iterable

CLASSIFICATION_VERSION = "2026-11-28.1"


class Category(str, Enum):
    PATIENT_HISTORY = "PATIENT_HISTORY"                    # A. Patient Information & Medical History
    SYMPTOM_REPORTING = "SYMPTOM_REPORTING"                # B
    SYMPTOM_ANALYSIS = "SYMPTOM_ANALYSIS"                  # C
    CLINICAL_QUESTIONING = "CLINICAL_QUESTIONING"          # D
    INITIAL_ASSESSMENT = "INITIAL_ASSESSMENT"              # E
    POSSIBLE_CONDITIONS = "POSSIBLE_CONDITIONS"            # F
    FURTHER_QUESTIONING = "FURTHER_QUESTIONING"            # G
    MEDICAL_GUIDANCE = "MEDICAL_GUIDANCE"                  # H
    TESTS_INVESTIGATIONS = "TESTS_INVESTIGATIONS"          # I
    TREATMENT_MEDICATION = "TREATMENT_MEDICATION"          # J
    EMERGENCY_ASSESSMENT = "EMERGENCY_ASSESSMENT"          # K
    PATIENT_EDUCATION = "PATIENT_EDUCATION"                # L (the old "Health & Nutrition Guide" lives here)
    CONSULTATION_SUMMARY = "CONSULTATION_SUMMARY"          # M
    CORRECTION = "CORRECTION"                              # patient corrects earlier information
    CONVERSATION = "CONVERSATION"                          # greetings, thanks, about the app
    GENERAL_HEALTH_QUERY = "GENERAL_HEALTH_QUERY"          # uncertain health intent
    CLARIFICATION_REQUIRED = "CLARIFICATION_REQUIRED"      # cannot tell what the person means


class Stage(str, Enum):
    GREETING_AND_ONBOARDING = "GREETING_AND_ONBOARDING"
    CHIEF_COMPLAINT_IDENTIFICATION = "CHIEF_COMPLAINT_IDENTIFICATION"
    SYMPTOM_COLLECTION = "SYMPTOM_COLLECTION"
    SYMPTOM_CHARACTERIZATION = "SYMPTOM_CHARACTERIZATION"
    MEDICAL_HISTORY_COLLECTION = "MEDICAL_HISTORY_COLLECTION"
    INITIAL_SYMPTOM_ANALYSIS = "INITIAL_SYMPTOM_ANALYSIS"
    INITIAL_CLINICAL_ASSESSMENT = "INITIAL_CLINICAL_ASSESSMENT"
    TARGETED_FOLLOW_UP = "TARGETED_FOLLOW_UP"
    DIFFERENTIAL_ASSESSMENT = "DIFFERENTIAL_ASSESSMENT"
    INVESTIGATION_PLANNING = "INVESTIGATION_PLANNING"
    GUIDANCE_AND_RECOMMENDATIONS = "GUIDANCE_AND_RECOMMENDATIONS"
    ASSESSMENT_REVIEW = "ASSESSMENT_REVIEW"
    CONSULTATION_SUMMARY = "CONSULTATION_SUMMARY"
    FOLLOW_UP_AND_MONITORING = "FOLLOW_UP_AND_MONITORING"
    EMERGENCY_ESCALATION = "EMERGENCY_ESCALATION"
    CONSULTATION_COMPLETED = "CONSULTATION_COMPLETED"


class ResponseType(str, Enum):
    # SushrutAI replies
    GREETING = "GREETING"
    ACKNOWLEDGEMENT = "ACKNOWLEDGEMENT"
    SYMPTOM_SUMMARY = "SYMPTOM_SUMMARY"
    CLARIFYING_QUESTION = "CLARIFYING_QUESTION"
    FOLLOW_UP_QUESTION = "FOLLOW_UP_QUESTION"
    CLINICAL_EXPLANATION = "CLINICAL_EXPLANATION"
    PRELIMINARY_ASSESSMENT = "PRELIMINARY_ASSESSMENT"
    POSSIBLE_CONDITION_EXPLANATION = "POSSIBLE_CONDITION_EXPLANATION"
    RISK_WARNING = "RISK_WARNING"
    MEDICAL_RECOMMENDATION = "MEDICAL_RECOMMENDATION"
    TEST_EXPLANATION = "TEST_EXPLANATION"
    MEDICATION_EXPLANATION = "MEDICATION_EXPLANATION"
    PATIENT_EDUCATION = "PATIENT_EDUCATION"
    CONSULTATION_SUMMARY = "CONSULTATION_SUMMARY"
    EMERGENCY_INSTRUCTION = "EMERGENCY_INSTRUCTION"
    # Patient utterances
    PATIENT_SYMPTOM_REPORT = "PATIENT_SYMPTOM_REPORT"
    ADDITIONAL_SYMPTOM_INFORMATION = "ADDITIONAL_SYMPTOM_INFORMATION"
    PATIENT_HISTORY_STATEMENT = "PATIENT_HISTORY_STATEMENT"
    PATIENT_QUESTION = "PATIENT_QUESTION"
    PATIENT_CORRECTION = "PATIENT_CORRECTION"
    PATIENT_GREETING = "PATIENT_GREETING"


class SafetyLevel(str, Enum):
    ROUTINE = "ROUTINE"
    PRIORITY = "PRIORITY"      # see a doctor within 24–48 h
    URGENT = "URGENT"          # same-day / mental-health urgent
    EMERGENCY = "EMERGENCY"


CATEGORY_LABELS: dict[str, dict[str, str]] = {
    "PATIENT_HISTORY": {"en": "Medical History", "bn": "চিকিৎসার ইতিহাস", "hi": "चिकित्सा इतिहास"},
    "SYMPTOM_REPORTING": {"en": "Symptom Reporting", "bn": "উপসর্গের বিবরণ", "hi": "लक्षणों का विवरण"},
    "SYMPTOM_ANALYSIS": {"en": "Symptom Analysis", "bn": "উপসর্গ বিশ্লেষণ", "hi": "लक्षण विश्लेषण"},
    "CLINICAL_QUESTIONING": {"en": "Clinical Questioning", "bn": "ক্লিনিক্যাল প্রশ্ন", "hi": "नैदानिक प्रश्न"},
    "INITIAL_ASSESSMENT": {"en": "Initial Clinical Assessment", "bn": "প্রাথমিক মূল্যায়ন", "hi": "प्रारंभिक आकलन"},
    "POSSIBLE_CONDITIONS": {"en": "Possible Conditions", "bn": "সম্ভাব্য কারণ", "hi": "संभावित कारण"},
    "FURTHER_QUESTIONING": {"en": "Further Clinical Questioning", "bn": "আরও প্রশ্ন", "hi": "अतिरिक्त प्रश्न"},
    "MEDICAL_GUIDANCE": {"en": "Medical Guidance", "bn": "চিকিৎসা পরামর্শ", "hi": "चिकित्सा मार्गदर्शन"},
    "TESTS_INVESTIGATIONS": {"en": "Medical Tests & Investigations", "bn": "পরীক্ষা ও তদন্ত", "hi": "जांच और परीक्षण"},
    "TREATMENT_MEDICATION": {"en": "Treatment & Medication", "bn": "চিকিৎসা ও ওষুধ", "hi": "उपचार और दवा"},
    "EMERGENCY_ASSESSMENT": {"en": "Emergency Assessment", "bn": "জরুরি মূল্যায়ন", "hi": "आपातकालीन आकलन"},
    "PATIENT_EDUCATION": {"en": "Patient Education", "bn": "স্বাস্থ্য শিক্ষা", "hi": "स्वास्थ्य जानकारी"},
    "CONSULTATION_SUMMARY": {"en": "Consultation Summary", "bn": "পরামর্শের সারাংশ", "hi": "परामर्श सारांश"},
    "CORRECTION": {"en": "Correction / Clarification", "bn": "সংশোধন", "hi": "सुधार"},
    "CONVERSATION": {"en": "Conversation", "bn": "কথোপকথন", "hi": "बातचीत"},
    "GENERAL_HEALTH_QUERY": {"en": "General Health Query", "bn": "সাধারণ স্বাস্থ্য প্রশ্ন", "hi": "सामान्य स्वास्थ्य प्रश्न"},
    "CLARIFICATION_REQUIRED": {"en": "Clarification Required", "bn": "আরও স্পষ্টতা দরকার", "hi": "स्पष्टता चाहिए"},
}

STAGE_LABELS: dict[str, dict[str, str]] = {
    "GREETING_AND_ONBOARDING": {"en": "Greeting", "bn": "শুরু", "hi": "शुरुआत"},
    "CHIEF_COMPLAINT_IDENTIFICATION": {"en": "Main Complaint", "bn": "প্রধান সমস্যা", "hi": "मुख्य समस्या"},
    "SYMPTOM_COLLECTION": {"en": "Symptom Collection", "bn": "উপসর্গ সংগ্রহ", "hi": "लक्षण संग्रह"},
    "SYMPTOM_CHARACTERIZATION": {"en": "Symptom Details", "bn": "উপসর্গের বিস্তারিত", "hi": "लक्षणों का विवरण"},
    "MEDICAL_HISTORY_COLLECTION": {"en": "Medical History", "bn": "চিকিৎসার ইতিহাস", "hi": "चिकित्सा इतिहास"},
    "INITIAL_SYMPTOM_ANALYSIS": {"en": "Symptom Analysis", "bn": "উপসর্গ বিশ্লেষণ", "hi": "लक्षण विश्लेषण"},
    "INITIAL_CLINICAL_ASSESSMENT": {"en": "Initial Assessment", "bn": "প্রাথমিক মূল্যায়ন", "hi": "प्रारंभिक आकलन"},
    "TARGETED_FOLLOW_UP": {"en": "Targeted Follow-up", "bn": "নির্দিষ্ট প্রশ্ন", "hi": "लक्षित प्रश्न"},
    "DIFFERENTIAL_ASSESSMENT": {"en": "Possible Causes", "bn": "সম্ভাব্য কারণ বিচার", "hi": "संभावित कारण"},
    "INVESTIGATION_PLANNING": {"en": "Tests Planning", "bn": "পরীক্ষার পরিকল্পনা", "hi": "जांच योजना"},
    "GUIDANCE_AND_RECOMMENDATIONS": {"en": "Guidance", "bn": "পরামর্শ", "hi": "सलाह"},
    "ASSESSMENT_REVIEW": {"en": "Assessment Review", "bn": "মূল্যায়ন পুনর্বিবেচনা", "hi": "आकलन समीक्षा"},
    "CONSULTATION_SUMMARY": {"en": "Summary", "bn": "সারাংশ", "hi": "सारांश"},
    "FOLLOW_UP_AND_MONITORING": {"en": "Follow-up & Monitoring", "bn": "পর্যবেক্ষণ", "hi": "निगरानी"},
    "EMERGENCY_ESCALATION": {"en": "Emergency", "bn": "জরুরি অবস্থা", "hi": "आपातकाल"},
    "CONSULTATION_COMPLETED": {"en": "Completed", "bn": "সম্পন্ন", "hi": "पूर्ण"},
}

RESPONSE_TYPE_LABELS: dict[str, str] = {
    "GREETING": "Greeting", "ACKNOWLEDGEMENT": "Acknowledgement", "SYMPTOM_SUMMARY": "Symptom Summary",
    "CLARIFYING_QUESTION": "Clarifying Question", "FOLLOW_UP_QUESTION": "Follow-up Question",
    "CLINICAL_EXPLANATION": "Clinical Explanation", "PRELIMINARY_ASSESSMENT": "Preliminary Assessment",
    "POSSIBLE_CONDITION_EXPLANATION": "Possible Condition Explanation", "RISK_WARNING": "Risk Warning",
    "MEDICAL_RECOMMENDATION": "Recommendation", "TEST_EXPLANATION": "Test Explanation",
    "MEDICATION_EXPLANATION": "Medication Explanation", "PATIENT_EDUCATION": "Patient Education",
    "CONSULTATION_SUMMARY": "Consultation Summary", "EMERGENCY_INSTRUCTION": "Emergency Instruction",
    "PATIENT_SYMPTOM_REPORT": "Symptom Report", "ADDITIONAL_SYMPTOM_INFORMATION": "Additional Symptom Information",
    "PATIENT_HISTORY_STATEMENT": "History Statement", "PATIENT_QUESTION": "Patient Question",
    "PATIENT_CORRECTION": "Correction", "PATIENT_GREETING": "Greeting",
}

# Typical order used only to DRAW progress; the engine itself moves freely between stages.
STAGE_ORDER: tuple[str, ...] = tuple(s.value for s in Stage)


# ----------------------------------------------------------------------------------------------- phrase rules
def _rx(*parts: str) -> re.Pattern:
    return re.compile("|".join(parts), re.IGNORECASE)


_EMERGENCY_RX = _rx(
    r"chest pain", r"crushing chest", r"can'?t breathe", r"cannot breathe", r"unable to breathe", r"difficulty breathing",
    r"unconscious", r"fainted", r"seizure", r"convulsion", r"face droop", r"slurred speech", r"severe bleeding",
    r"anaphyla", r"throat (?:is )?(?:closing|swelling)", r"suicid", r"kill myself",
    r"বুক ব্যথা", r"বুকে ব্যথা", r"শ্বাস নিতে (?:কষ্ট|পারছি না)", r"অজ্ঞান", r"খিঁচুনি", r"প্রচুর রক্ত",
    r"सीने में दर्द", r"सांस (?:नहीं|लेने में (?:बहुत )?(?:तकलीफ|दिक्कत))", r"बेहोश", r"दौरा पड़",
)
_CORRECTION_RX = _rx(
    r"\b(?:i was wrong|that'?s wrong|not correct|i meant|correction|i made a mistake|let me correct)\b",
    r"^\s*(?:no,? no|no no)\b", r"\bactually\b.*\b(?:not|instead)\b",
    r"ভুল বলেছি", r"ভুল বললাম", r"না না", r"আসলে .*নয়", r"ঠিক বলিনি", r"আগের কথাটা",
    r"गलत बोला", r"गलत कहा", r"नहीं नहीं", r"असल में .*नहीं",
)
_SUMMARY_RX = _rx(
    r"\bsummar", r"\bso far\b", r"what (?:have|did) you (?:found|find|understood|understand)", r"recap",
    r"এখন পর্যন্ত", r"সারাংশ", r"কী কী সমস্যা পাওয়া", r"অব তক", r"अब तक", r"सारांश",
)
_TEST_RX = _rx(
    r"\btests?\b", r"\binvestigation", r"\bx-?ray\b", r"\bscan\b", r"\bmri\b", r"\bct\b", r"\becg\b", r"\bblood test",
    r"\breport\b", r"\bcheck my (?:bp|sugar)", r"পরীক্ষা", r"টেস্ট", r"রিপোর্ট", r"জাঁচ", r"जांच", r"जाँच", r"टेस्ट", r"रिपोर्ट",
)
_MEDICATION_RX = _rx(
    r"\bmedicines?\b", r"\bmedication", r"\btablets?\b", r"\bpills?\b", r"\bdose\b", r"\bdosage\b", r"side[- ]effect",
    r"\bsyrup\b", r"\binjection\b", r"\binsulin\b", r"\bparacetamol\b", r"\bmetformin\b", r"\btreatment\b",
    r"ওষুধ", r"ঔষধ", r"ট্যাবলেট", r"চিকিৎসা", r"दवा", r"दवाई", r"गोली", r"इलाज",
)
_CAUSE_RX = _rx(
    r"\bcause", r"\bwhy (?:am i|do i|is my|does my)", r"could (?:it|this) be", r"is (?:it|this) (?:because|due|a sign|from)",
    r"\bwhat (?:is|could) (?:wrong|happening)", r"\bdiagnos", r"what disease",
    r"কারণ", r"কী হতে পারে", r"কি হতে পারে", r"হতে পারে\?", r"কেন হচ্ছে", r"কী রোগ", r"কি রোগ",
    r"वजह", r"कारण", r"क्या हो सकता", r"कौन सी बीमारी", r"क्यों हो रहा",
)
_GUIDANCE_RX = _rx(
    r"what should i do", r"what do i do", r"should i (?:go|see|visit|take|rest|worry)", r"which doctor", r"when should i",
    r"do i need (?:a|to see) (?:doctor|hospital)", r"\bhospital\b", r"how (?:can|do) i (?:treat|manage|feel better)",
    r"কী করা উচিত", r"কি করা উচিত", r"কী করব", r"কি করব", r"হাসপাতালে", r"কোন ডাক্তার", r"ডাক্তার দেখাতে",
    r"क्या करूं", r"क्या करना चाहिए", r"अस्पताल", r"कौन से डॉक्टर", r"डॉक्टर को दिखा",
)
_MORE_INFO_RX = _rx(
    r"what (?:else|more) (?:do you need|should i tell|to know)", r"anything else you need",
    r"আর কী কী জানতে", r"আর কি জানতে", r"আর কী বলব", r"और क्या जानना", r"और क्या बताऊं",
)
_EDUCATION_RX = _rx(
    r"what (?:is|are) ", r"what happens (?:when|if)", r"how does", r"tell me about", r"is it healthy", r"benefits of",
    r"\bdiet\b", r"\bnutrition", r"\bprotein\b", r"\bvitamin", r"\bexercise\b", r"\bcalorie", r"\bhealthy\b",
    r"কী হয়", r"কি হয়", r"কাকে বলে", r"কী খাওয়া", r"পুষ্টি", r"ব্যায়াম", r"ভিটামিন",
    r"क्या होता है", r"किसे कहते", r"पोषण", r"व्यायाम", r"विटामिन", r"क्या खाना",
)
# Phrases a reply uses when it explains a possible cause (without asserting a diagnosis)
_EXPLAINS_CAUSE_RX = _rx(
    r"can be (?:related|linked|due) to", r"may be (?:related|linked|due) to", r"could be (?:related|linked|due|a sign)",
    r"points? toward", r"often (?:matches|points|comes from)", r"can (?:often )?match", r"suggests? (?:a|an|possible)",
    r"possible causes?", r"one possibility",
    r"হতে পারে", r"সম্পর্কিত হতে", r"কারণ হতে", r"संबंधित हो सकता", r"हो सकता है", r"कारण हो सकता",
)
_FIRST_PERSON_RX = _rx(r"\b(?:i|i'm|i've|my|me|mine)\b", r"আমার", r"আমি", r"আমাকে", r"मेरा", r"मेरी", r"मुझे", r"मैं")
_HISTORY_RX = _rx(
    r"\bi (?:have|had) (?:diabetes|sugar|bp|high blood pressure|hypertension|asthma|thyroid|heart disease|kidney disease|tb)\b",
    r"\b(?:diabetic|hypertensive|asthmatic)\b", r"\bi (?:take|am taking|am on|use) ", r"\ballergic\b", r"\ballergy\b",
    r"\bi (?:smoke|drink alcohol|chew tobacco)", r"\bfamily history\b", r"\b(?:my|our) (?:father|mother) (?:has|had)\b",
    r"\boperation\b", r"\bsurgery\b", r"\bhospitali[sz]ed\b", r"\bpregnan",
    r"আমার (?:ডায়াবেটিস|সুগার|প্রেসার|হাঁপানি|থাইরয়েড)", r"ডায়াবেটিস আছে", r"প্রেসার আছে", r"অ্যালার্জি", r"ধূমপান",
    r"অপারেশন", r"নিয়মিত .*খাই",
    r"मुझे (?:शुगर|डायबिटीज|बीपी|अस्थमा|थायराइड)", r"शुगर है", r"बीपी है", r"एलर्जी", r"धूम्रपान", r"ऑपरेशन",
)
_SYMPTOM_RX = _rx(
    r"\b(?:pain|ache|aching|fever|cough|cold|vomit|nausea|dizz|giddy|headache|weak|tired|fatigue|rash|itch|swell|"
    r"breathless|wheez|diarrh|loose motion|constipat|bleed|burning|numb|tingl|palpitat|spinning|sore|cramp|"
    r"discomfort|tightness|heaviness|blurr|faint)",
    r"ব্যথা", r"জ্বর", r"কাশি", r"বমি", r"মাথা ঘুর", r"মাথা ঘোর", r"দুর্বল", r"চুলকানি", r"ফোলা", r"শ্বাসকষ্ট", r"পাতলা পায়খানা",
    r"জ্বালা", r"ঝিঁঝিঁ", r"অবশ", r"ধড়ফড়", r"চোখে অন্ধকার", r"অন্ধকার দেখি",
    r"दर्द", r"बुखार", r"खांसी", r"उल्टी", r"चक्कर", r"कमजोरी", r"खुजली", r"सूजन", r"दस्त", r"जलन", r"झुनझुनी", r"सुन्न",
)
_CHARACTERIZATION_RX = _rx(
    r"\b\d+\s*(?:day|week|month|year|hour)s?\b", r"\b(?:since|for) (?:a|one|two|three|few|several)\b", r"\b(?:morning|night|evening)\b",
    r"\bwhen i (?:stand|walk|eat|lie|sleep|climb)", r"\b(?:mild|moderate|severe|sharp|dull|throbbing|constant|comes and goes)\b",
    r"দিন ধরে", r"সপ্তাহ", r"মাস ধরে", r"সকালে", r"রাতে", r"দাঁড়ালে", r"হাঁটলে", r"খাওয়ার পর", r"মাঝে মাঝে", r"সারাক্ষণ", r"বেশি হয়",
    r"दिन से", r"हफ़्ते", r"महीने", r"सुबह", r"रात को", r"खड़े होने", r"चलने पर", r"खाने के बाद", r"कभी कभी",
)
_GREETING_RX = _rx(
    r"^\s*(?:hi|hello|hey|namaste|namaskar|good (?:morning|evening|afternoon))\b[\s!.,]*$",
    r"^\s*(?:হ্যালো|নমস্কার|নমস্তে)[\s!.,]*$", r"^\s*(?:नमस्ते|नमस्कार|हैलो)[\s!.,]*$",
)
_THANKS_RX = _rx(r"^\s*(?:thanks|thank you|ok thanks|bye|goodbye)\b", r"ধন্যবাদ", r"धन्यवाद", r"শুভ রাত্রি")
_QUESTION_RX = _rx(
    r"\?\s*$", r"^\s*(?:what|why|how|when|which|should|can|could|is|are|do|does|will)\b",
    r"\bকী\b", r"\bকি\b", r"কেন", r"কীভাবে", r"কোন", r"উচিত", r"\bক্যা\b", r"क्या", r"क्यों", r"कैसे", r"कौन", r"चाहिए",
)
_SHORT_ANSWER_RX = _rx(
    r"^\s*(?:yes|no|yeah|nope|not really|sometimes|a little|maybe|i don'?t know)\b",
    r"^\s*(?:হ্যাঁ|না|হুঁ|মাঝে মাঝে|জানি না)", r"^\s*(?:हाँ|हां|नहीं|कभी कभी|पता नहीं)",
)

_HISTORY_DIMENSIONS = {"pmh", "meds", "family", "lifestyle", "profile_gap", "subject_gap"}
_CHARACTERIZATION_DIMENSIONS = {"onset", "duration", "frequency", "location", "character", "severity", "progression"}
_EDUCATION_KINDS = {"general_health", "nutrition"}
_CONVERSATION_KINDS = {"greeting", "thanks_bye", "about_app", "off_topic"}


# ---------------------------------------------------------------------------------------------- data classes
@dataclass
class TurnContext:
    """What the classifier knows about the consultation so far."""
    previous_stage: str | None = None
    previous_categories: list[str] = field(default_factory=list)   # most recent last
    has_active_complaint: bool = False         # any symptom already reported in this consultation
    assessment_given: bool = False             # an assessment / possible-conditions answer was already given
    last_ai_question: str | None = None        # the question SushrutAI asked last (patient may be answering it)
    last_ai_question_dimension: str | None = None
    known_symptoms: list[str] = field(default_factory=list)


@dataclass
class Classification:
    speaker: str
    primary_category: str
    secondary_categories: list[str]
    consultation_stage: str
    response_type: str
    related_symptoms: list[str] = field(default_factory=list)
    clinical_context_reference: list[str] = field(default_factory=list)
    safety_level: str = SafetyLevel.ROUTINE.value
    confidence: str = "medium"                 # high | medium | low — rule strength, never clinical certainty
    requires_clarification: bool = False
    question_dimension: str | None = None      # for an AI question: onset / duration / pmh / associated …
    reasons: list[str] = field(default_factory=list)
    classification_version: str = CLASSIFICATION_VERSION
    classification_timestamp: str = field(default_factory=lambda: datetime.now(timezone.utc).isoformat(timespec="seconds"))

    def as_dict(self, lang: str = "en") -> dict[str, Any]:
        d = asdict(self)
        lk = lang if lang in ("en", "bn", "hi") else "en"
        d["labels"] = {
            "primary_category": CATEGORY_LABELS[self.primary_category][lk],
            "secondary_categories": [CATEGORY_LABELS[c][lk] for c in self.secondary_categories],
            "consultation_stage": STAGE_LABELS[self.consultation_stage][lk],
            "response_type": RESPONSE_TYPE_LABELS[self.response_type],
        }
        return d


def _validate(c: Classification) -> Classification:
    """Every value must come from the controlled enums; anything else becomes CLARIFICATION_REQUIRED."""
    cats = {e.value for e in Category}
    if c.primary_category not in cats:
        c.primary_category = Category.CLARIFICATION_REQUIRED.value
        c.requires_clarification = True
    c.secondary_categories = list(dict.fromkeys(s for s in c.secondary_categories if s in cats and s != c.primary_category))[:3]
    if c.consultation_stage not in {e.value for e in Stage}:
        c.consultation_stage = Stage.SYMPTOM_COLLECTION.value
    if c.response_type not in {e.value for e in ResponseType}:
        c.response_type = ResponseType.CLINICAL_EXPLANATION.value
    if c.safety_level not in {e.value for e in SafetyLevel}:
        c.safety_level = SafetyLevel.ROUTINE.value
    if c.confidence not in ("high", "medium", "low"):
        c.confidence = "medium"
    return c


def _safety_level(*, emergency: bool, severity: str | None = None, urgency: str | None = None) -> str:
    if emergency:
        return SafetyLevel.EMERGENCY.value
    if severity in ("urgent", "mental_health") or urgency == "emergency":
        return SafetyLevel.URGENT.value
    if urgency in ("priority", "see_doctor_24h"):
        return SafetyLevel.PRIORITY.value
    return SafetyLevel.ROUTINE.value


# ------------------------------------------------------------------------------------------ patient utterance
def classify_patient_utterance(
    text: str,
    ctx: TurnContext | None = None,
    *,
    emergency: bool = False,
    safety_severity: str | None = None,
    symptoms: Iterable[str] = (),
    symptom_ids: Iterable[str] = (),
) -> Classification:
    """Classify a finalized patient utterance by intent, in the context of the consultation so far."""
    ctx = ctx or TurnContext()
    t = (text or "").strip()
    low = t.lower()
    syms = [s for s in symptoms if s]
    is_q = bool(_QUESTION_RX.search(t))
    hits: list[str] = []
    reasons: list[str] = []

    has_symptom = bool(syms) or bool(_SYMPTOM_RX.search(low))
    if emergency or (_EMERGENCY_RX.search(low) and not is_q):
        hits.append(Category.EMERGENCY_ASSESSMENT.value)
        reasons.append("emergency warning sign")
    if _CORRECTION_RX.search(t):
        hits.append(Category.CORRECTION.value)
        reasons.append("patient corrects earlier information")
    if _SUMMARY_RX.search(t) and is_q:
        hits.append(Category.CONSULTATION_SUMMARY.value)
        reasons.append("asks for a summary")
    if is_q:
        if _TEST_RX.search(t):
            hits.append(Category.TESTS_INVESTIGATIONS.value); reasons.append("asks about tests")
        if _MEDICATION_RX.search(t):
            hits.append(Category.TREATMENT_MEDICATION.value); reasons.append("asks about medicine / treatment")
        if _CAUSE_RX.search(t):
            hits.append(Category.POSSIBLE_CONDITIONS.value); reasons.append("asks what could explain it")
        if _GUIDANCE_RX.search(t):
            hits.append(Category.MEDICAL_GUIDANCE.value); reasons.append("asks what to do next")
            if re.search(r"hospital|হাসপাতাল|अस्पताल|emergency|জরুরি", low):
                hits.append(Category.EMERGENCY_ASSESSMENT.value); reasons.append("asks whether urgent care is needed")
        if _MORE_INFO_RX.search(t):
            hits.append(Category.CLINICAL_QUESTIONING.value); reasons.append("asks what else is needed")
        if _EDUCATION_RX.search(t) and not any(h in hits for h in (
                Category.TESTS_INVESTIGATIONS.value, Category.TREATMENT_MEDICATION.value, Category.MEDICAL_GUIDANCE.value)):
            # General education only when not about the patient's own ongoing problem
            personal = bool(_FIRST_PERSON_RX.search(t)) and ctx.has_active_complaint
            if not personal and not _CAUSE_RX.search(t):
                hits.append(Category.PATIENT_EDUCATION.value); reasons.append("general health question")
            elif ctx.has_active_complaint:
                hits.append(Category.MEDICAL_GUIDANCE.value); reasons.append("lifestyle question about the ongoing problem")
    if _HISTORY_RX.search(t):
        hits.append(Category.PATIENT_HISTORY.value); reasons.append("medical history / medicines / habits")
    if has_symptom and not (is_q and not syms and Category.PATIENT_EDUCATION.value in hits):
        if ctx.assessment_given:
            # Post-conclusion dampening: only re-trigger SYMPTOM_REPORTING if the prompt scores heavily
            known_low = {k.lower() for k in ctx.known_symptoms}
            new_syms = [s for s in syms if s.lower() not in known_low]
            heavy_retrigger = len(new_syms) >= 2 or bool(re.search(r"(?i)\b(?:new symptom|another problem|also started|now i have)\b", t))
            if heavy_retrigger:
                hits.append(Category.SYMPTOM_REPORTING.value); reasons.append("heavy new symptom signal after conclusion")
            elif is_q:
                hits.append(Category.MEDICAL_GUIDANCE.value); reasons.append("post-conclusion follow-up question")
        else:
            hits.append(Category.SYMPTOM_REPORTING.value); reasons.append("describes a symptom")
    answering = bool(ctx.last_ai_question) and not is_q
    if not hits and not is_q and ctx.has_active_complaint and _CHARACTERIZATION_RX.search(t):
        # "mostly in the morning when I stand up" — more detail about the complaint already reported
        hits.append(Category.SYMPTOM_REPORTING.value)
        reasons.append("adds timing / trigger detail to the current complaint")
    if answering and not hits and (_SHORT_ANSWER_RX.search(t) or _CHARACTERIZATION_RX.search(t) or len(t.split()) <= 12):
        dim = ctx.last_ai_question_dimension or ""
        hits.append(Category.PATIENT_HISTORY.value if dim in _HISTORY_DIMENSIONS else Category.SYMPTOM_REPORTING.value)
        reasons.append("answers the doctor's question")
    if not hits and (_GREETING_RX.search(t) or _THANKS_RX.search(t)):
        hits.append(Category.CONVERSATION.value); reasons.append("greeting / closing")
    if not hits:
        if is_q and ctx.has_active_complaint:
            hits.append(Category.MEDICAL_GUIDANCE.value); reasons.append("question within an ongoing consultation")
        elif is_q:
            hits.append(Category.GENERAL_HEALTH_QUERY.value); reasons.append("unclear health question")
        else:
            hits.append(Category.CLARIFICATION_REQUIRED.value); reasons.append("intent unclear")

    # Primary: safety first, then corrections and explicit asks, then reports
    order = [
        Category.EMERGENCY_ASSESSMENT, Category.CORRECTION, Category.CONSULTATION_SUMMARY, Category.TESTS_INVESTIGATIONS,
        Category.TREATMENT_MEDICATION, Category.POSSIBLE_CONDITIONS, Category.MEDICAL_GUIDANCE,
        Category.CLINICAL_QUESTIONING, Category.SYMPTOM_REPORTING, Category.PATIENT_HISTORY, Category.PATIENT_EDUCATION,
        Category.CONVERSATION, Category.GENERAL_HEALTH_QUERY, Category.CLARIFICATION_REQUIRED,
    ]
    hit_set = list(dict.fromkeys(hits))
    if Category.EMERGENCY_ASSESSMENT.value in hit_set and not (emergency or _EMERGENCY_RX.search(low)):
        # "Should I go to hospital?" — guidance first, safety check as secondary
        primary = Category.MEDICAL_GUIDANCE.value
    elif (Category.SYMPTOM_REPORTING.value in hit_set and not is_q
          and any(h in hit_set for h in (Category.TESTS_INVESTIGATIONS.value, Category.TREATMENT_MEDICATION.value))):
        primary = Category.SYMPTOM_REPORTING.value  # statement that mentions a medicine/test in passing
    else:
        primary = next(c.value for c in order if c.value in hit_set)
    secondary = [h for h in hit_set if h != primary]

    # Stage
    prev = ctx.previous_stage
    if primary == Category.EMERGENCY_ASSESSMENT.value:
        stage = Stage.EMERGENCY_ESCALATION
    elif primary == Category.CORRECTION.value:
        stage = Stage.ASSESSMENT_REVIEW
    elif primary == Category.CONSULTATION_SUMMARY.value:
        stage = Stage.CONSULTATION_SUMMARY
    elif primary == Category.TESTS_INVESTIGATIONS.value:
        stage = Stage.INVESTIGATION_PLANNING
    elif primary == Category.POSSIBLE_CONDITIONS.value:
        stage = Stage.DIFFERENTIAL_ASSESSMENT
    elif primary in (Category.MEDICAL_GUIDANCE.value, Category.TREATMENT_MEDICATION.value):
        stage = Stage.GUIDANCE_AND_RECOMMENDATIONS
    elif primary == Category.CLINICAL_QUESTIONING.value:
        stage = Stage.TARGETED_FOLLOW_UP
    elif primary == Category.PATIENT_HISTORY.value:
        stage = Stage.MEDICAL_HISTORY_COLLECTION
    elif primary == Category.SYMPTOM_REPORTING.value:
        new_symptom = bool(syms) and any(s.lower() not in {k.lower() for k in ctx.known_symptoms} for s in syms)
        if not ctx.has_active_complaint:
            stage = Stage.SYMPTOM_COLLECTION
        elif new_symptom and ctx.assessment_given:
            stage = Stage.SYMPTOM_COLLECTION        # a new symptom after an assessment reopens collection
        elif answering and prev in (Stage.TARGETED_FOLLOW_UP.value, Stage.SYMPTOM_CHARACTERIZATION.value,
                                     Stage.MEDICAL_HISTORY_COLLECTION.value):
            stage = Stage(prev)
        elif _CHARACTERIZATION_RX.search(t) or answering:
            stage = Stage.SYMPTOM_CHARACTERIZATION
        else:
            stage = Stage.SYMPTOM_COLLECTION
    elif primary == Category.CONVERSATION.value:
        stage = (Stage.CONSULTATION_COMPLETED if _THANKS_RX.search(t) and ctx.has_active_complaint
                 else Stage.GREETING_AND_ONBOARDING if not ctx.has_active_complaint else Stage(prev or Stage.GREETING_AND_ONBOARDING.value))
    else:  # education, general or unclear: a side question does not move the consultation
        stage = Stage(prev) if prev else Stage.GREETING_AND_ONBOARDING

    if primary == Category.CORRECTION.value:
        rtype = ResponseType.PATIENT_CORRECTION
    elif primary == Category.CONVERSATION.value:
        rtype = ResponseType.PATIENT_GREETING
    elif is_q:
        rtype = ResponseType.PATIENT_QUESTION
    elif primary == Category.PATIENT_HISTORY.value:
        rtype = ResponseType.PATIENT_HISTORY_STATEMENT
    elif ctx.has_active_complaint or answering:
        rtype = ResponseType.ADDITIONAL_SYMPTOM_INFORMATION
    else:
        rtype = ResponseType.PATIENT_SYMPTOM_REPORT

    strong = primary not in (Category.GENERAL_HEALTH_QUERY.value, Category.CLARIFICATION_REQUIRED.value)
    return _validate(Classification(
        speaker="patient",
        primary_category=primary,
        secondary_categories=secondary,
        consultation_stage=stage.value,
        response_type=rtype.value,
        related_symptoms=syms[:6],
        clinical_context_reference=[s for s in symptom_ids if s][:6],
        safety_level=_safety_level(emergency=primary == Category.EMERGENCY_ASSESSMENT.value and bool(emergency or _EMERGENCY_RX.search(low)),
                                   severity=safety_severity),
        confidence="high" if strong and len(reasons) <= 2 else ("medium" if strong else "low"),
        requires_clarification=primary == Category.CLARIFICATION_REQUIRED.value,
        reasons=reasons[:4],
    ))


# ------------------------------------------------------------------------------------------------ AI reply
def classify_assistant_reply(
    reply: str,
    *,
    patient: Classification | None = None,
    kind: str | None = None,
    structured: dict | None = None,
    red_flag: bool = False,
    followup: dict | None = None,
    routing: dict | None = None,
    investigations: list | None = None,
    ctx: TurnContext | None = None,
) -> Classification:
    """Classify SushrutAI's reply from what it actually contains, in the context of the patient's intent."""
    ctx = ctx or TurnContext()
    s = structured if isinstance(structured, dict) else {}
    k = (kind or s.get("kind") or "").strip()
    text = (reply or "").strip()
    conds = [c for c in (s.get("possible_conditions") or []) if isinstance(c, dict)]
    names = [str(c.get("name_en") or c.get("name") or "") for c in conds]
    mentions_condition = (any(n and n.lower()[:12] in text.lower() for n in names)
                          or bool(_EXPLAINS_CAUSE_RX.search(text)) or bool(_CAUSE_RX.search(text)))
    has_tests = bool(investigations) or bool(s.get("suggested_tests"))
    asks = text.rstrip().endswith(("?", "？", "؟")) or bool(followup)
    p_cat = patient.primary_category if patient else None
    related = list(patient.related_symptoms) if patient else []
    urgency = (routing or {}).get("urgency")
    secondary: list[str] = []
    reasons: list[str] = []

    if red_flag or (routing or {}).get("qualification_tier") == "emergency" or k == "emergency":
        cat, stage, rtype = Category.EMERGENCY_ASSESSMENT, Stage.EMERGENCY_ESCALATION, ResponseType.EMERGENCY_INSTRUCTION
        reasons.append("emergency instructions")
    elif k in _CONVERSATION_KINDS:
        closing = k == "thanks_bye"
        cat = Category.CONVERSATION
        stage = (Stage.CONSULTATION_COMPLETED if closing and ctx.has_active_complaint
                 else Stage(ctx.previous_stage) if ctx.previous_stage and ctx.has_active_complaint
                 else Stage.GREETING_AND_ONBOARDING)
        rtype = ResponseType.GREETING if not closing else ResponseType.ACKNOWLEDGEMENT
    elif k == "clarify":
        cat, stage, rtype = Category.CLINICAL_QUESTIONING, Stage.CHIEF_COMPLAINT_IDENTIFICATION, ResponseType.CLARIFYING_QUESTION
    elif k == "medicine" or p_cat == Category.TREATMENT_MEDICATION.value:
        cat, stage, rtype = Category.TREATMENT_MEDICATION, Stage.GUIDANCE_AND_RECOMMENDATIONS, ResponseType.MEDICATION_EXPLANATION
    elif k == "lab_report" or p_cat == Category.TESTS_INVESTIGATIONS.value:
        cat, stage, rtype = Category.TESTS_INVESTIGATIONS, Stage.INVESTIGATION_PLANNING, ResponseType.TEST_EXPLANATION
    elif p_cat == Category.CONSULTATION_SUMMARY.value:
        cat, stage, rtype = Category.CONSULTATION_SUMMARY, Stage.CONSULTATION_SUMMARY, ResponseType.CONSULTATION_SUMMARY
    elif p_cat == Category.CORRECTION.value:
        cat, stage = Category.CORRECTION, Stage.ASSESSMENT_REVIEW
        rtype = ResponseType.FOLLOW_UP_QUESTION if asks else ResponseType.PRELIMINARY_ASSESSMENT
        if conds:
            secondary.append(Category.POSSIBLE_CONDITIONS.value)
        reasons.append("updates the assessment after a correction")
    elif p_cat == Category.POSSIBLE_CONDITIONS.value:
        cat, stage, rtype = Category.POSSIBLE_CONDITIONS, Stage.DIFFERENTIAL_ASSESSMENT, ResponseType.POSSIBLE_CONDITION_EXPLANATION
    elif p_cat == Category.MEDICAL_GUIDANCE.value:
        cat, stage, rtype = Category.MEDICAL_GUIDANCE, Stage.GUIDANCE_AND_RECOMMENDATIONS, ResponseType.MEDICAL_RECOMMENDATION
    elif (k in _EDUCATION_KINDS or p_cat == Category.PATIENT_EDUCATION.value) and not (
            followup and ctx.has_active_complaint and p_cat != Category.PATIENT_EDUCATION.value):
        # (A pending clinical follow-up in an active consultation outranks an upstream "general health" intent tag —
        # that tag is what used to make every live answer show as "Health & Nutrition Guide".)
        # Nutrition / lifestyle while a complaint is being managed is guidance for that complaint
        if ctx.has_active_complaint and p_cat != Category.PATIENT_EDUCATION.value:
            cat, stage, rtype = Category.MEDICAL_GUIDANCE, Stage.GUIDANCE_AND_RECOMMENDATIONS, ResponseType.MEDICAL_RECOMMENDATION
        else:
            cat = Category.PATIENT_EDUCATION
            stage = Stage(ctx.previous_stage) if ctx.previous_stage else Stage.GREETING_AND_ONBOARDING
            rtype = ResponseType.PATIENT_EDUCATION
    elif followup:
        dim = str(followup.get("dimension") or followup.get("category") or "")
        if dim in _HISTORY_DIMENSIONS:
            stage = Stage.MEDICAL_HISTORY_COLLECTION
        elif dim in _CHARACTERIZATION_DIMENSIONS:
            stage = Stage.SYMPTOM_CHARACTERIZATION
        else:
            stage = Stage.TARGETED_FOLLOW_UP
        if ctx.assessment_given:
            cat = Category.FURTHER_QUESTIONING  # questions AFTER an initial assessment (spec G)
        else:
            cat = Category.CLINICAL_QUESTIONING
        rtype = ResponseType.CLARIFYING_QUESTION if dim in _CHARACTERIZATION_DIMENSIONS else ResponseType.FOLLOW_UP_QUESTION
        if mentions_condition and conds:
            secondary.append(Category.POSSIBLE_CONDITIONS.value)
        reasons.append(f"asks a {dim or 'follow-up'} question")
    elif conds or k == "symptoms":
        first = not ctx.assessment_given
        cat = Category.INITIAL_ASSESSMENT if first else Category.POSSIBLE_CONDITIONS
        stage = Stage.INITIAL_CLINICAL_ASSESSMENT if first else Stage.DIFFERENTIAL_ASSESSMENT
        rtype = ResponseType.PRELIMINARY_ASSESSMENT if first else ResponseType.POSSIBLE_CONDITION_EXPLANATION
        if conds and first:
            secondary.append(Category.POSSIBLE_CONDITIONS.value)
        if asks:
            secondary.append(Category.FURTHER_QUESTIONING.value)
    elif asks and ctx.has_active_complaint:
        cat, stage, rtype = Category.CLINICAL_QUESTIONING, Stage.TARGETED_FOLLOW_UP, ResponseType.FOLLOW_UP_QUESTION
    elif ctx.has_active_complaint:
        cat, stage, rtype = Category.MEDICAL_GUIDANCE, Stage.GUIDANCE_AND_RECOMMENDATIONS, ResponseType.CLINICAL_EXPLANATION
    else:
        cat = Category.GENERAL_HEALTH_QUERY
        stage = Stage(ctx.previous_stage) if ctx.previous_stage else Stage.GREETING_AND_ONBOARDING
        rtype = ResponseType.PATIENT_EDUCATION

    # What else the reply carries
    if cat not in (Category.EMERGENCY_ASSESSMENT, Category.CONVERSATION, Category.PATIENT_EDUCATION):
        if has_tests and cat != Category.TESTS_INVESTIGATIONS:
            secondary.append(Category.TESTS_INVESTIGATIONS.value)
        if routing and routing.get("recommended_title") and cat not in (Category.MEDICAL_GUIDANCE,):
            secondary.append(Category.MEDICAL_GUIDANCE.value)
        if asks and cat not in (Category.CLINICAL_QUESTIONING, Category.FURTHER_QUESTIONING):
            secondary.append((Category.FURTHER_QUESTIONING if ctx.assessment_given else Category.CLINICAL_QUESTIONING).value)
    if urgency in ("priority", "emergency") and cat != Category.EMERGENCY_ASSESSMENT and rtype not in (
            ResponseType.EMERGENCY_INSTRUCTION,):
        reasons.append("time-sensitive advice")

    return _validate(Classification(
        speaker="assistant",
        primary_category=cat.value,
        secondary_categories=secondary,
        consultation_stage=stage.value,
        response_type=rtype.value,
        related_symptoms=related,
        clinical_context_reference=list(patient.clinical_context_reference) if patient else [],
        safety_level=_safety_level(emergency=cat == Category.EMERGENCY_ASSESSMENT, urgency=urgency),
        confidence="high" if k or followup or red_flag else "medium",
        question_dimension=str((followup or {}).get("dimension") or "") or None,
        reasons=reasons[:4],
    ))


# ------------------------------------------------------------------------------------- context from history
def context_from_history(history: Iterable[dict], *, symptoms: Iterable[str] = ()) -> TurnContext:
    """Rebuild the classifier's context from earlier turns (stored messages or the client's history).

    Each item: {"role": "user"|"assistant", "content": str, "classification"?: dict, "structured"?: dict}.
    """
    ctx = TurnContext(known_symptoms=[s for s in symptoms if s])
    items = list(history or [])
    for h in items:
        cl = h.get("classification") if isinstance(h.get("classification"), dict) else None
        role = h.get("role")
        content = str(h.get("content") or "")
        if cl:
            ctx.previous_stage = cl.get("consultation_stage") or ctx.previous_stage
            pc = cl.get("primary_category")
            if pc:
                ctx.previous_categories.append(pc)
            if pc in (Category.SYMPTOM_REPORTING.value, Category.EMERGENCY_ASSESSMENT.value) or cl.get("related_symptoms"):
                ctx.has_active_complaint = True
            for sname in cl.get("related_symptoms") or []:
                if sname not in ctx.known_symptoms:
                    ctx.known_symptoms.append(sname)
            if role == "assistant" and (
                    cl.get("response_type") in (ResponseType.PRELIMINARY_ASSESSMENT.value,
                                                ResponseType.POSSIBLE_CONDITION_EXPLANATION.value)
                    or Category.POSSIBLE_CONDITIONS.value in (cl.get("secondary_categories") or [])
                    or pc in (Category.INITIAL_ASSESSMENT.value, Category.POSSIBLE_CONDITIONS.value)):
                ctx.assessment_given = True
        else:
            if role == "user" and _SYMPTOM_RX.search(content.lower()):
                ctx.has_active_complaint = True
            st = h.get("structured") if isinstance(h.get("structured"), dict) else {}
            if role == "assistant" and st.get("possible_conditions"):
                ctx.assessment_given = True
        if role == "assistant":
            q = content.strip()
            asked = q.endswith(("?", "？", "؟")) or (cl or {}).get("response_type") in (
                ResponseType.FOLLOW_UP_QUESTION.value, ResponseType.CLARIFYING_QUESTION.value)
            # In text chat the follow-up question is a separate field, so the reply text alone may not end in "?"
            ctx.last_ai_question = (q or "follow-up question") if asked else None
            ctx.last_ai_question_dimension = (cl or {}).get("question_dimension")
        elif role == "user":
            ctx.last_ai_question = None  # answered (or ignored) — only the latest AI question can be pending
    if ctx.known_symptoms:
        ctx.has_active_complaint = True
    return ctx


def classify_exchange(
    *,
    user_text: str,
    reply: str,
    lang: str = "en",
    history: Iterable[dict] = (),
    kind: str | None = None,
    structured: dict | None = None,
    red_flag: bool = False,
    clinical: dict | None = None,
) -> dict[str, Any]:
    """Classify one patient turn and SushrutAI's reply to it, using the whole consultation so far.

    Shared by text chat and Talk Live so both label conversations identically. Returns
    {"patient": {...}, "assistant": {...}, "progress": {...}} with enum values and localized labels.
    """
    from app.clinical.extract import extract_deterministic
    from app.safety.clinical_safety import evaluate_safety

    hist = list(history or [])
    clinical = clinical or {}
    ext = extract_deterministic(user_text or "", patient_id="cls", encounter_id=None, language=lang, raw_transcript=user_text or "")
    try:
        saf = evaluate_safety(user_text or "", lang=lang, extraction=ext)
        emergency, severity = bool(saf.escalate_now) or red_flag, saf.severity
    except Exception:  # noqa: BLE001 — classification must never break a turn
        emergency, severity = red_flag, None
    ctx = context_from_history(hist)
    patient = classify_patient_utterance(
        user_text, ctx, emergency=emergency, safety_severity=severity,
        symptoms=[s.name for s in ext.symptoms], symptom_ids=[s.symptom_id for s in ext.symptoms],
    )
    after_patient = context_from_history([*hist, {"role": "user", "content": user_text, "classification": patient.as_dict(lang)}])
    assistant = classify_assistant_reply(
        reply,
        patient=patient,
        kind=kind,
        structured=structured,
        red_flag=red_flag,
        followup=clinical.get("followup_question") if isinstance(clinical.get("followup_question"), dict) else None,
        routing=clinical.get("specialist_routing") if isinstance(clinical.get("specialist_routing"), dict) else None,
        investigations=clinical.get("investigations") or None,
        ctx=after_patient,
    )
    p, a = patient.as_dict(lang), assistant.as_dict(lang)
    prior = [h.get("classification") for h in hist if isinstance(h.get("classification"), dict)]
    return {"patient": p, "assistant": a, "progress": progress([*prior, p, a])}


def progress(classifications: Iterable[dict]) -> dict[str, Any]:
    """Visited stages (in first-visit order), the active stage, and whether an emergency was escalated."""
    visited: list[str] = []
    active = None
    for c in classifications:
        st = (c or {}).get("consultation_stage")
        if not st:
            continue
        active = st
        if st not in visited:
            visited.append(st)
    return {"visited": visited, "active": active, "emergency": Stage.EMERGENCY_ESCALATION.value in visited}
