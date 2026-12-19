"""An emergency is answered at once, in the person's language, whether or not an AI can be reached."""
import json

import pytest

from app.safety.precheck import precheck
from app.safety.vital_alerts import said_readings


def events(r):
    return [(e.split("\n")[0][7:], json.loads(e.split("data: ", 1)[1])) for e in r.text.split("\n\n") if e.startswith("event:")]


async def ask(client, h, text, lang):
    sid = (await client.post("/chat/sessions", json={"lang": lang}, headers=h)).json()["id"]
    return sid, events(await client.post(f"/chat/sessions/{sid}/messages", json={"text": text, "lang": lang}, headers=h))


@pytest.mark.parametrize("text,lang,word", [
    ("mere bete ko daura pad raha hai", "hi", "108"), ("My sugar is 45 and I feel shaky", "en", "sugar"),
    ("எனக்கு நெஞ்சு வலிக்கிறது", "ta", "108"), ("I want to end my life", "en", "14416")])
async def test_warning_comes_first_and_the_answer_survives_without_ai(client, guest, text, lang, word):
    sid, ev = await ask(client, guest, text, lang)   # the test server has no AI at all
    names = [n for n, _ in ev]
    assert names.index("red_flag") < names.index("answer") and "error" not in names and names.count("red_flag") == 1
    reply = dict(ev)["answer"]["reply"]
    assert word in reply
    saved = (await client.get(f"/chat/sessions/{sid}", headers=guest)).json()
    assert [m["role"] for m in saved["messages"]] == ["user", "assistant"]


async def test_an_ordinary_question_without_ai_still_says_so(client, guest):
    _, ev = await ask(client, guest, "I have a mild headache", "en")
    assert "red_flag" not in [n for n, _ in ev] and "error" in [n for n, _ in ev]


@pytest.mark.parametrize("text,lang,code,kind", [
    ("My sugar is 45 and I feel shaky", "en", "sugar_very_low", "urgent"), ("sugar 48 aa rahi hai", "hi", "sugar_very_low", "urgent"),
    ("शुगर 45 है", "hi", "sugar_very_low", "urgent"), ("আমার সুগার ৪৫", "bn", "sugar_very_low", "urgent"), ("என் சர்க்கரை 380", "ta", "sugar_very_high", "urgent"),
    ("నా షుగర్ 42 ఉంది", "te", "sugar_very_low", "urgent"), ("my bp is 150/125", "en", "bp_very_high", "emergency"), ("ಬಿಪಿ 190/110", "kn", "bp_very_high", "emergency"),
    ("oxygen is 84", "en", "oxygen_low", "emergency"), ("ఆక్సిజన్ 82", "te", "oxygen_low", "emergency"), ("fever 104.5 F", "en", "fever_very_high", "urgent"), ("my pulse is 145", "en", "pulse_very_high", "urgent")])
def test_dangerous_numbers(text, lang, code, kind):
    r = precheck(text, lang=lang)
    assert code in r.rules and r.kind == kind and r.messages


@pytest.mark.parametrize("text", ["sugar for 45 days", "I have had sugar since 45 years", "sugar 110 and bp 128/82", "What does a sugar of 45 mean?", "take glucose 45 mg",
                                  "I am 45 and have sugar", "my oxygen is 98", "normal sugar should be under 100", "blood pressure since 180 days", "I feel fine"])
def test_numbers_that_are_not_danger(text):
    assert not precheck(text).triggered, precheck(text)


def test_readings_in_other_digits():
    assert said_readings("সুগার ৪৫") == {"glucose_r": 45} and said_readings("बीपी १९०/११०") == {"bp_sys": 190, "bp_dia": 110}


def test_messages_match_the_health_tab():
    from pathlib import Path
    web = Path(__file__).parents[3] / "apps/web/lib/mt"
    ours = json.loads((Path(__file__).parents[1] / "app/safety/vital_messages.json").read_text(encoding="utf-8"))
    for f in web.glob("*.json"):
        assert json.loads(f.read_text(encoding="utf-8"))["htab"]["danger"] == ours[f.stem], f.stem
