"""Guided consultation: the engine's plan, answers and summary, and the API that stores it encrypted."""
from app.clinical import guided


def _flow():
    st = guided.start("I've had a fever for 3 days and a dry cough.")
    keys = [guided.pending(st)]
    st = guided.answer(st, "safety", values=["none"])
    keys.append(guided.pending(st))
    st = guided.answer(st, "cough_blood", values=["no"])
    keys.append(guided.pending(st))
    st = guided.answer(st, "temperature", number=101)
    keys.append(guided.pending(st))
    st = guided.answer(st, "breathing", values=["night"])
    keys.append(guided.pending(st))
    st = guided.answer(st, "age", values=["18-40"])
    return st, keys


def test_fever_and_dry_cough_asks_the_video_questions_in_order():
    st, keys = _flow()
    assert keys == ["safety", "cough_blood", "temperature", "breathing", "age"]
    assert st["title"] == "Fever and dry cough"
    assert st["status"] == "done"


def test_safety_check_lists_fever_danger_signs_first():
    st = guided.start("I've had a fever for 3 days and a dry cough.")
    q = st["turns"][-1]["question"]
    assert [o["label"] for o in q["options"]] == ["Severe headache", "Stiff neck", "Skin rash", "Bleeding gums", "None of these"]
    assert q["text"] == "With the fever, do you have any of these?"
    assert st["turns"][-1]["lead"] == "I'm sorry you're unwell. First, a quick safety check."


def test_notes_fill_in_and_merge():
    st, _ = _flow()
    notes = {n["label"]: n["value"] for n in st["notes"]}
    assert notes["Main problem"] == "Fever, 3 days"
    assert notes["Cough"] == "Dry, no blood"
    assert notes["Danger signs"] == "None"
    assert notes["Temperature"] == "101°F"
    assert notes["Breathing"] == "Worse at night"
    assert notes["Age"] == "18 to 40"


def test_reflections_follow_the_answers():
    st, _ = _flow()
    leads = [t.get("lead") for t in st["turns"] if t["role"] == "assistant"]
    assert "A dry cough without blood helps narrow this down." in leads
    assert "101°F is a moderate fever." in leads
    assert "That can mean your airways are more sensitive." in leads


def test_summary_has_causes_doctor_tests_and_care():
    st, _ = _flow()
    s = st["summary"]
    assert [c["name"] for c in s["conditions"]] == ["Viral bronchitis", "Upper respiratory infection", "Atypical pneumonia"]
    assert s["doctor"]["timing"] == "within a week"
    names = [t["name"] for t in s["tests"]]
    assert {"Blood count", "Dengue", "Malaria", "Typhoid"} <= set(names)
    assert s["until_then"] == ["Drink plenty of fluids", "Avoid cold drinks", "Rest, and check your temperature"]
    assert s["sooner"] == "Breathing gets hard, you have chest pain, or the fever goes above 103°F."
    assert s["asked"] == 5


def test_spoken_answers_are_matched_to_the_options():
    st = guided.start("I've had a fever for 3 days and a dry cough.")
    st = guided.answer(st, "safety", text="no, none of those")
    assert st["answers"]["safety"]["values"] == ["none"]
    st = guided.answer(st, "cough_blood", text="no blood at all")
    st = guided.answer(st, "temperature", text="it was 38.5 degrees")
    assert st["answers"]["temperature"]["label"] == "101.3°F"
    st = guided.answer(st, "breathing", text="it gets worse at night")
    assert st["answers"]["breathing"]["values"] == ["night"]


def test_unmatched_words_are_noted_and_the_question_asked_again():
    st = guided.start("I have a fever")
    st = guided.answer(st, "safety", values=["none"])
    key = guided.pending(st)
    st = guided.answer(st, key, text="I also have a headache")
    assert guided.pending(st) == key
    assert "headache" in st["symptoms"]
    assert st["turns"][-1]["lead"] == "Thanks, I've noted that."


def test_duration_answer_updates_the_main_problem():
    st = guided.start("I have a fever")
    st = guided.answer(st, "safety", values=["none"])
    st = guided.answer(st, "duration", text="for 2 days")
    assert st["notes"][0]["value"] == "Fever, 2–3 days"


def test_a_danger_sign_stops_the_questions():
    st = guided.start("I've had a fever for 3 days and a dry cough.")
    st = guided.answer(st, "safety", values=["d1"])  # stiff neck
    assert st["status"] == "emergency"
    assert st["emergency"]["kind"] == "emergency"
    assert "108" in st["emergency"]["call_numbers"]
    assert guided.pending(st) is None
    stages = {x["key"]: x for x in guided.view(st, "c")["stages"]}
    assert stages["safety"]["fill"] == 1 and stages["details"]["fill"] == 0 and stages["summary"]["state"] == "active"


def test_urgent_sign_gives_a_same_day_summary():
    st = guided.start("I've had a fever for 3 days and a dry cough.")
    st = guided.answer(st, "safety", values=["d3"])  # bleeding gums -> dengue warning (urgent)
    assert st["status"] == "done"
    assert st["emergency"]["kind"] == "urgent"
    assert st["summary"]["doctor"]["timing"] == "today"


def test_emergency_words_in_the_opening_skip_the_questions():
    st = guided.start("crushing chest pain spreading to my left arm and sweating")
    assert st["status"] == "emergency"


def test_known_age_is_not_asked():
    st = guided.start("I've had a fever for 3 days and a dry cough.", age_years=34)
    assert "age" not in st["plan"]


def test_view_reports_stages_and_still_to_ask():
    st = guided.start("I've had a fever for 3 days and a dry cough.")
    v = guided.view(st, "c1")
    assert [s["key"] for s in v["stages"]] == ["symptoms", "safety", "details", "about", "summary"]
    assert v["stage"] == "safety"
    assert [s["label"] for s in v["still_to_ask"]] == ["Danger signs", "Cough details", "How high the fever is",
                                                        "Breathing and wheezing", "Your age"]
    st = guided.answer(st, "safety", values=["none"])
    v = guided.view(st, "c1")
    assert v["stages"][1]["state"] == "done" and v["stage"] == "details"


def test_wrong_question_key_is_refused():
    st = guided.start("I have a headache")
    try:
        guided.answer(st, "temperature", number=100)
    except ValueError:
        return
    raise AssertionError("answer to a question that isn't waiting should fail")


async def test_api_runs_a_consultation_and_saves_it(client, guest):
    r = await client.post("/consultations/guided", json={"text": "I've had a fever for 3 days and a dry cough."}, headers=guest)
    assert r.status_code == 201, r.text
    v = r.json()
    cid = v["id"]
    assert v["pending"] == "safety"
    for body in ({"key": "safety", "values": ["none"]}, {"key": "cough_blood", "values": ["no"]},
                 {"key": "temperature", "number": 101}, {"key": "breathing", "values": ["night"]},
                 {"key": "age", "values": ["18-40"]}):
        r = await client.post(f"/consultations/guided/{cid}/answer", json=body, headers=guest)
        assert r.status_code == 200, r.text
    v = r.json()
    assert v["status"] == "done" and v["summary"]["conditions"][0]["name"] == "Viral bronchitis"
    # resumable, and stored encrypted (the complaint is not readable in the row)
    assert (await client.get(f"/consultations/guided/{cid}", headers=guest)).json()["summary"] is not None
    from app.db import SessionLocal
    from app.models import GuidedConsultation
    async with SessionLocal() as db:
        row = await db.get(GuidedConsultation, cid)
        assert b"fever" not in row.state_enc
    r = await client.post(f"/consultations/guided/{cid}/save", headers=guest)
    assert r.status_code == 200 and r.json()["saved"]
    again = await client.post(f"/consultations/guided/{cid}/save", headers=guest)
    assert again.json()["encounter_id"] == r.json()["encounter_id"]
    encs = (await client.get("/clinical/encounters", headers=guest)).json()["encounters"]
    assert any(e["id"] == r.json()["encounter_id"] and "Viral bronchitis" in (e["summary"] or "") for e in encs)
    ics = await client.get(f"/consultations/guided/{cid}/reminder.ics", headers=guest)
    assert ics.status_code == 200 and "BEGIN:VEVENT" in ics.text


async def test_api_keeps_consultations_private(client, guest):
    r = await client.post("/consultations/guided", json={"text": "I have a headache"}, headers=guest)
    cid = r.json()["id"]
    other = await client.post("/auth/guest")
    h = {"Authorization": f"Bearer {other.json()['access_token']}"}
    await client.post("/consents", json={"purposes": ["core_service"]}, headers=h)
    assert (await client.get(f"/consultations/guided/{cid}", headers=h)).status_code == 404
    bad = await client.post(f"/consultations/guided/{cid}/answer", json={"key": "age", "values": ["u18"]}, headers=guest)
    assert bad.status_code == 409
