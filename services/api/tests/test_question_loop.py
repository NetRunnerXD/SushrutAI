"""The assistant stays on the questioning side and never ends a turn (or the consultation) on a statement."""
from app.conversation.question_loop import ends_with_question, ensure_question_turn, next_stage_question


def test_statement_reply_gets_one_stage_question():
    out, q = ensure_question_turn("Rest and drink fluids.", stage="GUIDANCE_AND_RECOMMENDATIONS")
    assert ends_with_question(out) and q and out.count("?") == 1


def test_priority_question_replaces_models_trailing_question():
    out, q = ensure_question_turn("It may be acidity. Would you like diet tips?", priority_question="Is the pain after meals?")
    assert out.endswith("Is the pain after meals?") and out.count("?") == 1


def test_already_asking_is_left_alone_and_patient_goodbye_is_respected():
    assert ensure_question_turn("Is it dry or wet cough?")[1] is None
    out, q = ensure_question_turn("Take care, get well soon.", patient_closing=True)
    assert q is None and not ends_with_question(out)


def test_questions_follow_stages_and_do_not_repeat():
    first = next_stage_question("DIFFERENTIAL_ASSESSMENT")
    assert "test" in first.lower()
    nxt = next_stage_question("DIFFERENTIAL_ASSESSMENT", asked_texts=[first])
    assert nxt != first and nxt.endswith("?")  # moves on along the consultation path
    bn = next_stage_question("EMERGENCY_ESCALATION", lang="bn")
    assert "১০৮" in bn


def test_every_stage_ends_in_a_question_in_all_languages():
    from app.conversation.classification import Stage

    for st in Stage:
        for lang in ("en", "bn", "hi"):
            out, _ = ensure_question_turn("Okay.", stage=st.value, lang=lang)
            assert ends_with_question(out), (st, lang)


async def test_chat_reply_ends_with_question(client, guest):
    import json

    await client.post("/consents", json={"purposes": ["core_service", "history_storage"]}, headers=guest)
    sid = (await client.post("/chat/sessions", json={"lang": "en"}, headers=guest)).json()["id"]
    r = await client.post(f"/chat/sessions/{sid}/messages", json={"text": "Hi"}, headers=guest)
    ans = next(json.loads(b.split("data: ", 1)[1]) for b in r.text.split("\n\n") if b.startswith("event: answer"))
    assert ends_with_question(ans["reply"])
    stored = (await client.get(f"/chat/sessions/{sid}", headers=guest)).json()["messages"][-1]["content"]
    assert ends_with_question(stored)
