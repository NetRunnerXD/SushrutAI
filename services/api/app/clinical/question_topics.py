"""What a follow-up question asks about, as topics, in English, Bengali and Hindi.

A question whose every topic an earlier question already asked about is not asked again, whatever the symptom.
Mirrors apps/android/domain/clinical/.../QuestionTopics.kt (the phone also uses the topics to spot warning signs
confirmed in answers).
"""
from __future__ import annotations

import re

TOPICS: list[tuple[str, re.Pattern[str]]] = [
    ('rash', re.compile(r'\brash|red spots|\bspots\b|র\u200d্যাশ|র্যাশ|লাল দাগ|দানা|दाने|धब्बे|चकत्ते', re.I)),
    ('bleeding', re.compile(r'bleed|\bgums?\b|nose ?bleed|মাড়ি|নাক থেকে রক্ত|রক্তপাত|রক্ত পড়|मसूड़|नाक से खून|खून आ', re.I)),
    ('stiff neck', re.compile(r'stiff neck|neck stiff|ঘাড় শক্ত|গলা শক্ত|गर्दन में अकड़|गर्दन अकड़', re.I)),
    ('sudden severe headache', re.compile(r'severe headache|worst headache|sudden(?:ly)?|thunderclap|খুব মাথাব্যথা|হঠাৎ|तेज़ सिरदर्द|तेज सिरदर्द|अचानक', re.I)),
    ('vision change', re.compile(r'vision|blurr|double|দেখতে|ঝাপসা|দুটো দেখ|धुंधला|दो-दो|दिखाई', re.I)),
    ('one-sided weakness or numbness', re.compile(r'numb|one side|slurred|face droop|অবশ|এক পাশ|সুন্ন|सुन्न|एक तरफ|लड़खड़', re.I)),
    ('confusion or drowsiness', re.compile(r'confus|drowsy|unusually sleepy|বিভ্রান্ত|ঘোর|झपकी|भ्रम|बेहोशी जैसा', re.I)),
    ('fainting', re.compile(r'faint|passed out|pass out|black(?:ed)? out|অজ্ঞান|বেহুঁশ|बेहोश', re.I)),
    ('chest pain', re.compile(r'chest pain|chest tight|বুকে ব্যথা|বুক ব্যথা|सीने में दर्द|छाती में दर्द', re.I)),
    ('breathlessness', re.compile(r'breath|শ্বাস|সাঁস|सांस|साँस', re.I)),
    ('weight loss', re.compile(r'weight|ওজন|वज़न|वजन', re.I)),
    ('vomiting blood', re.compile(r'vomit(?:ed|ing)? blood|blood in (?:your |the )?vomit|রক্তবমি|রক্ত বমি|खून की उल्टी|उल्टी में खून', re.I)),
    ('black or bloody stool', re.compile(r'black stool|blood in (?:your |the )?stool|কালো পায়খানা|মলে রক্ত|काला मल|मल में खून', re.I)),
    ('worsening', re.compile(r'getting worse|worsening|steadily worse|\bworse\b|বাড়ছে|খারাপ হচ্ছে|बढ़ रहा|बढ़ती|बिगड़', re.I)),
    ('high fever', re.compile(r'high fever|very high|খুব জ্বর|তেজ জ্বর|तेज़ बुखार|तेज बुखार', re.I)),
    ('measured temperature', re.compile(r'thermometer|থার্মোমিটার|थर्मामीटर', re.I)),
    ('severe abdominal pain', re.compile(r'severe (?:abdominal|stomach|belly) pain|পেটে প্রচণ্ড ব্যথা|पेट में तेज़ दर्द', re.I)),
    ('dehydration', re.compile(r'urine|passing less|dry mouth|প্রস্রাব|पेशाब', re.I)),
    ('seizure', re.compile(r'seizure|fit\b|convuls|খিঁচুনি|दौरा|झटके', re.I)),
]

# Asked again for each symptom: "worse" for the cough is not "worse" for the headache
_PER_SYMPTOM = {"worsening"}


def topics_of(text: str) -> set[str]:
    return {name for name, rx in TOPICS if rx.search(text or "")}


def covered(question: str, asked: set[str]) -> bool:
    """True when every topic of ``question`` was asked about already (a question with no topics never is)."""
    t = topics_of(question)
    if not t or (len(t) == 1 and next(iter(t)) in _PER_SYMPTOM):
        return False
    return t <= asked
