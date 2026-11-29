"""Gemini Live setup, transcript events, and the emergency gate. No network."""
import json

from app.speech.gemini_live import (
    emergency_for, emergency_turn, parse_server_message, resolve_model, setup_message, tool_response,
)


def test_each_live_mode_picks_its_model(monkeypatch):
    from app.config import get_settings
    s = get_settings()
    monkeypatch.setattr(s, "gemini_transcribe_live_model", "gemini-3.5-transcribe-live")
    monkeypatch.setattr(s, "gemini_translate_live_model", "gemini-3.5-live-translate-preview")
    monkeypatch.setattr(s, "gemini_live_model", "gemini-3.8-live")
    monkeypatch.setattr(s, "gemini_flash_live_model", "gemini-3.1-flash-live-preview")
    assert resolve_model("transcribe") == "gemini-3.5-transcribe-live"
    assert resolve_model("translate") == "gemini-3.5-live-translate-preview"
    assert resolve_model("talk") == "gemini-3.8-live"
    assert resolve_model("talk", "flash") == "gemini-3.1-flash-live-preview"


def test_setup_frames_match_the_live_api_shape():
    tr = setup_message("transcribe", "gemini-3.5-transcribe-live", lang="hi")
    assert tr["setup"]["model"] == "models/gemini-3.5-transcribe-live"
    assert tr["setup"]["generationConfig"]["responseModalities"] == ["TEXT"]
    assert tr["setup"]["inputAudioTranscription"]["languageCodes"] == ["hi-IN"]

    tl = setup_message("translate", "gemini-3.5-live-translate-preview", target_lang="hi")
    assert tl["setup"]["generationConfig"]["translationConfig"]["targetLanguageCode"] == "hi"
    assert "outputAudioTranscription" in tl["setup"]

    talk = setup_message("talk", "gemini-3.8-live")
    names = talk["setup"]["tools"][0]["functionDeclarations"][0]["name"]
    assert names == "answer_health_question"
    assert talk["setup"]["generationConfig"]["responseModalities"] == ["AUDIO"]

    flash = setup_message("talk", "gemini-3.1-flash-live-preview", lang="bn")
    assert flash["setup"]["model"].endswith("gemini-3.1-flash-live-preview")
    assert flash["setup"]["inputAudioTranscription"]["languageCodes"] == ["bn-IN"]
    assert "Bengali" in flash["setup"]["systemInstruction"]["parts"][0]["text"]


def test_parse_interim_final_audio_and_tool_call():
    events = parse_server_message({"setupComplete": {}})
    assert events[0].json == {"type": "ready"}
    events = parse_server_message({"serverContent": {
        "interimInputTranscription": {"text": "chest"},
        "inputTranscription": {"text": "chest pain"},
        "outputTranscription": {"text": "सीने में दर्द"},
        "modelTurn": {"parts": [{"inlineData": {"data": "YWI="}}]},
    }})
    kinds = [e.json["type"] for e in events if e.json]
    assert kinds == ["interim", "final", "input_transcript", "output_transcript"]
    assert events[-1].audio == b"ab"
    tool = parse_server_message({"toolCall": {"functionCalls": [
        {"id": "c1", "name": "answer_health_question", "args": {"question": "what is fever"}}]}})
    assert tool[0].json["question"] == "what is fever"
    body = json.loads(tool_response("c1", "answer_health_question", "Rest and fluids."))
    assert body["toolResponse"]["functionResponses"][0]["response"]["result"] == "Rest and fluids."


def test_spoken_question_is_answered_in_english_then_translated_back():
    from app.llm.orchestrator import english_pivot
    assert english_pivot(True, "gemini_fast", "bn", "I have a fever", "আমার জ্বর")
    assert english_pivot(True, "balanced", "hi", "fever since morning", "सुबह से बुखार")
    assert not english_pivot(True, "gemini_fast", "en", "I have a fever", "I have a fever")
    assert not english_pivot(False, "gemini_fast", "bn", "I have a fever", "আমার জ্বর")
    assert english_pivot(False, "balanced", "bn", "I have a fever", "আমার জ্বর")


def test_transcript_keeps_the_detected_language():
    events = parse_server_message({"serverContent": {"inputTranscription": {
        "text": "আমার জ্বর", "languageCode": "bn-IN"}}})
    final = next(e.json for e in events if e.json and e.json["type"] == "final")
    assert final["lang"] == "bn" and final["text"] == "আমার জ্বর"


def test_emergency_transcript_blocks_the_answer_tool():
    flag = emergency_for("I have chest pain and sweating", "en")
    assert flag and flag["skip_tool"] and "108" in flag["text"]
    assert emergency_for("what is a balanced diet", "en") is None
    spoken = json.loads(emergency_turn(flag["text"]))
    assert "108" in spoken["clientContent"]["turns"][0]["parts"][0]["text"]


async def test_checked_answer_full_returns_structured_payload(monkeypatch):
    from types import SimpleNamespace
    from app.speech import gemini_live as gl
    import app.llm.orchestrator as orch
    import app.security.auth as auth
    import app.security.settings as settings

    async def fake_auth(token, db, x_profile_id=None):
        return SimpleNamespace(id="u1", account_id="a1")

    async def fake_cloud(db, account_id, purpose):
        return False

    async def fake_row(db, account_id):
        return SimpleNamespace(model_pref="balanced")

    async def fake_answer(db, cu, text, **kwargs):
        assert kwargs.get("use_record") is False
        return SimpleNamespace(
            reply="আপনার কি ২ দিন ধরে জ্বর আছে?",
            structured={"kind": "clarify", "clarify": {"question": "আপনার কি ২ দিন ধরে জ্বর আছে?", "options": []}},
            citations=[],
            disclaimer="Not a diagnosis.",
            red_flag={"triggered": False},
            provider="ollama",
            model="medgemma:4b",
            tier="L",
            speed="fast",
            latency_ms=120,
            kind="clarify",
        )

    monkeypatch.setattr(auth, "authenticate_token", fake_auth)
    monkeypatch.setattr(settings, "cloud_allowed", fake_cloud)
    monkeypatch.setattr(settings, "get_settings_row", fake_row)
    monkeypatch.setattr(orch, "answer", fake_answer)

    out = await gl.checked_answer_full("tok", None, "আমার জ্বর", "bn")
    assert out["reply"] == "আপনার কি ২ দিন ধরে জ্বর আছে?"
    assert out["structured"]["kind"] == "clarify"
    assert out["kind"] == "clarify"
    assert out["model"] == "medgemma:4b"


async def test_checked_answer_full_includes_clinical_routing_and_investigations(monkeypatch, client, guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.db import SessionLocal
    from app.models import User
    from app.speech import gemini_live as gl
    import app.llm.orchestrator as orch
    import app.security.auth as auth
    import app.security.settings as settings

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        uid = u.id

    async def fake_auth(token, db, x_profile_id=None):
        return SimpleNamespace(
            id=uid, account_id="a1",
            user=SimpleNamespace(preferred_lang="en"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )

    async def fake_cloud(db, account_id, purpose):
        return False

    async def fake_row(db, account_id):
        return SimpleNamespace(model_pref="balanced")

    async def fake_answer(db, cu, text, **kwargs):
        return SimpleNamespace(
            reply="Please get evaluated for your knee pain.",
            english="fall and knee pain with swelling for 10 days",
            structured={"kind": "symptoms", "possible_conditions": [], "suggested_tests": [], "specialist": ""},
            citations=[],
            disclaimer="Not a diagnosis.",
            red_flag={"triggered": False},
            provider="ollama",
            model="medgemma:4b",
            tier="L",
            speed="fast",
            latency_ms=120,
            kind="symptoms",
        )

    monkeypatch.setattr(auth, "authenticate_token", fake_auth)
    monkeypatch.setattr(settings, "cloud_allowed", fake_cloud)
    monkeypatch.setattr(settings, "get_settings_row", fake_row)
    monkeypatch.setattr(orch, "answer", fake_answer)

    out = await gl.checked_answer_full("tok", None, "fall and knee pain with swelling for 10 days, cannot walk", "en")
    assert out["clinical"] is not None
    assert out["clinical"]["specialist_routing"]["qualification_tier"] == "md_ms_dnb"
    assert "Orthopaedics" in out["clinical"]["specialist_routing"]["recommended_title"]
    assert len(out["clinical"]["investigations"]) >= 1

    # Passing account_id bypasses JWT expiry on long-lived WebSocket sessions
    monkeypatch.setattr(auth, "resolve_current_user", lambda uid, db, x_profile_id=None: fake_auth("expired", db))
    out2 = await gl.checked_answer_full("expired.jwt.token", None, "knee pain", "en", account_id=uid)
    assert out2["reply"].startswith("Please get evaluated for your knee pain.")


async def test_talk_live_preserves_history_and_edit_replace(monkeypatch, guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.db import SessionLocal
    from app.llm import orchestrator as orch
    from app.models import ChatSession, Message, User
    from app.security import auth, settings
    from app.speech import gemini_live as gl

    msg = gl.setup_message("talk", "gemini-2.5-flash-live", lang="en", context_summary="Patient: I have fever")
    sys_text = msg["setup"]["systemInstruction"]["parts"][0]["text"]
    assert "Patient: I have fever" in sys_text

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        uid = u.id
        sid = "live-ctx-session-1"
        if await db.get(ChatSession, sid) is None:
            db.add(ChatSession(id=sid, user_id=uid, lang="en", channel="voice"))
            await db.flush()
        db.add(Message(session_id=sid, role="user", content_enc=b"I have fever", lang="en"))
        db.add(Message(session_id=sid, role="assistant", content_enc=b"How long?", lang="en"))
        db.add(Message(session_id=sid, role="user", content_enc=b"old unedited question", lang="en"))
        db.add(Message(session_id=sid, role="assistant", content_enc=b"old unedited reply", lang="en"))
        await db.commit()

    async def fake_auth(token, db, x_profile_id=None):
        return SimpleNamespace(
            id=uid, account_id="a1",
            user=SimpleNamespace(preferred_lang="en"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )

    async def fake_cloud(db, account_id, purpose):
        return False

    async def fake_row(db, account_id):
        return SimpleNamespace(model_pref="balanced", sos_enabled=True)

    captured = {}

    async def fake_answer(db, cu, text, **kwargs):
        captured["history"] = kwargs.get("history")
        captured["use_record"] = kwargs.get("use_record")
        captured["session_id"] = kwargs.get("session_id")
        return SimpleNamespace(
            reply="Updated answer with preserved context.",
            structured=None, citations=[], disclaimer="", red_flag={"triggered": False},
            provider="ollama", model="medgemma:4b", tier="L", speed="fast", latency_ms=50, kind="symptoms",
        )

    monkeypatch.setattr(auth, "authenticate_token", fake_auth)
    monkeypatch.setattr(settings, "cloud_allowed", fake_cloud)
    monkeypatch.setattr(settings, "get_settings_row", fake_row)
    monkeypatch.setattr(orch, "answer", fake_answer)

    trimmed = [{"role": "user", "content": "I have fever"}, {"role": "assistant", "content": "How long?"}]
    out = await gl.checked_answer_full(
        "tok", None, "Since 3 days with chills", "en",
        session_id=sid, history=trimmed, replace_history=True, use_record=True,
    )
    assert out["reply"].startswith("Updated answer with preserved context.")
    assert out["reply"].rstrip().endswith("?")  # the assistant always hands the turn back with a question
    assert captured["session_id"] == sid
    assert captured["use_record"] is True
    assert len(captured["history"]) == 2
    assert captured["history"][0]["content"] == "I have fever"


async def test_talk_live_followup_readout_and_clinical_persistence(monkeypatch, guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.clinical.subject_context import load_subject_relations
    from app.db import SessionLocal
    from app.llm import orchestrator as orch
    from app.models import ClinicalSymptom, User
    from app.security import auth, settings
    from app.speech import gemini_live as gl

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        uid = u.id

    async def fake_auth(token, db, x_profile_id=None):
        return SimpleNamespace(
            id=uid, account_id=uid,
            user=SimpleNamespace(preferred_lang="en"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )

    async def fake_cloud(db, account_id, purpose):
        return False

    async def fake_row(db, account_id):
        return SimpleNamespace(model_pref="balanced", sos_enabled=True)

    async def fake_answer(db, cu, text, **kwargs):
        return SimpleNamespace(
            reply="Rest in a quiet room and stay hydrated for your mother's headache.",
            english="my mother has mild headache since 2 days",
            structured={"kind": "symptoms", "possible_conditions": [], "suggested_tests": [], "specialist": ""},
            citations=[], disclaimer="Not a diagnosis.", red_flag={"triggered": False},
            provider="ollama", model="medgemma:4b", tier="L", speed="fast", latency_ms=80, kind="symptoms",
        )

    monkeypatch.setattr(auth, "authenticate_token", fake_auth)
    monkeypatch.setattr(settings, "cloud_allowed", fake_cloud)
    monkeypatch.setattr(settings, "get_settings_row", fake_row)
    monkeypatch.setattr(orch, "answer", fake_answer)

    out = await gl.checked_answer_full(
        "tok", None, "my mother has mild headache since 2 days", "en",
        session_id="live-family-rel-2",
        use_record=True,
    )
    assert out["clinical"] is not None
    fq = out["clinical"].get("followup_question")
    assert fq is not None
    assert fq["question_key"] == "subject_gap_age"
    assert "how old are they?" in out["reply"].lower()

    tc_evs = gl.parse_server_message({"serverContent": {"turnComplete": True}})
    assert any(e.json and e.json.get("type") == "turn_complete" for e in tc_evs)


async def test_elderly_speech_mode_settings_and_live_setup(client, guest):
    from app.conversation.state import ELDERLY_SILENCE_CONFIG, is_completion_command
    from app.speech import gemini_live as gl

    assert ELDERLY_SILENCE_CONFIG.pause_detect_ms == 3000
    assert ELDERLY_SILENCE_CONFIG.continuation_grace_ms == 15000
    assert ELDERLY_SILENCE_CONFIG.gentle_ack_ms == 25000

    assert is_completion_command("I'm finished speaking") is True
    assert is_completion_command("আমি বলা শেষ করেছি") is True
    assert is_completion_command("मेरी बात पूरी हो गई है") is True
    assert is_completion_command("I have fever") is False

    msg = gl.setup_message("talk", "gemini-2.5-flash-live", lang="bn", speech_mode="elderly")
    sys_text = msg["setup"]["systemInstruction"]["parts"][0]["text"]
    assert "ELDERLY & PATIENT-FRIENDLY MODE" in sys_text

    r_put = await client.put("/me/settings", json={"speech_mode": "elderly"}, headers=guest)
    assert r_put.status_code == 200
    assert r_put.json()["speech_mode"] == "elderly"

    r_get = await client.get("/me/settings", headers=guest)
    assert r_get.status_code == 200
    assert r_get.json()["speech_mode"] == "elderly"


async def test_direct_response_style_and_doctor_interrupt(client, guest):
    import json
    from app.speech import gemini_live as gl

    r_get_def = await client.get("/me/settings", headers=guest)
    assert r_get_def.status_code == 200
    assert r_get_def.json()["response_style"] == "direct"

    r_put = await client.put("/me/settings", json={"response_style": "detailed"}, headers=guest)
    assert r_put.status_code == 200
    assert r_put.json()["response_style"] == "detailed"

    r_put_back = await client.put("/me/settings", json={"response_style": "direct"}, headers=guest)
    assert r_put_back.status_code == 200
    assert r_put_back.json()["response_style"] == "direct"

    msg_direct = gl.setup_message("talk", "gemini-2.5-flash-live", lang="en", response_style="direct")
    sys_direct = msg_direct["setup"]["systemInstruction"]["parts"][0]["text"]
    assert "NATURAL DIRECT DOCTOR-PATIENT STYLE" in sys_direct

    msg_det = gl.setup_message("talk", "gemini-2.5-flash-live", lang="en", response_style="detailed")
    sys_det = msg_det["setup"]["systemInstruction"]["parts"][0]["text"]
    assert "NATURAL DIRECT DOCTOR-PATIENT STYLE" not in sys_det

    msg_voice = gl.setup_message("talk", "gemini-2.5-flash-live", lang="bn", voice_name="Aoede")
    assert msg_voice["setup"]["generationConfig"]["speechConfig"]["voiceConfig"]["prebuiltVoiceConfig"]["voiceName"] == "Aoede"

    frame = json.loads(gl.doctor_interrupt_turn("I have had fever and cough since Tuesday and also my neighbor"))
    txt = frame["clientContent"]["turns"][0]["parts"][0]["text"]
    assert "caring doctor" in txt
    assert "ONE short, focused clarifying question" in txt
    assert "fever and cough" in txt


async def test_elderly_five_type_interruption_classification_and_recovery():
    import json
    from app.conversation.state import InterruptionType, classify_interruption, is_completion_command
    from app.speech import gemini_live as gl

    assert is_completion_command("এইটুকুই") is True
    assert is_completion_command("বাস इतना ही") is False
    assert is_completion_command("बस इतना ही") is True

    # Type A: Correction
    assert classify_interruption("না না, কয়েকদিন নয়, প্রায় এক মাস ধরে।") == InterruptionType.CORRECTION
    # Type B: Added symptom
    assert classify_interruption("হ্যাঁ, আর মাঝে মাঝে বুকটাও ধড়ফড় করে।") == InterruptionType.ADDED_SYMPTOM
    # Type C: Short acknowledgement while AI is explaining vs answering a question
    assert classify_interruption("হ্যাঁ", ai_is_asking_question=False) == InterruptionType.ACKNOWLEDGEMENT
    assert classify_interruption("হ্যাঁ", ai_is_asking_question=True) != InterruptionType.ACKNOWLEDGEMENT
    assert classify_interruption("ঠিক আছে", ai_is_asking_question=False) == InterruptionType.ACKNOWLEDGEMENT
    # Type D: Thinking pause
    assert classify_interruption("ওই যে... নামটা কী যেন... একটু দাঁড়ান...", lang="bn") == InterruptionType.THINKING_PAUSE
    # Type E: Emergency override
    assert classify_interruption("হঠাৎ খুব বুক ব্যথা হচ্ছে, শ্বাস নিতে পারছি না।", lang="bn") == InterruptionType.EMERGENCY

    rec = json.loads(gl.barge_in_recovery_turn("CORRECTION", "আপনার কি গত কয়েকদিন ধরে", "না না, এক মাস ধরে"))
    rec_txt = rec["clientContent"]["turns"][0]["parts"][0]["text"]
    assert "Do NOT restart your previous answer" in rec_txt
    assert "এক মাস ধরে" in rec_txt


def test_gemini_interrupted_signal_is_forwarded():
    from app.conversation.state import InterruptionType, classify_interruption
    from app.speech.gemini_live import parse_server_message

    evs = parse_server_message({"serverContent": {"interrupted": True}})
    assert [e.json for e in evs] == [{"type": "interrupted"}]
    # Level-detected barge-ins carry no text yet; they must stop TTS, not be read as an acknowledgement.
    assert classify_interruption("") == InterruptionType.GENERAL_BARGE_IN


def test_correction_opening_with_wait_is_not_a_thinking_pause():
    """Seen live: 'No. Wait. It is actually 1 month' must be a correction, not 'take your time'."""
    from app.conversation.state import InterruptionType, classify_interruption

    assert classify_interruption("No. Wait. It is actually 1 month. Not 3 weeks.") == InterruptionType.CORRECTION
    assert classify_interruption("wait, let me think") == InterruptionType.THINKING_PAUSE


def test_spelled_out_durations_keep_duration_gated_tests():
    """Seen live: the pipeline rephrased '3 weeks' as 'one month' and the chest X-ray / TB sputum test vanished."""
    from app.clinical.investigations import recommend_for_turn
    from app.clinical.specialist_kb import number_words_to_digits

    assert number_words_to_digits("cough for one month") == "cough for 1 month"
    assert number_words_to_digits("for a couple of weeks") == "for 2 weeks"
    assert number_words_to_digits("one of my friends") == "one of my friends"
    names = [t["investigation_name"] for t in recommend_for_turn("The cough and wheezing have been present for one month")]
    assert any("Chest X-ray" in n for n in names) and any("Sputum" in n for n in names)


def test_voice_reply_keeps_only_one_question():
    """Seen live: 'Would you like to discuss what you can take?' + 'may I ask your age?' in one spoken turn."""
    from app.speech.gemini_live import _drop_trailing_questions

    r = ("It sounds very tiring to deal with a lingering cough for a month.\n\n"
         "A cough this long with wheezing often points toward airway irritation. "
         "Would you like to discuss what you can safely take while you arrange to see a doctor?")
    out = _drop_trailing_questions(r)
    assert out.endswith("airway irritation.") and "?" not in out
    assert _drop_trailing_questions("Is it dry?") == "Is it dry?"  # never empties a reply


def test_self_echo_filter():
    from app.speech.gemini_live import is_self_echo

    ai_said = "Please drink plenty of warm fluids and rest today. When did the fever start?"
    assert is_self_echo("drink plenty of warm fluids and rest today", ai_said) is True
    assert is_self_echo("When did the fever start", ai_said) is True
    assert is_self_echo("I also have a sore throat since yesterday", ai_said) is False
    assert is_self_echo("Yes", ai_said) is False


async def test_live_greeting_hello_fast_path(client, guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.clinical.profile_onboarding import capture_onboarding_identity, greeting_with_onboarding, profile_needs_onboarding
    from app.db import SessionLocal
    from app.models import User
    from app.speech import gemini_live as gl

    out = await gl.checked_answer_full("unused-token", None, "thank you", "en")
    assert out["kind"] == "thanks_bye"
    assert out["speed"] == "instant"
    assert out["clinical"] is None

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        cu = SimpleNamespace(
            id=u.id, account_id=u.id, is_member=False,
            user=SimpleNamespace(preferred_lang="en"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )
        miss_n, miss_a, miss_g, ex_n = await profile_needs_onboarding(db, cu)
        assert miss_n is True and miss_a is True and miss_g is True and ex_n is None
        g1 = greeting_with_onboarding("en", missing_name=miss_n, missing_age=miss_a, missing_gender=miss_g, existing_name=ex_n)
        assert "SushrutAI" in g1 and "name, age, and gender" in g1.lower()

        # Third-party family member sentence must NOT overwrite user's own profile
        cap_other = await capture_onboarding_identity(db, cu, "My mother is 65 and has fever", lang="en")
        assert cap_other is None

        # User introduces themselves — saved without referring to them by name afterwards
        cap_self = await capture_onboarding_identity(db, cu, "My name is Ananya, I am 34 years old, female", lang="en")
        assert cap_self is not None
        assert cap_self["name"] == "Ananya"
        assert cap_self["age"] == 34
        assert cap_self["gender"] == "female"
        assert "Ananya" not in cap_self["reply"]

        miss_n2, miss_a2, miss_g2, ex_n2 = await profile_needs_onboarding(db, cu)
        assert miss_n2 is False and miss_a2 is False and miss_g2 is False and ex_n2 == "Ananya"
        g2 = greeting_with_onboarding("en", missing_name=miss_n2, missing_age=miss_a2, missing_gender=miss_g2, existing_name=ex_n2)
        assert "SushrutAI" in g2 and "Ananya" not in g2 and "name, age, and gender" not in g2.lower()

    r_del = await client.delete("/me/profile", headers=guest)
    assert r_del.status_code == 200
    assert r_del.json()["cleared"] is True


async def test_orchestrator_live_cloud_fast_path(monkeypatch, guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.db import SessionLocal
    from app.llm import orchestrator as orch
    from app.llm.providers import LlmResult, full_cloud_allowed
    from app.models import User

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        cu = SimpleNamespace(
            id=u.id, account_id=u.id, is_member=False,
            user=SimpleNamespace(preferred_lang="bn"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )

        async def fake_clinical_chat(messages, **kwargs):
            return LlmResult(
                text='{"kind":"symptoms","reply":"জ্বর থাকলে বিশ্রাম নিন ও জল খান। কবে থেকে জ্বর?","possible_conditions":[],"self_care":["Rest"],"watch_for":[],"nutrition":[],"follow_up_questions":[]}',
                provider="gemini", model="gemini-2.5-flash", tier="cloud", latency_ms=42,
            )

        monkeypatch.setattr(orch, "clinical_chat", fake_clinical_chat)
        tok = full_cloud_allowed.set(True)
        try:
            res = await orch.answer(
                db, cu, "আমার দুদিন ধরে জ্বর", lang="bn",
                live_mode=True, model_pref="gemini_fast", allow_cloud=True,
            )
        finally:
            full_cloud_allowed.reset(tok)
        assert res.reply
        assert "জ্বর" in res.reply


async def test_continuous_doctor_loop_provides_continuation_after_interview(guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.clinical.interview import AdaptiveClinicalInterviewEngine
    from app.clinical.persistence import get_or_create_encounter
    from app.clinical.schema import ClinicalExtractionPayload
    from app.db import SessionLocal
    from app.memory.context import PatientContextBuilder
    from app.models import FollowUpQuestion, User
    from app.safety.clinical_safety import SafetyAssessment

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        cu = SimpleNamespace(
            id=u.id, account_id=u.id, is_member=False,
            user=SimpleNamespace(preferred_lang="en"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )
        enc = await get_or_create_encounter(db, cu, chat_session_id="cont-loop-1", channel="voice", language="en")
        # Mark profile gaps as already asked so structured interview reaches SUFFICIENT_INFORMATION
        for k in ("profile_gap_age", "profile_gap_gender"):
            db.add(FollowUpQuestion(
                user_id=cu.id, encounter_id=enc.id, question_key=k, category="profile_gap",
                priority=2, question_text_enc=cu.cipher.enc("asked"), status="answered", reason="test",
            ))
        await db.commit()
        mem_ctx = await PatientContextBuilder().build(db, cu, encounter_id=enc.id)
        res = None
        for _ in range(10):
            res = await AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
                db, cu,
                encounter_id=enc.id,
                user_text="I have mild tired feeling",
                extraction=ClinicalExtractionPayload(patient_id=cu.id, encounter_id=enc.id),
                mem=mem_ctx,
                safety=SafetyAssessment(escalate_now=False, severity="none", interrupt_questioning=False),
                lang="en",
                is_symptom_turn=False,
            )
            if res["outcome"] == "SUFFICIENT_INFORMATION":
                break
        assert res is not None and res["outcome"] == "SUFFICIENT_INFORMATION"
        assert res["question"] is None
        assert res["continuation_question"]
        assert res["continuation_question"].endswith("?")
