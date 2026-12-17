"""Questions about the person's own readings, answered from their record (app/llm/record_lookup.py)."""
from datetime import date, datetime

from app.llm import record_lookup as rl

TODAY = date(2026, 12, 17)
P = rl.Point
SUGAR = [P(datetime(2026, 12, 2), 142, "lab", title="Lab report"), P(datetime(2026, 11, 4), 128, "home"),
         P(datetime(2026, 10, 3), 131, "lab"), P(datetime(2026, 9, 6), 118, "home"),
         P(datetime(2026, 8, 12), 135, "lab"), P(datetime(2026, 3, 14), 156, "lab")]


def ask(text: str, focus: dict | None = None) -> rl.Ask | None:
    a = rl.parse(text, today=TODAY)
    return a if rl.wants_lookup(text, a, focus) else None


def step(text: str, focus: dict | None, points=SUGAR, measure="glucose_f"):
    a = rl.parse(text, today=TODAY)
    a.measure = a.measure if a.measure in rl.MEASURES else measure
    return rl.reading_card(a.measure, points, a, focus)


def test_measures_are_named():
    assert rl.find_measure("what was my fasting sugar") == "glucose_f"
    assert rl.find_measure("sugar after lunch") == "glucose_pp"
    assert rl.find_measure("my HbA1c") == "hba1c"
    assert rl.find_measure("glycated haemoglobin") == "hba1c"
    assert rl.find_measure("my haemoglobin") == "hb"
    assert rl.find_measure("LDL") == "ldl"
    assert rl.find_measure("my cholesterol") == "chol"
    assert rl.find_measure("my blood pressure") == "bp"
    assert rl.find_measure("my sugar") == "sugar"  # which sugar is asked when more than one kind is on record


def test_own_record_questions_are_looked_up():
    for q in ("what was my sugar reading?", "is my sugar normal?", "show my bp history", "what was my haemoglobin",
              "what was my hba1c in March 2026", "my last 3 readings of sugar", "what did the doctor give me last time?",
              "when did I start metformin?", "compare my cholesterol with last year"):
        assert ask(q) is not None, q


def test_general_questions_and_symptoms_are_not():
    for q in ("what is a normal sugar level", "how do I lower my BP?", "what should I eat for my sugar?",
              "I have fever since 2 days", "I feel pressure in my chest", "my sugar was 180 today",
              "why does sugar go up in the morning"):
        assert ask(q) is None, q


def test_follow_ups_need_a_card_before_them():
    focus = {"kind": "reading", "measure": "glucose_f", "at": "2026-12-02", "op": "latest"}
    for q in ("and before that?", "the highest one?", "was it better in March?", "same for my BP", "the time before that"):
        assert ask(q) is None, q
        assert ask(q, focus) is not None, q


def test_latest_reading_and_its_facts():
    card, ctx = step("what was my fasting sugar", None)
    assert card["kind"] == "reading" and card["index"] == 0
    assert card["points"][0] == {"at": "2026-12-02", "value": 142, "source": "lab", "status": "H", "title": "Lab report"}
    assert card["focus"] == {"kind": "reading", "measure": "glucose_f", "at": "2026-12-02", "op": "latest"}
    assert "2 Dec 2026: 142 mg/dL" in ctx and "normal range 70–99" in ctx
    assert "The reading before it was 4 Nov 2026: 128 mg/dL." in ctx


def test_before_that_steps_back_one_reading_each_time():
    card, _ = step("what was my fasting sugar", None)
    seen = []
    for _ in range(5):
        card, _ = step("and before that?", card["focus"])
        seen.append(card["points"][card["index"]]["at"])
    assert seen == ["2026-11-04", "2026-10-03", "2026-09-06", "2026-08-12", "2026-03-14"]
    card, ctx = step("before that?", card["focus"])
    assert card["edge"] == "oldest" and card["index"] == 5
    assert "nothing before it" in ctx


def test_newer_and_first_and_extremes():
    card, _ = step("before that", {"kind": "reading", "measure": "glucose_f", "at": "2026-11-04"})
    assert card["index"] == 2
    card, _ = step("and the one after that?", card["focus"])
    assert card["index"] == 1
    assert step("my first sugar reading", None)[0]["index"] == 5
    assert step("my highest fasting sugar", None)[0]["index"] == 5
    assert step("my lowest fasting sugar", None)[0]["index"] == 3


def test_month_and_compare():
    card, _ = step("what was my fasting sugar in October", None)
    assert card["index"] == 2
    card, ctx = step("was it better in March?", {"kind": "reading", "measure": "glucose_f", "at": "2026-12-02"})
    assert card["kind"] == "compare" and card["index"] == 0 and card["compare_index"] == 5
    assert "The change is -14 mg/dL" in ctx
    card, ctx = step("what was my fasting sugar in January", None)
    assert card["edge"] == "no_month" and "no reading from then" in ctx


def test_history_is_a_series():
    card, ctx = step("show my fasting sugar history", None)
    assert card["kind"] == "series" and len(card["points"]) == 6
    assert "chart" in ctx


def test_nothing_on_record_is_said_plainly():
    card, ctx = rl.reading_card("hb", [], rl.parse("what was my haemoglobin"), None)
    assert card["kind"] == "none"
    assert "no haemoglobin readings" in ctx.lower()


def test_blood_pressure_shows_both_numbers():
    bp = [P(datetime(2026, 12, 10), 138, "home", value2=88), P(datetime(2026, 11, 20), 126, "home", value2=82)]
    card, ctx = rl.reading_card("bp", bp, rl.parse("my bp"), None)
    assert card["points"][0]["value2"] == 88 and card["points"][0]["status"] == "H"
    assert "138/88 mmHg" in ctx


def test_which_sugar_question():
    card, ctx = rl.ask_card([{"measure": "glucose_f", "label": "Fasting sugar", "count": 3, "last": "2026-12-02"},
                             {"measure": "hba1c", "label": "HbA1c", "count": 2, "last": "2026-10-01"}])
    assert card["kind"] == "ask" and [o["measure"] for o in card["options"]] == ["glucose_f", "hba1c"]
    assert "which one they mean" in ctx


def test_prescriptions_step_back_too():
    rows = [rl.RxRow("b", datetime(2026, 11, 20), {"date": "2026-11-20", "doctor": {"name": "Dr. Rao"},
                                                   "medications": [{"name": "Metformin", "strength": "500 mg",
                                                                    "frequency": {"label": "twice a day"},
                                                                    "timing": "after_food", "duration_days": 30}]}),
            rl.RxRow("a", datetime(2026, 6, 2), {"medications": [{"name": "Telmisartan", "frequency_raw": "1-0-0"}]})]
    card, ctx = rl.rx_card(rows, rl.parse("what did the doctor give me last time?"), None)
    assert card["rx"]["meds"] == [{"name": "Metformin 500 mg", "how": "twice a day · after food", "days": 30}]
    assert card["rx"]["doctor"] == "Dr. Rao" and card["total"] == 2
    card, _ = rl.rx_card(rows, rl.parse("and the time before that?"), card["focus"])
    assert card["rx"]["id"] == "a" and card["index"] == 1
    card, ctx = rl.rx_card(rows, rl.parse("before that?"), card["focus"])
    assert card["edge"] == "oldest" and "already the oldest" in ctx


def test_focus_comes_from_the_last_answer_only():
    rec = {"record": {"focus": {"kind": "reading", "measure": "bp", "at": "2026-12-10"}}}
    assert rl.focus_from_history([{"role": "user", "content": "my bp"},
                                  {"role": "assistant", "content": "…", "structured": rec}])["measure"] == "bp"
    assert rl.focus_from_history([{"role": "assistant", "content": "…", "structured": rec},
                                  {"role": "user", "content": "i have a cold"},
                                  {"role": "assistant", "content": "…", "structured": {"kind": "symptoms"}}]) is None


def test_client_focus_is_cleaned():
    assert rl.clean_focus({"kind": "reading", "measure": "bp", "at": "2026-12-10", "x": "y"}) == \
        {"kind": "reading", "measure": "bp", "at": "2026-12-10"}
    assert rl.clean_focus({"measure": "drop table"}) is None
    assert rl.clean_focus("nope") is None
