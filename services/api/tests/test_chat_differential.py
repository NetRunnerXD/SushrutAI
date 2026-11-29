"""The chat asks questions before naming possibilities: plan → one question at a time → ranked answer."""
import json

from app.triage import chat_flow

PLAN = {"conditions": [{"name": "Viral fever", "prior": 0.45, "specialist": "General Physician"},
                       {"name": "Dengue", "prior": 0.35, "specialist": "General Physician"},
                       {"name": "Typhoid", "prior": 0.2, "specialist": "General Physician"}],
        "findings": [
            {"id": "f1", "question": "Any bleeding from gums or nose?", "red_flag": True, "topic": "general",
             "common_in": ["Dengue"], "rare_in": ["Viral fever", "Typhoid"]},
            {"id": "f2", "question": "Pain behind the eyes?", "red_flag": False, "topic": "general",
             "common_in": ["Dengue"], "rare_in": ["Typhoid"]},
            {"id": "f3", "question": "Stomach pain or constipation?", "red_flag": False, "topic": "general",
             "common_in": ["Typhoid"], "rare_in": ["Viral fever"]},
            {"id": "f4", "question": "Runny nose or sore throat?", "red_flag": False, "topic": "general",
             "common_in": ["Viral fever"], "rare_in": ["Dengue", "Typhoid"]},
            {"id": "f5", "question": "Rash on the body?", "red_flag": False, "topic": "general",
             "common_in": ["Dengue"], "rare_in": ["Viral fever"]}]}


class _Res:
    def __init__(self, data):
        self.text = json.dumps(data)

    def json(self):
        return json.loads(self.text)


def test_read_answer():
    assert chat_flow.read_answer("yes") == "yes" and chat_flow.read_answer("haan") == "yes"
    assert chat_flow.read_answer("no, not at all") == "no" and chat_flow.read_answer("नहीं") == "no"
    assert chat_flow.read_answer("not sure") == "unsure" and chat_flow.read_answer("pata nahi") == "unsure"
    assert chat_flow.read_answer("I also have a terrible headache since this morning and feel dizzy") is None


async def test_question_round_then_ranked(client, guest, monkeypatch):
    from app.db import SessionLocal
    from app.llm import providers
    from tests.conftest import current_user_for

    async def fake_chat(messages, **kw):
        return _Res(PLAN)
    monkeypatch.setattr(providers, "clinical_chat", fake_chat)
    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        step = await chat_flow.start(db, cu, "chat-1", "fever and body ache for 2 days", "adult", 30, "en", "",
                                     allow_cloud=False)
        assert step.kind == "ask"
        assert "bleeding" in step.reply.lower()          # danger sign first
        assert step.structured["clarify"]["options"][0]["value"] == "yes"
    seen = [step.reply]
    for said in ("no", "no", "yes", "no", "both"):
        async with SessionLocal() as db:
            step = await chat_flow.handle_reply(db, cu, "chat-1", said, "", "en")
        if step.kind != "ask":
            break
        seen.append(step.reply)
    assert step.kind == "finish", seen
    assert 2 <= len(step.ranked) <= 3
    assert "RANKING FROM THE SYMPTOM CHECKER" in step.context
    assert step.complaint.startswith("fever")
    assert len(seen) <= chat_flow.CHAT_MAX_QUESTIONS + 1  # + at most the "which way?" choice


async def test_red_flag_yes_finishes_at_once(client, guest, monkeypatch):
    from app.db import SessionLocal
    from app.llm import providers
    from tests.conftest import current_user_for

    async def fake_chat(messages, **kw):
        return _Res(PLAN)
    monkeypatch.setattr(providers, "clinical_chat", fake_chat)
    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        await chat_flow.start(db, cu, "chat-2", "fever", "adult", 30, "en", "", allow_cloud=False)
    async with SessionLocal() as db:
        step = await chat_flow.handle_reply(db, cu, "chat-2", "yes", "", "en")
    assert step.kind == "finish" and step.urgency in ("see_doctor_24h", "emergency")


async def test_new_description_stops_the_questions(client, guest, monkeypatch):
    from app.db import SessionLocal
    from app.llm import providers
    from tests.conftest import current_user_for

    async def fake_chat(messages, **kw):
        return _Res(PLAN)
    monkeypatch.setattr(providers, "clinical_chat", fake_chat)
    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        await chat_flow.start(db, cu, "chat-3", "fever", "adult", 30, "en", "", allow_cloud=False)
    async with SessionLocal() as db:
        step = await chat_flow.handle_reply(db, cu, "chat-3", "actually my child also has loose motions since yesterday night", "", "en")
    assert step.kind == "none"


async def test_subjective_long_reply_keeps_chat_flow_context(client, guest, monkeypatch):
    from app.db import SessionLocal
    from app.llm import providers
    from tests.conftest import current_user_for

    async def fake_chat(messages, **kw):
        return _Res(PLAN)

    monkeypatch.setattr(providers, "clinical_chat", fake_chat)
    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        await chat_flow.start(db, cu, "chat-subj-1", "fever", "adult", 30, "en", "", allow_cloud=False)
    async with SessionLocal() as db:
        step = await chat_flow.handle_reply(
            db, cu, "chat-subj-1",
            "I don't really have that, just feeling very tired since morning and my body aches a bit",
            "", "en",
        )
    assert step.kind in ("ask", "finish")


def test_plan_drops_repeated_questions():
    from app.triage import engine
    llm = {"conditions": [{"name": "Common cold", "prior": 0.5}, {"name": "Influenza", "prior": 0.5}],
           "findings": [{"id": "f1", "question": "क्या सांस लेने में तकलीफ है?", "red_flag": True, "common_in": ["Influenza"]},
                        {"id": "f2", "question": "Any fever?", "common_in": ["Influenza"]},
                        {"id": "f3", "question": "क्या सांस लेने में तकलीफ है ?", "red_flag": True, "common_in": ["Influenza"]},
                        {"id": "f2", "question": "Body ache?", "common_in": ["Influenza"]}]}
    st = engine.init_state(llm, sex=None, age=30)
    assert [f["id"] for f in st["findings"]] == ["f1", "f2"]


def test_expanded_symptom_intent_and_long_answer_lead():
    from app.llm import intent as intent_mod
    from app.clinical.extract import extract_deterministic

    assert intent_mod.keyword_intent("I have vertigo and chills since yesterday") == "symptoms"
    assert intent_mod.keyword_intent("severe acidity and heartburn after dinner") == "symptoms"
    assert intent_mod.keyword_intent("back pain and neck stiffness") == "symptoms"

    assert chat_flow.read_answer("No chest pain or blackout, happens every morning and I drink very little water") == "no"
    assert chat_flow.read_answer("Yes, since yesterday afternoon and I also feel nauseous") == "yes"
    assert chat_flow.read_answer("I also have a terrible headache since this morning and feel dizzy") is None

    ext = extract_deterministic("No chest pain or blackout, feels weak", patient_id="p1")
    neg_names = {s.name for s in ext.negated_symptoms}
    pos_names = {s.name for s in ext.symptoms}
    assert "chest pain" in neg_names
    assert "fainting" in neg_names
    assert "fainting" not in pos_names
    assert "weakness" in pos_names


async def test_chat_flow_routes_gemini_and_retriggers_new_symptom(client, guest, monkeypatch):
    from app.clinical.extract import extract_deterministic
    from app.clinical.interview import AdaptiveClinicalInterviewEngine
    from app.clinical.persistence import get_or_create_encounter
    from app.db import SessionLocal
    from app.llm import providers
    from app.memory.context import MemoryContext
    from app.safety.clinical_safety import evaluate_safety
    from tests.conftest import current_user_for

    seen_prefs: list[str] = []

    async def fake_chat(messages, **kw):
        seen_prefs.append(kw.get("model_pref", ""))
        return _Res(PLAN)

    monkeypatch.setattr(providers, "clinical_chat", fake_chat)
    monkeypatch.setattr(providers.gemini(), "key", "fake-gemini-key")
    tok = providers.full_cloud_allowed.set(True)
    try:
        cu = await current_user_for(guest)
        async with SessionLocal() as db:
            step = await chat_flow.start(
                db, cu, "chat-gemini", "fever and body ache", "adult", 30, "en", "",
                allow_cloud=False, model_pref="gemini",
            )
            assert step.kind == "ask"
            assert seen_prefs[-1] == "gemini"
            # Finish the open round
            for said in ("no", "no", "yes", "no", "both"):
                step = await chat_flow.handle_reply(db, cu, "chat-gemini", said, "", "en")
                if step.kind != "ask":
                    break
            assert step.kind == "finish"

            # Same-complaint refinement must NOT restart triage round; a brand-new symptom MUST
            assert not await chat_flow.should_start(db, cu, "chat-gemini", "actually it lasts 20 minutes and worsens at night")
            assert await chat_flow.should_start(db, cu, "chat-gemini", "Now I also have burning while urinating and rash")

            # Expanded adaptive interview pathway for headache
            enc_h = await get_or_create_encounter(db, cu, chat_session_id="chat-headache", channel="text", language="en")
            await db.commit()
            ext_h = extract_deterministic("I have a bad headache since yesterday", patient_id=cu.id, encounter_id=enc_h.id)
            saf_h = evaluate_safety("I have a bad headache since yesterday", extraction=ext_h)
            mem_h = MemoryContext(active_symptom_names=["headache"])
            iq = await AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
                db, cu, encounter_id=enc_h.id, user_text="I have a bad headache since yesterday",
                extraction=ext_h, mem=mem_h, safety=saf_h, lang="en", is_symptom_turn=True,
            )
            assert iq["outcome"] == "ADDITIONAL_INFORMATION_REQUIRED"
            assert "headache" in iq["question"]["question"].lower() or "thunderclap" in iq["question"]["question"].lower()
    finally:
        providers.full_cloud_allowed.reset(tok)


async def test_ai_backend_settings_and_tts_gender_routing(client, guest, monkeypatch):
    from app.speech import models as speech_models

    # 1. Settings persistence for voice gender, local TTS engine, and translation model
    g0 = await client.get("/me/settings", headers=guest)
    assert g0.status_code == 200
    d0 = g0.json()
    assert d0["tts_voice_gender"] == "female"
    assert d0["tts_engine"] == "auto"
    assert d0["translation_model"] == "auto"

    p1 = await client.put(
        "/me/settings",
        json={"tts_voice_gender": "male", "tts_engine": "kokoro", "translation_model": "gemini"},
        headers=guest,
    )
    assert p1.status_code == 200
    assert p1.json()["tts_voice_gender"] == "male"
    assert p1.json()["tts_engine"] == "kokoro"
    assert p1.json()["translation_model"] == "gemini"

    # 2. Kokoro female vs male routing
    seen_voices: list[tuple[str, str]] = []

    class _FakeKokoro:
        def create(self, text, *, voice, speed, lang):
            import numpy as np
            seen_voices.append((voice, lang))
            return np.zeros(240, dtype=np.float32), 24000

    monkeypatch.setattr(speech_models, "kokoro_available", lambda: True)
    monkeypatch.setattr(speech_models, "_kokoro", lambda: _FakeKokoro())

    wav_f, eng_f = speech_models.tts("नमस्ते", "hi", gender="female", engine="kokoro")
    wav_m, eng_m = speech_models.tts("नमस्ते", "hi", gender="male", engine="kokoro")
    assert len(wav_f) > 44 and eng_f == "kokoro-82m-female"
    assert len(wav_m) > 44 and eng_m == "kokoro-82m-male"
    assert seen_voices == [("hf_alpha", "hi"), ("hm_omega", "hi")]

    # 3. Parler female vs male speaker selection
    assert speech_models.LANGS["hi"][2] == "Divya"
    assert speech_models.LANGS["hi"][3] == "Rohit"
    assert speech_models.LANGS["bn"][2] == "Aditi"
    assert speech_models.LANGS["bn"][3] == "Arjun"


async def test_rural_elderly_doctor_consultation_flow(client, guest, monkeypatch):
    from app.db import SessionLocal
    from app.llm import providers
    from tests.conftest import current_user_for

    # 1. Colloquial rural/elderly Hinglish & Hindi replies
    assert chat_flow.read_answer("जी थोड़ा थोड़ा") == "yes"
    assert chat_flow.read_answer("कभी कभी शाम को") == "yes"
    assert chat_flow.read_answer("नहीं बाबू, खून-वूं नहीं है, बस कमज़ोरी बहुत बहुत ज़्यादा है") == "no"
    assert chat_flow.read_answer("पता नहीं डॉक्टर साहब") == "unsure"

    # 2. Broad 5-condition differential dynamically asks >3 questions until narrowed down or user stops
    broad_plan = {
        "conditions": [
            {"name": "Viral fever", "prior": 0.22, "specialist": "General Physician"},
            {"name": "Dengue", "prior": 0.20, "specialist": "General Physician"},
            {"name": "Malaria", "prior": 0.20, "specialist": "General Physician"},
            {"name": "Typhoid", "prior": 0.19, "specialist": "General Physician"},
            {"name": "Urinary tract infection", "prior": 0.19, "specialist": "General Physician"},
        ],
        "findings": [
            {"id": "f1", "question": "क्या मसूड़ों या नाक से खून आ रहा है?", "red_flag": True, "topic": "general", "common_in": ["Dengue"], "rare_in": ["Viral fever", "Malaria", "Typhoid", "Urinary tract infection"]},
            {"id": "f2", "question": "क्या शाम को कंपकंपी के साथ ठंड लगती है?", "red_flag": False, "topic": "general", "common_in": ["Malaria"], "rare_in": ["Viral fever", "Urinary tract infection"]},
            {"id": "f3", "question": "क्या पेशाब करते समय जलन होती है?", "red_flag": False, "topic": "general", "common_in": ["Urinary tract infection"], "rare_in": ["Viral fever", "Dengue", "Malaria", "Typhoid"]},
            {"id": "f4", "question": "क्या पेट में दर्द या कब्ज़ है?", "red_flag": False, "topic": "general", "common_in": ["Typhoid"], "rare_in": ["Viral fever", "Malaria", "Urinary tract infection"]},
            {"id": "f5", "question": "क्या नाक बह रही है या गले में खराश है?", "red_flag": False, "topic": "general", "common_in": ["Viral fever"], "rare_in": ["Dengue", "Malaria", "Typhoid", "Urinary tract infection"]},
        ],
    }

    async def fake_chat(messages, **kw):
        return _Res(broad_plan)

    monkeypatch.setattr(providers, "clinical_chat", fake_chat)
    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        s1 = await chat_flow.start(db, cu, "chat-rural", "दो दिन से बुखार और कमज़ोरी है", "elderly", 68, "hi", "", allow_cloud=False)
        assert s1.kind == "ask"
        assert "मैं आपकी परेशानी समझ रहा हूँ" in s1.reply

        # Answer Q1 negatively (polite colloquial rural Hindi) -> reassuring transition + stop option shown
        s2 = await chat_flow.handle_reply(db, cu, "chat-rural", "नहीं बाबू, ऐसी कोई बात नहीं है", "", "hi")
        assert s2.kind == "ask"
        assert "अच्छी बात है" in s2.reply
        assert any(o["value"] == "stop_now" for o in s2.structured["clarify"]["options"])

        # User says "आप ही बताइए डॉक्टर साहब" -> finishes immediately with isolated <=3 conditions
        s_done = await chat_flow.handle_reply(db, cu, "chat-rural", "आप ही बताइए डॉक्टर साहब अभी क्या करें", "", "hi")
        assert s_done.kind == "finish"
        assert len(s_done.ranked) <= 3


async def test_clarify_turn_translates_em_dash_and_apostrophe_to_bengali(monkeypatch):
    from types import SimpleNamespace
    from app.llm import orchestrator as orch
    from app.safety import red_flags
    from app.speech import models as speech

    monkeypatch.setattr(speech, "translate_many", lambda texts, src, dst: [f"[{dst}] {t}" for t in texts])
    step = SimpleNamespace(structured={
        "kind": "clarify",
        "reply": "I hear you — let's check this carefully.\nDo you have a fever?",
        "clarify": {
            "question": "I hear you — let's check this carefully.\nDo you have a fever?",
            "options": [{"value": "yes", "label": "Yes"}, {"value": "no", "label": "No"}],
        },
    })
    rf = red_flags.RedFlagResult(False)
    tr = await orch._clarify_turn(step, "bn", rf)
    assert tr.reply.startswith("[bn] I hear you")
    assert "[bn] Do you have a fever?" in tr.reply
    assert tr.structured["clarify"]["options"][0]["label"] == "[bn] Yes"


async def test_sos_toggle_setting_and_bypass(client, guest, monkeypatch):
    from app.llm import orchestrator as orch, providers

    r_get = await client.get("/me/settings", headers=guest)
    assert r_get.status_code == 200 and r_get.json()["sos_enabled"] is True

    r_put = await client.put("/me/settings", json={"sos_enabled": False}, headers=guest)
    assert r_put.status_code == 200 and r_put.json()["sos_enabled"] is False

    # With sos_enabled=False, chest pain does not short-circuit to 108/112 emergency stop
    async def fake_chat(model, messages, **kw):
        import json as _json
        if "guard" in model:
            return providers.LlmResult(text="safe", model=model, provider="ollama", tier="L", latency_ms=5)
        return providers.LlmResult(
            text=_json.dumps({
                "reply": "Let us discuss your chest discomfort carefully.",
                "possible_conditions": [],
                "suggested_tests": [],
                "specialist": "Cardiology",
                "self_care": [],
                "watch_for": [],
                "follow_up_questions": [],
            }),
            model="llama3.2:3b",
            provider="ollama",
            tier="L",
            latency_ms=10,
        )

    monkeypatch.setattr(providers.ollama(), "chat", fake_chat)
    from app.db import SessionLocal
    from app.security.auth import authenticate_token
    tok = guest["Authorization"].split()[1]
    async with SessionLocal() as db:
        cu = await authenticate_token(tok, db)
        res = await orch.answer(db, cu, "I have chest pain and sweating", lang="en", sos_enabled=False, model_pref="fast")
        assert not res.red_flag.get("triggered")
        assert "108" not in res.reply
