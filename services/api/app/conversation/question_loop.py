"""Keep the patient ↔ assistant question-answer loop alive.

SushrutAI behaves like a doctor in a consultation: it stays on the questioning side and never closes the
conversation on its own. Every reply ends with exactly ONE question (voice: one question per turn), chosen by
the consultation stage so the visit moves through history → symptoms → assessment → tests → guidance →
summary → follow-up, instead of stopping on a statement.

Only the patient ends the consultation (goodbye / thanks). Emergencies still end with a short safety question
("Are you able to call 108 now?") so the person is not left alone with an instruction.
"""
from __future__ import annotations

import re

_SENT_SPLIT = re.compile(r"(?<=[.!?।])\s+")

# Next-step questions by consultation stage, in the order a doctor would move the visit forward.
# Each entry: (key, en, bn, hi). The first one not asked yet in this conversation is used.
_STAGE_QUESTIONS: dict[str, list[tuple[str, str, str, str]]] = {
    "GREETING_AND_ONBOARDING": [
        ("chief", "What health problem would you like to talk about today?",
         "আজ আপনি কোন স্বাস্থ্য সমস্যা নিয়ে কথা বলতে চান?",
         "आज आप किस स्वास्थ्य समस्या के बारे में बात करना चाहेंगे?"),
    ],
    "SYMPTOM_COLLECTION": [
        ("onset", "When did this first start, and has it been getting better, worse, or staying the same?",
         "এটা প্রথম কবে শুরু হয়েছিল, আর এটা কি বাড়ছে, কমছে না একই রকম আছে?",
         "यह पहली बार कब शुरू हुआ, और क्या यह बढ़ रहा है, घट रहा है या वैसा ही है?"),
        ("other_symptoms", "Along with this, have you noticed any other symptoms?",
         "এর সাথে কি আর কোনো উপসর্গ লক্ষ্য করেছেন?",
         "इसके साथ क्या आपने कोई और लक्षण देखा है?"),
    ],
    "SYMPTOM_CHARACTERIZATION": [
        ("severity", "How much is this affecting your daily work, sleep or eating?",
         "এটা আপনার রোজকার কাজ, ঘুম বা খাওয়াদাওয়ায় কতটা অসুবিধা করছে?",
         "यह आपके रोज़ के काम, नींद या खाने-पीने को कितना प्रभावित कर रहा है?"),
        ("triggers", "Does anything make it better or worse?",
         "কিছু করলে কি এটা কমে বা বাড়ে?",
         "क्या किसी चीज़ से यह कम या ज़्यादा होता है?"),
    ],
    "MEDICAL_HISTORY_COLLECTION": [
        ("conditions", "Do you have any long-term conditions such as diabetes, high blood pressure or thyroid problems?",
         "আপনার কি ডায়াবেটিস, উচ্চ রক্তচাপ বা থাইরয়েডের মতো কোনো দীর্ঘমেয়াদি অসুখ আছে?",
         "क्या आपको शुगर, हाई बीपी या थायरॉइड जैसी कोई पुरानी बीमारी है?"),
        ("medicines", "Are you taking any medicines regularly at the moment?",
         "আপনি কি এখন নিয়মিত কোনো ওষুধ খাচ্ছেন?",
         "क्या आप अभी नियमित रूप से कोई दवा ले रहे हैं?"),
        ("allergies", "Are you allergic to any medicine or food?",
         "কোনো ওষুধ বা খাবারে কি আপনার অ্যালার্জি আছে?",
         "क्या आपको किसी दवा या खाने से एलर्जी है?"),
    ],
    "INITIAL_SYMPTOM_ANALYSIS": [
        ("anything_missed", "Is there anything about this problem you haven't mentioned yet?",
         "এই সমস্যা নিয়ে এমন কিছু কি আছে যা এখনো বলেননি?",
         "इस समस्या के बारे में क्या कुछ ऐसा है जो आपने अभी तक नहीं बताया?"),
    ],
    "INITIAL_CLINICAL_ASSESSMENT": [
        ("causes", "Would you like me to explain what could be causing this?",
         "কী কারণে এটা হতে পারে, সেটা কি বুঝিয়ে বলব?",
         "क्या मैं बताऊँ कि इसकी क्या वजह हो सकती है?"),
    ],
    "TARGETED_FOLLOW_UP": [
        ("anything_missed", "Is there anything about this problem you haven't mentioned yet?",
         "এই সমস্যা নিয়ে এমন কিছু কি আছে যা এখনো বলেননি?",
         "इस समस्या के बारे में क्या कुछ ऐसा है जो आपने अभी तक नहीं बताया?"),
        ("causes", "Would you like me to explain what could be causing this?",
         "কী কারণে এটা হতে পারে, সেটা কি বুঝিয়ে বলব?",
         "क्या मैं बताऊँ कि इसकी क्या वजह हो सकती है?"),
    ],
    "DIFFERENTIAL_ASSESSMENT": [
        ("tests", "Would you like to know which tests may help find the cause?",
         "কারণ খুঁজে পেতে কোন পরীক্ষাগুলো সাহায্য করতে পারে, তা কি জানতে চান?",
         "क्या आप जानना चाहेंगे कि वजह पता करने में कौन-सी जाँचें मदद कर सकती हैं?"),
    ],
    "INVESTIGATION_PLANNING": [
        ("doctor", "Would you like to know which doctor to see and how soon?",
         "কোন ডাক্তার দেখাবেন এবং কত তাড়াতাড়ি, তা কি জানতে চান?",
         "क्या आप जानना चाहेंगे कि किस डॉक्टर को और कितनी जल्दी दिखाना चाहिए?"),
        ("existing_reports", "Do you already have any recent test reports I can look at?",
         "আপনার কাছে কি সাম্প্রতিক কোনো পরীক্ষার রিপোর্ট আছে যা আমি দেখতে পারি?",
         "क्या आपके पास कोई हाल की जाँच रिपोर्ट है जिसे मैं देख सकूँ?"),
    ],
    "GUIDANCE_AND_RECOMMENDATIONS": [
        ("care_at_home", "Would you like some simple things you can do at home in the meantime?",
         "এর মধ্যে বাড়িতে কী কী সহজ জিনিস করতে পারেন, তা কি বলব?",
         "क्या मैं बताऊँ कि तब तक घर पर आप क्या आसान उपाय कर सकते हैं?"),
        ("warning_signs", "Shall I tell you which warning signs mean you should see a doctor urgently?",
         "কোন লক্ষণ দেখলে দ্রুত ডাক্তার দেখাতে হবে, তা কি বলে দেব?",
         "क्या मैं बताऊँ कि किन चेतावनी संकेतों पर तुरंत डॉक्टर को दिखाना चाहिए?"),
        ("summary", "Would you like a short summary of everything we discussed to show your doctor?",
         "ডাক্তারকে দেখানোর জন্য আমাদের আলোচনার একটা ছোট সারাংশ কি দেব?",
         "क्या मैं डॉक्टर को दिखाने के लिए हमारी बातचीत का छोटा सारांश दूँ?"),
    ],
    "ASSESSMENT_REVIEW": [
        ("anything_else_changed", "Thank you for correcting that. Is there anything else that has changed or that I should know?",
         "সংশোধনের জন্য ধন্যবাদ। আর কিছু কি বদলেছে বা আমার জানা দরকার?",
         "सुधार के लिए धन्यवाद। क्या कुछ और बदला है या मुझे जानना चाहिए?"),
    ],
    "CONSULTATION_SUMMARY": [
        ("summary_correct", "Is this summary correct, or is there anything you'd like to add?",
         "এই সারাংশটা কি ঠিক আছে, নাকি কিছু যোগ করতে চান?",
         "क्या यह सारांश सही है, या आप कुछ जोड़ना चाहेंगे?"),
    ],
    "FOLLOW_UP_AND_MONITORING": [
        ("checkin", "How are you feeling right now compared with when we started?",
         "শুরুর তুলনায় এখন কেমন লাগছে?",
         "शुरुआत की तुलना में अभी आप कैसा महसूस कर रहे हैं?"),
    ],
    "EMERGENCY_ESCALATION": [
        ("help_now", "Are you able to call 108 or get to the nearest hospital right now — is someone with you?",
         "আপনি কি এখনই ১০৮-এ ফোন করতে বা নিকটস্থ হাসপাতালে যেতে পারবেন — সঙ্গে কেউ আছেন?",
         "क्या आप अभी 108 पर कॉल कर सकते हैं या नज़दीकी अस्पताल जा सकते हैं — क्या आपके साथ कोई है?"),
    ],
}
# When a stage's questions are used up, keep the visit going forward along this path.
_FALLBACK_PATH = ("MEDICAL_HISTORY_COLLECTION", "TARGETED_FOLLOW_UP", "DIFFERENTIAL_ASSESSMENT",
                  "INVESTIGATION_PLANNING", "GUIDANCE_AND_RECOMMENDATIONS", "FOLLOW_UP_AND_MONITORING")
_ANYTHING_ELSE = ("anything_else", "Is there anything else about your health you'd like to ask me?",
                  "আপনার স্বাস্থ্য নিয়ে আর কিছু কি জানতে চান?",
                  "क्या आप अपनी सेहत के बारे में कुछ और पूछना चाहेंगे?")


def ends_with_question(text: str) -> bool:
    return (text or "").rstrip().rstrip("\"'”)*_]").endswith(("?", "？", "؟"))


def drop_trailing_questions(reply: str) -> str:
    """Remove question sentences at the end of a reply (so exactly one chosen question can be added)."""
    text = (reply or "").rstrip()
    paras = text.split("\n")
    while paras:
        sents = _SENT_SPLIT.split(paras[-1].strip())
        while sents and sents[-1].strip().endswith(("?", "？", "؟")):
            sents.pop()
        if sents and any(s.strip() for s in sents):
            paras[-1] = " ".join(sents)
            break
        paras.pop()
    out = "\n".join(paras).rstrip()
    return out or text


def _pick(lang: str, item: tuple[str, str, str, str]) -> str:
    return item[2] if lang == "bn" else item[3] if lang == "hi" else item[1]


def next_stage_question(stage: str | None, *, lang: str = "en", asked_texts: list[str] | None = None) -> str:
    """The next not-yet-asked question for this stage (or further along the consultation)."""
    asked = " ".join(asked_texts or []).lower()
    order = [stage or "GREETING_AND_ONBOARDING"] + [s for s in _FALLBACK_PATH if s != stage]
    for st in order:
        for item in _STAGE_QUESTIONS.get(st, []):
            if all(_pick(lng, item).lower()[:40] not in asked for lng in ("en", "bn", "hi")):
                return _pick(lang, item)
    return _pick(lang, _ANYTHING_ELSE)


def ensure_question_turn(
    reply: str,
    *,
    lang: str = "en",
    stage: str | None = None,
    priority_question: str | None = None,
    patient_closing: bool = False,
    asked_texts: list[str] | None = None,
) -> tuple[str, str | None]:
    """Return (reply ending in exactly one question, the question used).

    priority_question: the interview's clinically prioritised question — always wins.
    patient_closing: the patient said goodbye — the reply may end politely without a question.
    """
    text = (reply or "").strip()
    if patient_closing:
        return text, None
    if priority_question and priority_question.strip():
        q = priority_question.strip()
        if q in text:
            return text, q
        base = drop_trailing_questions(text)
        return (f"{base}\n\n{q}".strip(), q)
    if ends_with_question(text):
        return text, None
    q = next_stage_question(stage, lang=lang, asked_texts=[*(asked_texts or []), text])
    return (f"{text}\n\n{q}".strip(), q)
