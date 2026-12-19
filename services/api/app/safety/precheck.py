"""The emergency check every chat message goes through before any model is asked (and whatever the model then does).

One place for what used to be spread over the orchestrator: the word rules (red_flags), warning signs split over the
last few messages, the symptoms and numbers found in the text (clinical_safety, vital_alerts). Deterministic and
fast, so the chat can show the warning at once and still has an answer to give when the AI cannot be reached."""
from __future__ import annotations

from app.safety import red_flags, vital_alerts
from app.safety.red_flags import RedFlagResult

_VITAL_RULES = {"critical_hypoxia", "hypertensive_crisis", "hyperpyrexia"}   # clinical_safety's names for the same readings
_ASKING = r"(?i)^\s*(?:what|which|how|why|is|are|can|does|do|should)\b"


def _vital_alerts(text: str, extraction) -> list[dict]:
    import re

    vals = vital_alerts.said_readings(text)
    said = dict(vals)
    for vm in getattr(extraction, "vital_measurements", None) or []:
        if vm.vital_type.startswith("glucose"):
            if "glucose_r" not in said:
                continue   # "sugar for 45 days": the extractor's number is not a reading
            vals.pop("glucose_r", None)
        vals[vm.vital_type] = vm.value
    if vals and re.search(_ASKING, text) and not re.search(r"(?i)\b(?:my|mine|i|he|she|his|her|father|mother|son|daughter|wife|husband)\b", text):
        return []   # "What does a sugar of 45 mean?" asks about a number, it does not report one
    out = vital_alerts.assess(vals)
    for a in out:
        if a["code"] == "bp_very_high" and "bp_sys" in vals and "bp_dia" in vals:
            a["value"], a["value2"] = vals["bp_sys"], vals["bp_dia"]
    return out


def precheck(text: str, *, lang: str = "en", age: float | None = None, history: list[dict] | None = None,
             patient_id: str = "anonymous", session_id: str | None = None) -> RedFlagResult:
    from app.clinical.extract import extract_deterministic
    from app.safety.clinical_safety import evaluate_safety

    rf = red_flags.check(text, lang=lang, age_years=age)
    if not rf.triggered:
        # Warning signs split across messages ("chest pain" … "and my left arm feels heavy"): check the last
        # few user turns together, but only when no earlier turn already raised it on its own (no repeats).
        prev = [h["content"] for h in (history or []) if h.get("role") == "user"][-2:]
        if prev:
            joined = red_flags.check(" ".join([*prev, text]), lang=lang, age_years=age)
            if joined.triggered and not any(red_flags.check(p, lang=lang, age_years=age).triggered for p in prev):
                rf = joined
    det = extract_deterministic(text, patient_id=patient_id, encounter_id=session_id, language=lang, raw_transcript=text)
    if not rf.triggered:
        cs = evaluate_safety(text, lang=lang, age_years=age, extraction=det)
        if cs.escalate_now and not set(cs.rule_ids) <= _VITAL_RULES:
            rf = RedFlagResult(True, rules=cs.rule_ids, kind="emergency" if cs.severity == "emergency" else "mental_health",
                               messages=cs.messages, call_numbers=cs.call_numbers)
    alerts = _vital_alerts(text, det)
    if alerts:
        level = alerts[0]["level"]
        rf = RedFlagResult(
            True,
            rules=[*rf.rules, *(a["code"] for a in alerts)],
            kind=rf.kind if rf.kind in ("emergency", "mental_health") else level,
            messages=[*rf.messages, *(vital_alerts.message(a, lang) for a in alerts)],
            call_numbers=list(dict.fromkeys([*rf.call_numbers, "108", "112"])),
        )
    return rf


def reply_without_ai(rf: RedFlagResult, lang: str) -> str:
    """The whole answer when a warning was raised and the AI could not be reached: what to do now, nothing else."""
    return "\n\n".join(rf.messages)
