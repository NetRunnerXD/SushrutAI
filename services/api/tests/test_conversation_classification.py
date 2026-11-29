"""Acceptance tests for the clinical conversation classifier (category · stage · response type)."""
import pytest

from app.conversation.classification import (
    Category,
    ResponseType,
    Stage,
    TurnContext,
    classify_assistant_reply,
    classify_patient_utterance,
    context_from_history,
    progress,
)

DIZZY = TurnContext(previous_stage="TARGETED_FOLLOW_UP", has_active_complaint=True, known_symptoms=["dizziness"])


@pytest.mark.parametrize("text,ctx,expected", [
    ("আমার মাথা ঘুরছে", TurnContext(), {Category.SYMPTOM_REPORTING}),
    ("মাথা ঘোরাটা সকালে বেশি হয়", DIZZY, {Category.SYMPTOM_REPORTING}),
    ("এর কারণ কী হতে পারে?", DIZZY, {Category.POSSIBLE_CONDITIONS}),
    ("আর কী কী জানতে হবে?", DIZZY, {Category.CLINICAL_QUESTIONING}),
    ("আমার কী কী পরীক্ষা করানো উচিত?", DIZZY, {Category.TESTS_INVESTIGATIONS}),
    ("এই ওষুধ খেলে কি মাথা ঘুরতে পারে?", DIZZY, {Category.TREATMENT_MEDICATION}),
    ("আমার ডায়াবেটিস আছে", DIZZY, {Category.PATIENT_HISTORY}),
    ("আমার কি এখন হাসপাতালে যাওয়া উচিত?", DIZZY, {Category.MEDICAL_GUIDANCE, Category.EMERGENCY_ASSESSMENT}),
    ("বুক ব্যথা হচ্ছে, শ্বাস নিতে কষ্ট হচ্ছে", DIZZY, {Category.EMERGENCY_ASSESSMENT}),
    ("রক্তচাপ কমে গেলে কী হয়?", DIZZY, {Category.PATIENT_EDUCATION}),
    ("এখন পর্যন্ত আমার কী কী সমস্যা পাওয়া গেছে?", DIZZY, {Category.CONSULTATION_SUMMARY}),
    ("আগের কথাটা ভুল বলেছি", DIZZY, {Category.CORRECTION}),
    # Rule 1: context matters — a tests question inside a dizziness consultation is about tests
    ("আর কী কী পরীক্ষা করতে হবে?", DIZZY, {Category.TESTS_INVESTIGATIONS}),
    # Rule 2: intent
    ("এটা কি হার্টের সমস্যার জন্য হতে পারে?", DIZZY, {Category.POSSIBLE_CONDITIONS}),
    ("আমার কী করা উচিত?", DIZZY, {Category.MEDICAL_GUIDANCE}),
    ("এই ওষুধটা খেলে মাথা ঘোরে কেন?", DIZZY, {Category.TREATMENT_MEDICATION}),
    # English / Hindi / code-switched
    ("I have had a headache for 3 days", TurnContext(), {Category.SYMPTOM_REPORTING}),
    ("What tests should I get?", DIZZY, {Category.TESTS_INVESTIGATIONS}),
    ("मुझे चक्कर आ रहे हैं", TurnContext(), {Category.SYMPTOM_REPORTING}),
    ("আমার BP medicine খাওয়ার পর মাথা ঘোরে কেন?", DIZZY, {Category.TREATMENT_MEDICATION}),
    ("Is protein good for muscle building?", TurnContext(), {Category.PATIENT_EDUCATION}),
])
def test_acceptance_table(text, ctx, expected):
    c = classify_patient_utterance(text, ctx)
    assert Category(c.primary_category) in expected, (text, c.primary_category, c.reasons)


def test_emergency_overrides_routine_flow_midway():
    c = classify_patient_utterance("chest pain and I cannot breathe properly", DIZZY)
    assert c.primary_category == Category.EMERGENCY_ASSESSMENT.value
    assert c.consultation_stage == Stage.EMERGENCY_ESCALATION.value and c.safety_level == "EMERGENCY"
    a = classify_assistant_reply("Call 108 now.", patient=c, red_flag=True)
    assert a.response_type == ResponseType.EMERGENCY_INSTRUCTION.value


def test_multiple_categories_symptom_plus_cause_question():
    c = classify_patient_utterance("I have chest discomfort after meals, could it be gastric?", DIZZY)
    cats = {c.primary_category, *c.secondary_categories}
    assert Category.POSSIBLE_CONDITIONS.value in cats and Category.SYMPTOM_REPORTING.value in cats


def test_ai_reply_explains_condition_and_asks_followup():
    p = classify_patient_utterance("বেশিরভাগ সময় সকালে ঘুম থেকে উঠে দাঁড়ালে হয়।", DIZZY)
    a = classify_assistant_reply(
        "Feeling dizzy on standing can be related to a drop in blood pressure. Have you ever had your BP measured?",
        patient=p, kind="symptoms",
        structured={"possible_conditions": [{"name_en": "Orthostatic hypotension", "name": "low blood pressure on standing"}]},
        followup={"dimension": "associated", "question": "Have you ever had your BP measured?"},
        ctx=DIZZY,
    )
    assert a.primary_category in (Category.CLINICAL_QUESTIONING.value, Category.FURTHER_QUESTIONING.value)
    assert Category.POSSIBLE_CONDITIONS.value in a.secondary_categories
    assert a.response_type == ResponseType.FOLLOW_UP_QUESTION.value


def test_nutrition_is_not_the_default_for_clinical_answers():
    p = classify_patient_utterance("I have loose motions since yesterday", TurnContext())
    a = classify_assistant_reply("Drink ORS and eat light food like khichdi. How many times today?", patient=p,
                                 kind="symptoms", followup={"dimension": "frequency"})
    assert a.primary_category != Category.PATIENT_EDUCATION.value
    # General nutrition with no complaint IS education
    p2 = classify_patient_utterance("What is a healthy breakfast?", TurnContext())
    a2 = classify_assistant_reply("Poha with vegetables …", patient=p2, kind="nutrition")
    assert a2.primary_category == Category.PATIENT_EDUCATION.value


def test_conversation_moves_through_five_categories_and_back():
    hist: list[dict] = []
    turns = [
        "আমার কয়েকদিন ধরে মাথা ঘুরছে।",
        "আমার ডায়াবেটিস আছে",
        "এর কারণ কী হতে পারে?",
        "আমার কী কী পরীক্ষা করানো উচিত?",
        "আগের কথাটা ভুল বলেছি, আসলে এক মাস ধরে",
        "এখন পর্যন্ত আমার কী কী সমস্যা পাওয়া গেছে?",
    ]
    cats, stages = [], []
    for t in turns:
        c = classify_patient_utterance(t, context_from_history(hist))
        cats.append(c.primary_category)
        stages.append(c.consultation_stage)
        hist.append({"role": "user", "content": t, "classification": c.as_dict()})
        hist.append({"role": "assistant", "content": "ok.", "classification": {"consultation_stage": c.consultation_stage}})
    assert len(set(cats)) >= 5, cats
    assert stages[4] == Stage.ASSESSMENT_REVIEW.value  # correction moves the consultation back
    pr = progress([h["classification"] for h in hist])
    assert pr["active"] == Stage.CONSULTATION_SUMMARY.value and len(pr["visited"]) >= 5


def test_questions_become_further_questioning_only_after_an_assessment():
    p = classify_patient_utterance("I have had a cough for 3 weeks with wheezing", TurnContext())
    first = classify_assistant_reply(
        "A cough this long with wheezing can be related to airway irritation. Is it dry or with phlegm?", patient=p,
        kind="symptoms", structured={"possible_conditions": [{"name_en": "Asthma"}]}, followup={"dimension": "character"})
    assert first.primary_category == Category.CLINICAL_QUESTIONING.value
    hist = [{"role": "user", "content": "cough", "classification": p.as_dict()},
            {"role": "assistant", "content": "…?", "classification": first.as_dict()}]
    p2 = classify_patient_utterance("Oh no. Wait. It is actually 1 month. Not 3 weeks.", context_from_history(hist))
    assert p2.primary_category == Category.CORRECTION.value
    second = classify_assistant_reply("Thanks for clarifying. May I ask your age?", patient=p2, kind="symptoms",
                                      followup={"dimension": "profile_gap"}, ctx=context_from_history(hist))
    assert second.consultation_stage == Stage.ASSESSMENT_REVIEW.value


def test_new_symptom_after_assessment_reopens_collection():
    ctx = TurnContext(previous_stage="DIFFERENTIAL_ASSESSMENT", has_active_complaint=True,
                      assessment_given=True, known_symptoms=["dizziness"])
    c = classify_patient_utterance("I also have chest tightness sometimes", ctx, symptoms=["chest tightness"])
    assert c.primary_category == Category.SYMPTOM_REPORTING.value
    assert c.consultation_stage == Stage.SYMPTOM_COLLECTION.value


def test_answers_to_pending_question_keep_its_stage():
    hist = [
        {"role": "user", "content": "আমার মাথা ঘুরছে", "classification": {"primary_category": "SYMPTOM_REPORTING",
                                                                          "consultation_stage": "SYMPTOM_COLLECTION",
                                                                          "related_symptoms": ["dizziness"]}},
        {"role": "assistant", "content": "দাঁড়ানোর পর কি চোখের সামনে অন্ধকার লাগে?",
         "classification": {"consultation_stage": "TARGETED_FOLLOW_UP", "question_dimension": "associated"}},
    ]
    c = classify_patient_utterance("হ্যাঁ, মাঝে মাঝে চোখে অন্ধকার দেখি।", context_from_history(hist))
    assert c.primary_category == Category.SYMPTOM_REPORTING.value
    assert c.consultation_stage == Stage.TARGETED_FOLLOW_UP.value
    assert c.response_type == ResponseType.ADDITIONAL_SYMPTOM_INFORMATION.value


def test_answer_to_followup_field_in_text_chat_is_symptom_detail():
    """Seen in the app: the follow-up question is a separate field, so the reply text does not end in '?'."""
    hist = [
        {"role": "user", "content": "আমার কয়েকদিন ধরে মাথা ঘুরছে।",
         "classification": {"primary_category": "SYMPTOM_REPORTING", "consultation_stage": "SYMPTOM_COLLECTION",
                            "related_symptoms": ["dizziness"]}},
        {"role": "assistant", "content": "গত কয়েক দিন ধরে আপনার মাথা ঘুরছে শুনে দুঃখিত।",
         "classification": {"primary_category": "CLINICAL_QUESTIONING", "consultation_stage": "TARGETED_FOLLOW_UP",
                            "response_type": "FOLLOW_UP_QUESTION", "question_dimension": "associated"}},
    ]
    c = classify_patient_utterance("না, বেশিরভাগ সময় সকালে ঘুম থেকে উঠে দাঁড়ালে হয়।", context_from_history(hist))
    assert c.primary_category == Category.SYMPTOM_REPORTING.value, c.reasons
    assert c.consultation_stage == Stage.TARGETED_FOLLOW_UP.value


def test_general_health_intent_tag_does_not_hide_a_pending_clinical_question():
    """Seen in the app: upstream tagged a symptom-detail turn 'general_health'; the reply still asks a clinical question."""
    hist = [{"role": "user", "content": "আমার মাথা ঘুরছে",
             "classification": {"primary_category": "SYMPTOM_REPORTING", "related_symptoms": ["dizziness"],
                                "consultation_stage": "SYMPTOM_COLLECTION"}}]
    ctx = context_from_history(hist)
    p = classify_patient_utterance("বেশিরভাগ সময় সকালে দাঁড়ালে হয়।", ctx)
    a = classify_assistant_reply("Thanks — that helps.", patient=p, kind="general_health",
                                 followup={"dimension": "associated", "question": "Does your vision go dark?"}, ctx=ctx)
    assert a.primary_category in (Category.CLINICAL_QUESTIONING.value, Category.FURTHER_QUESTIONING.value)
    assert a.response_type == ResponseType.FOLLOW_UP_QUESTION.value


def test_unrelated_general_question_mid_consultation_does_not_move_stage():
    c = classify_patient_utterance("What are the benefits of vitamin D?", DIZZY)
    assert c.primary_category == Category.PATIENT_EDUCATION.value
    assert c.consultation_stage == DIZZY.previous_stage


async def test_chat_stream_returns_and_persists_classification(client, guest):
    import json as _json

    await client.post("/consents", json={"purposes": ["core_service", "history_storage"]}, headers=guest)
    sid = (await client.post("/chat/sessions", json={"lang": "en"}, headers=guest)).json()["id"]
    r = await client.post(f"/chat/sessions/{sid}/messages", json={"text": "Hi"}, headers=guest)
    ev = {}
    for block in r.text.split("\n\n"):
        if block.startswith("event:"):
            ev[block.split("\n")[0][7:]] = _json.loads(block.split("data: ", 1)[1])
    cls = ev["answer"]["classification"]
    assert cls["patient"]["primary_category"] == "CONVERSATION"
    assert cls["assistant"]["response_type"] == "GREETING"
    assert cls["progress"]["active"] == "GREETING_AND_ONBOARDING"
    msgs = (await client.get(f"/chat/sessions/{sid}", headers=guest)).json()["messages"]
    assert [m["classification"]["speaker"] for m in msgs] == ["patient", "assistant"]


def test_only_enum_values_and_no_numeric_confidence():
    c = classify_patient_utterance("hmm", TurnContext())
    assert c.primary_category in {e.value for e in Category}
    assert c.confidence in ("high", "medium", "low")
    d = c.as_dict("bn")
    assert d["labels"]["primary_category"] and d["classification_version"]
