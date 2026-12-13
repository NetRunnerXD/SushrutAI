"""Follow-up questions fit what the patient said: no belly-pain question for trouble swallowing, and so on."""
from __future__ import annotations

import asyncio
from datetime import date
from types import SimpleNamespace

from app.clinical import extract as ex
from app.clinical import interview as iv
from app.memory.context import MemoryContext
from app.models import FollowUpQuestion
from app.safety import clinical_safety as cs


class _FakeDB:
    def __init__(self):
        self.keys: list[str] = []

    async def get(self, *_a, **_k):
        return None

    async def scalars(self, *_a, **_k):
        return [SimpleNamespace(question_key=k) for k in self.keys]

    def add(self, row):
        if isinstance(row, FollowUpQuestion):
            self.keys.append(row.question_key)

    async def commit(self):
        pass


_CU = SimpleNamespace(id="u", cipher=SimpleNamespace(enc=lambda s: s, dec=lambda s: s))


def _interview(text: str, lang: str = "en", demographics: dict | None = None, steps: int = 8) -> list[dict]:
    e = ex.extract_deterministic(text, patient_id="p", encounter_id="e", language=lang, raw_transcript=text)
    saf = cs.evaluate_safety(text, lang=lang, extraction=e)
    mem = MemoryContext(long_term={"demographics": demographics or {}})
    db = _FakeDB()
    out = []
    for _ in range(steps):
        res = asyncio.run(iv.AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
            db, _CU, encounter_id="e", user_text=text, extraction=e, mem=mem, safety=saf, lang=lang,
            is_symptom_turn=bool(e.symptoms)))
        q = res.get("question")
        if not q:
            break
        out.append(q)
    return out


def _keys(text: str, lang: str = "en", demographics: dict | None = None) -> list[str]:
    return [q["question_key"] for q in _interview(text, lang, demographics)]


def _symptoms(text: str) -> list[str]:
    return [s.name for s in ex.extract_deterministic(text, patient_id="p", raw_transcript=text).symptoms]


def test_trouble_swallowing_is_a_complaint():
    for t in ("I have difficulty swallowing food", "difficultly swallowing food", "food gets stuck in my throat",
              "it hurts to swallow", "खाना निगलने में दिक्कत हो रही है", "খাবার গিলতে কষ্ট হচ্ছে", "nigalne me dikkat hai"):
        assert "difficulty swallowing" in _symptoms(t), t
    # Swallowing something harmful is poisoning, not a swallowing complaint
    assert "difficulty swallowing" not in _symptoms("My child swallowed kerosene 10 minutes ago")


def test_trouble_swallowing_gets_swallowing_questions_not_belly_location():
    for t, lang in (
        ("I have difficulty swallowing food, it doesn't go down to my stomach", "en"),
        ("खाना निगलने में दिक्कत हो रही है, पेट तक नहीं जाता", "hi"),
        ("খাবার গিলতে কষ্ট হচ্ছে, পেটে যাচ্ছে না", "bn"),
    ):
        k = _keys(t, lang)
        assert k[0] == "rf_dysphagia_alarm", (t, k)
        assert "dysphagia_solids_liquids" in k, (t, k)
        assert "gi_location_meals" not in k, (t, k)
        assert "rf_gi_dehydration_bleed" not in k, (t, k)


def test_general_questions_name_the_complaint():
    q = next(q for q in _interview("I have difficulty swallowing food") if q["question_key"] == "onset_duration")
    assert q["question"] == "Roughly when did the trouble swallowing first start, and was it sudden or gradual?"
    hi = next(q for q in _interview("खाना निगलने में दिक्कत हो रही है", "hi") if q["question_key"] == "onset_duration")
    assert hi["question"].startswith("निगलने में दिक्कत की शिकायत")


def test_vomiting_or_loose_motions_get_how_often_not_belly_location():
    v = _keys("vomiting since morning")
    assert "gi_location_meals" not in v
    assert "gi_frequency_fluids" in v and "rf_gi_dehydration_bleed" in v
    d = next(q for q in _interview("loose motions since yesterday") if q["question_key"] == "gi_frequency_fluids")
    assert d["question"].startswith("How many loose motions")
    assert "gi_location_meals" in _keys("stomach pain since 2 days")


def test_words_inside_other_words_do_not_start_a_stomach_interview():
    k = _keys("fever for 2 days and my appetite is low")
    assert "rf_gi_dehydration_bleed" not in k and "gi_location_meals" not in k
    assert not iv._any_in("i have no appetite", "pet")
    assert iv._any_in("pet me dard", "pet")
    # "spine" is not "spinning": back pain must not start the dizziness heart-and-lung screen
    assert "rf_chest_breath" not in _keys("pain in my spine when I bend")


def _dob(years: int) -> str:
    t = date.today()
    return date(t.year - years, 1, 1).isoformat()


def test_pregnancy_only_for_women_of_childbearing_age_with_belly_symptoms():
    woman = {"dob": _dob(28), "sex": "female", "name": "A"}
    assert "pregnancy_possible" in _keys("vomiting since morning", demographics=woman)
    assert "pregnancy_possible" in _keys("stomach pain since 2 days", demographics=woman)
    assert "pregnancy_possible" not in _keys("cough since 3 days", demographics=woman)
    assert "pregnancy_possible" not in _keys("vomiting since morning", demographics={**woman, "dob": _dob(60)})
    assert "pregnancy_possible" not in _keys("vomiting since morning", demographics={**woman, "sex": "male"})
    assert "pregnancy_possible" not in _keys("vomiting since morning")  # age and sex unknown: never guessed


def test_children_are_not_asked_about_smoking():
    child = {"dob": _dob(10), "sex": "male", "name": "A"}
    assert "profile_gap_smoking" not in _keys("cough for 3 days", demographics=child)


def test_swallowing_poison_is_still_an_emergency():
    t = "My child swallowed kerosene 10 minutes ago"
    e = ex.extract_deterministic(t, patient_id="p", raw_transcript=t)
    res = asyncio.run(iv.AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
        _FakeDB(), _CU, encounter_id="e", user_text=t, extraction=e, mem=MemoryContext(),
        safety=cs.evaluate_safety(t, lang="en", extraction=e), lang="en"))
    assert res["outcome"] == "URGENT_ESCALATION"
