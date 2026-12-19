"""Working differential: the specific conditions the symptoms may match, kept up to date at EVERY stage.

A doctor keeps a running list of possible diagnoses from the first complaint onward and revises it after each
answer — not only at the end. This module merges the current answer's ranked `possible_conditions` with the
list from earlier turns, so every turn (even a pure follow-up question) carries the current picture:

  * rank and likelihood now, plus a trend versus the previous turn (new / up / down / same)
  * conditions no longer suggested are kept as "less likely now" instead of silently vanishing
  * supporting and against findings stay attached to each condition

These are possibilities to discuss with a doctor — never confirmed diagnoses.
"""
from __future__ import annotations

from typing import Any, Iterable

_LIK_RANK = {"high": 3, "moderate": 2, "medium": 2, "low": 1}


_QUALIFIERS = ("bronchial ", "acute ", "chronic ", "mild ", "possible ", "suspected ", "primary ", "simple ")


def _key(c: dict) -> str:
    return str(c.get("name_en") or c.get("name") or "").strip().lower()


def _canon(k: str) -> str:
    for q in _QUALIFIERS:
        k = k.replace(q, "")
    return " ".join(k.replace("(", " ").replace(")", " ").split())


def _match(k: str, keys: Iterable[str]) -> str | None:
    """Same condition under a slightly different name ('Asthma' vs 'Bronchial Asthma')."""
    ck = _canon(k)
    for other in keys:
        co = _canon(other)
        if ck == co or (len(ck) > 4 and ck in co) or (len(co) > 4 and co in ck):
            return other
    return None


def _conds(structured: Any) -> list[dict]:
    if not isinstance(structured, dict):
        return []
    return [c for c in (structured.get("possible_conditions") or []) if isinstance(c, dict) and _key(c)]


def previous_differential(history: Iterable[dict]) -> list[dict]:
    """The most recent working differential (or raw possible conditions) found in earlier assistant turns."""
    for h in reversed(list(history or [])):
        if h.get("role") != "assistant":
            continue
        wd = h.get("working_differential")
        if isinstance(wd, dict) and wd.get("conditions"):
            return [c for c in wd["conditions"] if c.get("status") != "less_likely"]
        st = h.get("structured")
        if isinstance(st, dict):
            if isinstance(st.get("working_differential"), dict) and st["working_differential"].get("conditions"):
                return [c for c in st["working_differential"]["conditions"] if c.get("status") != "less_likely"]
            if _conds(st):
                return _conds(st)
    return []


def differential_line(wd: dict | None, lang: str, reply: str) -> str | None:
    """One spoken-friendly sentence weaving the current picture into the reply, only when it changed and the
    reply does not already name the leading possibility."""
    if not wd or not wd.get("changed"):
        return None
    active = [c for c in wd.get("conditions") or [] if c.get("status") == "active"][:2]
    if not active:
        return None
    low = (reply or "").lower()
    if any(str(c.get(k) or "").lower()[:10] in low for c in active[:1] for k in ("name", "name_en") if c.get(k)):
        return None
    names = [str(c.get("name") or c.get("name_en")) for c in active]
    joined = names[0] if len(names) == 1 else (
        f"{names[0]} বা {names[1]}" if lang == "bn" else f"{names[0]} या {names[1]}" if lang == "hi" else f"{names[0]} or {names[1]}")
    if lang == "bn":
        return f"এখন পর্যন্ত যা বলেছেন, তাতে সবচেয়ে কাছাকাছি মিল {joined}-এর সাথে — তবে এটা নিশ্চিত নির্ণয় নয়।"
    if lang == "hi":
        return f"अब तक की बातों से यह सबसे ज़्यादा {joined} से मेल खाता है — लेकिन यह पक्का निदान नहीं है।"
    return f"From what you've told me so far, this most closely matches {joined} — but that is not a confirmed diagnosis."


def _short(name: str) -> str:
    import re

    return re.sub(r"\s*\([^()]*\)", "", name or "").strip()


# Said for a new, mild, everyday problem instead of naming a specialist. Needs native-speaker review.
EVERYDAY_LINE = {
    "en": "This is usually mild and settles at home. If it is not better in 3 days, or gets worse, see a General Physician (MBBS).",
    "hi": "यह आमतौर पर हल्की तकलीफ़ है और घर पर ठीक हो जाती है। 3 दिन में आराम न हो या बढ़ जाए, तो किसी General Physician (MBBS) को दिखाएँ।",
    "bn": "এটি সাধারণত হালকা সমস্যা, বাড়িতেই সেরে যায়। 3 দিনে না কমলে বা বাড়লে একজন General Physician (MBBS) দেখান।",
    "mr": "हा सहसा हलका त्रास असतो आणि घरीच बरा होतो. 3 दिवसांत बरं न वाटल्यास किंवा वाढल्यास General Physician (MBBS) यांना दाखवा.",
    "gu": "આ સામાન્ય રીતે હળવી તકલીફ છે અને ઘરે જ મટી જાય છે. 3 દિવસમાં સારું ન થાય કે વધે, તો General Physician (MBBS) ને બતાવો.",
    "ta": "இது பொதுவாக லேசான பிரச்சனை, வீட்டிலேயே சரியாகிவிடும். 3 நாட்களில் குணமாகாவிட்டாலோ அதிகமானாலோ General Physician (MBBS)-ஐப் பாருங்கள்.",
    "te": "ఇది సాధారణంగా చిన్న సమస్య, ఇంట్లోనే తగ్గిపోతుంది. 3 రోజుల్లో తగ్గకపోతే లేదా ఎక్కువైతే General Physician (MBBS)ను కలవండి.",
    "kn": "ಇದು ಸಾಮಾನ್ಯವಾಗಿ ಸಣ್ಣ ತೊಂದರೆ, ಮನೆಯಲ್ಲೇ ಗುಣವಾಗುತ್ತದೆ. 3 ದಿನಗಳಲ್ಲಿ ಕಡಿಮೆಯಾಗದಿದ್ದರೆ ಅಥವಾ ಹೆಚ್ಚಾದರೆ General Physician (MBBS) ಅವರನ್ನು ಕಾಣಿ.",
    "ml": "ഇത് സാധാരണ ചെറിയ പ്രശ്നമാണ്, വീട്ടിൽത്തന്നെ മാറും. 3 ദിവസത്തിനുള്ളിൽ കുറഞ്ഞില്ലെങ്കിലോ കൂടിയാലോ General Physician (MBBS)-നെ കാണുക.",
    "or": "ଏହା ସାଧାରଣତଃ ହାଲୁକା ଅସୁବିଧା, ଘରେ ହିଁ ଭଲ ହୋଇଯାଏ। 3 ଦିନରେ ଭଲ ନ ହେଲେ କିମ୍ବା ବଢ଼ିଲେ General Physician (MBBS) ଙ୍କୁ ଦେଖାନ୍ତୁ।",
    "pa": "ਇਹ ਆਮ ਤੌਰ 'ਤੇ ਹਲਕੀ ਤਕਲੀਫ਼ ਹੈ ਅਤੇ ਘਰ ਵਿੱਚ ਠੀਕ ਹੋ ਜਾਂਦੀ ਹੈ। 3 ਦਿਨਾਂ ਵਿੱਚ ਆਰਾਮ ਨਾ ਆਵੇ ਜਾਂ ਵਧ ਜਾਵੇ, ਤਾਂ General Physician (MBBS) ਨੂੰ ਦਿਖਾਓ।",
    "as": "এইটো সাধাৰণতে সামান্য সমস্যা, ঘৰতে ভাল হৈ যায়। 3 দিনত ভাল নহ'লে বা বাঢ়িলে General Physician (MBBS) ক দেখুৱাওক।",
    "ur": "یہ عام طور پر ہلکی تکلیف ہے اور گھر پر ٹھیک ہو جاتی ہے۔ 3 دن میں آرام نہ آئے یا بڑھ جائے تو General Physician (MBBS) کو دکھائیں۔",
}


def routing_said_before(history: Iterable[dict]) -> dict | None:
    """What doctor/tests were last announced in this conversation (stored with the assistant turn)."""
    for h in reversed(list(history or [])):
        if h.get("role") != "assistant":
            continue
        rs = h.get("routing_said") or ((h.get("structured") or {}) if isinstance(h.get("structured"), dict) else {}).get("routing_said")
        if isinstance(rs, dict):
            return rs
    return None


def routing_line(routing: dict | None, investigations: list | None, lang: str, reply: str,
                 history: Iterable[dict] = ()) -> tuple[str | None, dict | None]:
    """One sentence naming the specialist and the key tests, for the reply that is read aloud.

    Said when first identified and again only when the doctor or tests change. Emergencies are left to the
    emergency instructions. Returns (sentence or None, what-was-said record to store with the turn)."""
    if not isinstance(routing, dict) or routing.get("qualification_tier") == "emergency":
        return None, None
    doctor = str(routing.get("doctor_title") or "").strip()
    if not doctor:
        return None, None
    qual = _short(str(routing.get("recommended_qualification") or ""))
    tests = [_short(str(t.get("investigation_name") or "")) for t in (investigations or [])
             if isinstance(t, dict) and t.get("priority") in ("Routine", "Urgent", None) and t.get("investigation_name")][:3]
    if routing.get("everyday"):
        tests = []   # nothing to test for a day-old cold
    said = {"doctor": doctor, "tests": tests}
    prev = routing_said_before(history)
    if prev and prev.get("doctor") == doctor and list(prev.get("tests") or []) == tests:
        return None, prev  # unchanged — don't repeat every turn
    low = (reply or "").lower()
    doc_key = _short(doctor).split(" ")[0].lower()
    name_doctor = doc_key not in low
    urgent = routing.get("urgency") == "priority"
    if routing.get("everyday"):
        if not name_doctor:
            return None, said
        return EVERYDAY_LINE.get(lang, EVERYDAY_LINE["en"]), said
    if lang == "bn":
        when = "আগামী ২৪–৪৮ ঘণ্টার মধ্যে" if urgent else "এক সপ্তাহের মধ্যে"
        parts = [f"{when} একজন {doctor} ({qual}) দেখান।"] if name_doctor else []
        if tests:
            parts.append(f"যে পরীক্ষাগুলো সাহায্য করতে পারে: {', '.join(tests)}।")
    elif lang == "hi":
        when = "अगले 24–48 घंटों में" if urgent else "एक हफ़्ते के अंदर"
        parts = [f"{when} किसी {doctor} ({qual}) को दिखाएँ।"] if name_doctor else []
        if tests:
            parts.append(f"ये जाँचें मदद कर सकती हैं: {', '.join(tests)}।")
    else:
        when = "within the next 24–48 hours" if urgent else "within the next week"
        lead = "The most suitable doctor is" if routing.get("confidence") == "best_guess" else "Please see"
        parts = [f"{lead} a {doctor} ({qual}) {when}." if lead == "Please see"
                 else f"{lead} a {doctor} ({qual}) — please see one {when}."] if name_doctor else []
        if tests:
            parts.append(f"Tests that may help: {', '.join(tests)}.")
    line = " ".join(parts).strip()
    return (line or None), said


def weave_into_reply(reply: str, line: str | None) -> str:
    """Put the differential sentence before the reply's closing question, so the turn still ends by asking."""
    if not line:
        return reply
    from app.conversation.question_loop import drop_trailing_questions

    text = (reply or "").rstrip()
    base = drop_trailing_questions(text)
    tail = text[len(base):].strip() if text.startswith(base) else ""
    return f"{base}\n\n{line}" + (f" {tail}" if tail else "")


def build_working_differential(current_structured: Any, history: Iterable[dict], *, stage: str | None = None,
                               max_items: int = 5) -> dict | None:
    """Merge this turn's possible conditions with the earlier list. None when nothing clinical yet."""
    prev = previous_differential(history)
    cur = _conds(current_structured)
    if not prev and not cur:
        return None
    prev_rank = {_key(c): i for i, c in enumerate(prev)}
    out: list[dict] = []
    seen: set[str] = set()
    source = cur or prev
    for i, c in enumerate(source):
        k = _key(c)
        if _match(k, seen):
            continue
        seen.add(k)
        pk = _match(k, prev_rank)
        if pk:
            seen.add(pk)
        if not cur:
            trend = "same"
        elif pk is None:
            trend = "new"
        elif i < prev_rank[pk]:
            trend = "up"
        elif i > prev_rank[pk]:
            trend = "down"
        else:
            trend = "same"
        out.append({
            "name": c.get("name") or c.get("name_en"),
            "name_en": c.get("name_en") or c.get("name"),
            "likelihood": c.get("likelihood") or "moderate",
            "urgency": c.get("urgency"),
            "supporting": list(c.get("supporting") or [])[:4],
            "against": list(c.get("against") or [])[:3],
            "trend": trend,
            "status": "active",
            "confirmed": False,
        })
    if cur:  # earlier possibilities the latest answers no longer point to
        for c in prev:
            if not _match(_key(c), seen) and len(out) < max_items + 2:
                seen.add(_key(c))
                out.append({**{k: c.get(k) for k in ("name", "name_en", "likelihood", "urgency", "supporting", "against")},
                            "trend": "down", "status": "less_likely", "confirmed": False})
    active = [c for c in out if c["status"] == "active"][:max_items]
    less = [c for c in out if c["status"] == "less_likely"][:2]
    changed = any(c["trend"] in ("new", "up", "down") for c in active) or bool(less)
    return {
        "conditions": active + less,
        "updated_this_turn": bool(cur),
        "changed": changed,
        "stage": stage,
        "note": "Possibilities that match your symptoms so far — not a diagnosis. A doctor confirms after examination.",
    }
