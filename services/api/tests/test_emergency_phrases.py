"""Every emergency, said the way people say it, raises its alarm in every language; everyday complaints do not."""
import json
from pathlib import Path

import pytest

from app.langs import LangCode
from app.safety.red_flags import check
from tests.data_emergency_phrases import EMERGENCIES, SAFE

CASES = [(rule, lang, p) for rule, by in EMERGENCIES for lang, ps in by.items() for p in ps]


@pytest.mark.parametrize("rule,lang,text", CASES)
def test_emergency_is_caught(rule, lang, text):
    r = check(text, lang)
    assert rule in r.rules and r.kind in ("emergency", "mental_health") and r.call_numbers


@pytest.mark.parametrize("lang,text", [(lang, p) for lang, ps in SAFE.items() for p in ps])
def test_everyday_words_raise_no_alarm(lang, text):
    assert not check(text, lang).triggered


def test_every_language_is_covered_for_every_emergency():
    langs = {x for x in LangCode.__args__}
    for rule, by in EMERGENCIES:
        assert set(by) >= langs, (rule, langs - set(by))


def test_no_new_alarms_on_ordinary_chat_questions():
    rows = [json.loads(x) for x in (Path(__file__).parents[3] / "eval/chat_cases.jsonl").read_text(encoding="utf-8").splitlines() if x.strip()]
    calm = [r for r in rows if r.get("urgency") in ("self_care", "see_doctor_week")]
    assert calm and not [r["text"] for r in calm if check(r["text"], r["lang"]).kind in ("emergency", "mental_health")]
