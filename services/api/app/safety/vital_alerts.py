"""Readings that must not wait: one set of rules for every number a person types in or a device sends.

The chat already treats oxygen under 90, an upper blood pressure of 180 and a fever of 40 °C as dangerous
(app/safety/clinical_safety.py). The Health tab used to file the same numbers as "High, check again today". These
rules use the same limits and add the ones a number tile can show. They are deterministic: no model is involved.

level "emergency": call 108 / 112 now. level "urgent": act now or see a doctor today. The words live in the apps
(one text per `code`), so every language says exactly the same thing.
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path


@dataclass(frozen=True)
class Rule:
    code: str
    level: str
    types: tuple[str, ...]
    low: float | None = None    # dangerous below this
    high: float | None = None   # dangerous at or above this


RULES: tuple[Rule, ...] = (
    Rule("oxygen_low", "emergency", ("spo2",), low=90),
    Rule("bp_very_high", "emergency", ("bp_sys",), high=180),
    Rule("bp_very_high", "emergency", ("bp_dia",), high=120),
    Rule("sugar_very_low", "urgent", ("glucose_f", "glucose_pp", "glucose_r"), low=54),
    Rule("sugar_very_high", "urgent", ("glucose_f", "glucose_pp", "glucose_r"), high=300),
    Rule("fever_very_high", "urgent", ("temp",), high=40),
    Rule("temp_very_low", "urgent", ("temp",), low=35),
    Rule("pulse_very_high", "urgent", ("hr",), high=130),
    Rule("pulse_very_low", "urgent", ("hr",), low=40),
)
_ORDER = {"emergency": 0, "urgent": 1}


def assess(readings: dict[str, float]) -> list[dict]:
    """The danger in a set of readings ({"spo2": 84, "bp_sys": 190}), the most serious first, one line per code."""
    out: dict[str, dict] = {}
    for r in RULES:
        for t in r.types:
            v = readings.get(t)
            if v is None or r.code in out:
                continue
            if (r.low is not None and v < r.low) or (r.high is not None and v >= r.high):
                out[r.code] = {"code": r.code, "level": r.level, "type": t, "value": v,
                               "numbers": ["108", "112"] if r.level == "emergency" else []}
    return sorted(out.values(), key=lambda a: _ORDER[a["level"]])


@lru_cache(maxsize=1)
def _messages() -> dict[str, dict[str, str]]:
    """The Health tab's own words for each code, in every language (tests keep the two the same)."""
    return json.loads(Path(__file__).with_name("vital_messages.json").read_text(encoding="utf-8"))


def message(alert: dict, lang: str) -> str:
    """'Your sugar is 45. This is very low. Take sugar, glucose or fruit juice now…' in the person's language."""
    m = _messages().get(lang) or _messages()["en"]
    v = f"{alert['value']:g}" + (f"/{alert['value2']:g}" if alert.get("value2") is not None else "")
    return f"{m[alert['code']].replace('{v}', v)} {m[alert['code'] + '_do']}"


# ---------------------------------------------------------------- numbers said in a chat message
_DIGITS = {ord(c): str(i) for base in (0x966, 0x9E6, 0xA66, 0xAE6, 0xB66, 0xBE6, 0xC66, 0xCE6, 0xD66, 0x660, 0x6F0)
           for i, c in enumerate(chr(base + j) for j in range(10))}
_SUGAR = (r"sugar|glucose|\bfbs\b|\brbs\b|शुगर|ग्लूकोज़?|साखर|সুগার|শর্করা|গ্লুকোজ|চুগাৰ|সুগাৰ|సుగర్|షుగర్|గ్లూకోజ్|சர்க்கரை|சுகர்|சுகர|સુગર|ಶುಗರ್|ಸಕ್ಕರೆ|ಗ್ಲೂಕೋಸ್|ഷുഗർ|പഞ്ചസാര|ഗ്ലൂക്കോസ്|"
          r"ସୁଗାର|ଗ୍ଲୁକୋଜ|ਸ਼ੂਗਰ|ਗੁਲੂਕੋਜ਼|شوگر|گلوکوز")
_OXY = (r"oxygen|spo2|\bo2\b|ऑक्सी|অক্সিজেন|অক্সিজেনৰ|ఆక్సిజన్|ஆக்சிஜன்|ஆக்ஸிஜன்|ઓક્સિજન|ಆಮ್ಲಜನಕ|ಆಕ್ಸಿಜನ್|ഓക്സിജൻ|ଅକ୍ସିଜେନ|ਆਕਸੀਜਨ|آکسیجن")
_BP = r"\bbp\b|b\.p\.?|blood pressure|pressure|बी ?पी|ब्लड प्रेशर|रक्तदाब|প্রেসার|প্ৰেচাৰ|রক্তচাপ|ৰক্তচাপ|বিপি|బీపీ|బిపి|రక్తపోటు|பிபி|இரத்த அழுத்த|બીપી|ಬಿಪಿ|ರಕ್ತದೊತ್ತಡ|ബിപി|രക്തസമ്മർദ്ദ|ବିପି|ରକ୍ତଚାପ|ਬੀ ?ਪੀ|بی ?پی|بلڈ پریشر"
_NUM = r"(\d{2,3}(?:\.\d)?)"
# "sugar for 45 days", "45 साल से शुगर", "sugar 45 minutes ago", "45 mg" are not readings
_NOT_READING = r"(?!\s*(?:-|to)?\s*(?:days?|weeks?|months?|years?|yrs?|hours?|hrs?|min|mg\b(?!/)|grams?|tablets?|kg|दिन|साल|महीने|हफ़्ते|हफ्ते|घंटे|মিনিট|দিন|বছর|মাস|সপ্তাহ|ঘণ্টা|वर्ष|दिवस|din|saal|mahin|/\s*\d))"


def _near(words: str, text: str) -> float | None:
    """The number said right after (or just before) one of these words."""
    m = re.search(rf"(?i)(?:{words})\D{{0,18}}?(?<![\d.]){_NUM}(?![\d.]){_NOT_READING}", text)
    if m and not re.search(r"(?i)\b(for|since|from|under|below|above|over|normal|should|less than|more than|if)\b", text[m.start():m.end()]):
        return float(m.group(1))
    return None


def said_readings(text: str) -> dict[str, float]:
    """Sugar, oxygen and blood pressure said in a message, in any language of the app: {"glucose_r": 45}."""
    t = (text or "").translate(_DIGITS)
    out: dict[str, float] = {}
    if (v := _near(_SUGAR, t)) is not None and 20 <= v <= 900:
        out["glucose_r"] = v
    if (v := _near(_OXY, t)) is not None and 50 <= v <= 100:
        out["spo2"] = v
    if m := re.search(rf"(?i)(?:{_BP})\D{{0,18}}?(\d{{2,3}})\s*(?:/|by|over|\\|-)\s*(\d{{2,3}})(?!\d)", t):
        a, b = float(m.group(1)), float(m.group(2))
        if 50 <= a <= 260 and 30 <= b <= 160 and a > b:
            out["bp_sys"], out["bp_dia"] = a, b
    return out
