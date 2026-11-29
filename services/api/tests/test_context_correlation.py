"""Tests for cross-table correlation, household/family signals, GraphRanker, and profile gap-filling."""
import time
from datetime import datetime, timedelta, timezone

from sqlalchemy import select

from app.clinical.followup import record_followup_answer
from app.clinical.interview import AdaptiveClinicalInterviewEngine
from app.clinical.schema import ClinicalExtractionPayload
from app.db import SessionLocal
from app.memory.context import MemoryContext
from app.memory.correlator import ClinicalCorrelator, GraphRanker
from app.models import ClinicalSymptom, Condition, Encounter, HouseholdMember, LabResult, PatientProfile, User
from app.safety.clinical_safety import SafetyAssessment
from app.security.crypto import Cipher


def test_med_symptom_and_lab_trend_correlation_and_graph_ranker_latency():
    corr = ClinicalCorrelator()
    med_notes = corr.correlate_meds_and_symptoms([{"name": "Enalapril 5mg"}], ["dry cough"])
    assert med_notes and "ACE-inhibitor" in med_notes[0]

    now = datetime.now(timezone.utc).replace(tzinfo=None)
    labs = [
        LabResult(user_id="u1", test_name="Haemoglobin", value=12.4, unit="g/dL", observed_at=now - timedelta(days=40)),
        LabResult(user_id="u1", test_name="Haemoglobin", value=9.8, unit="g/dL", observed_at=now - timedelta(days=2)),
    ]
    lab_notes = corr.correlate_labs(labs)
    assert lab_notes and "falling" in lab_notes[0]

    t0 = time.perf_counter()
    ranked = GraphRanker().rank(
        ["sym:cough"],
        [("sym:cough", "med:enalapril", 0.9), ("med:enalapril", "cond:hypertension", 0.7)],
    )
    dt_ms = (time.perf_counter() - t0) * 1000
    assert any(k == "med:enalapril" for k, _ in ranked)
    assert dt_ms < 25.0


async def test_household_correlation_privacy_and_profile_gap_persistence(client, guest):
    async with SessionLocal() as db:
        holder = await db.scalar(select(User).limit(1))
        assert holder is not None
        hcipher = Cipher(holder.dek_wrapped, holder.id)

        # Create a household member with hereditary diabetes + recent fever
        member = User(dek_wrapped=holder.dek_wrapped)
        db.add(member)
        await db.flush()
        mcipher = Cipher(member.dek_wrapped, member.id)
        db.add(HouseholdMember(user_id=holder.id, member_id=member.id, name_enc=hcipher.enc("Ramesh"), relation="parent"))
        db.add(Condition(user_id=member.id, display_enc=mcipher.enc("Type 2 Diabetes"), status="active"))
        db.add(ClinicalSymptom(user_id=member.id, name="fever", normalized_concept="fever"))
        await db.commit()

        signals = await ClinicalCorrelator().correlate_household(db, holder.id, holder.id)
        joined = " ".join(signals).lower()
        assert "diabetes" in joined
        assert "fever" in joined
        assert "ramesh" not in joined  # never leaks member name

        # Profile gap-filling: missing dob -> asks age, then persists to PatientProfile
        enc = Encounter(user_id=holder.id, channel="text", language="en")
        db.add(enc)
        await db.flush()
        cu = type("CU", (), {"id": holder.id, "cipher": hcipher})()
        mem = MemoryContext(short_term={}, long_term={"demographics": {}})
        safety = SafetyAssessment(
            severity="low", escalate_now=False, interrupt_questioning=False,
            rule_ids=[], messages=[], call_numbers=[], positive_findings=[], negative_findings=[],
        )
        ext = ClinicalExtractionPayload(patient_id=holder.id, encounter_id=enc.id)
        res = await AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
            db, cu, encounter_id=enc.id, user_text="mild tiredness", extraction=ext, mem=mem, safety=safety, lang="en"
        )
        assert res["question"] is not None
        assert res["question"]["question_key"] == "profile_gap_age"

        await record_followup_answer(db, cu, encounter_id=enc.id, answer_text="I am 54 years old", extraction=ext)
        prof = await db.get(PatientProfile, holder.id)
        assert prof is not None and prof.dob_enc is not None
        assert hcipher.dec(prof.dob_enc).startswith(str(datetime.now(timezone.utc).year - 54))


def test_neural_correlation_engine_gnn_rnn_cnn():
    from app.memory.neural_correlator import build_clinical_neural_graph

    res = build_clinical_neural_graph(
        symptoms=[{"name": "dry cough", "severity": "moderate", "status": "active", "progression": "worsening"}],
        medications=[{"name": "Enalapril", "dose": "5mg", "status": "active"}],
        conditions=[{"name": "Hypertension", "status": "active"}],
        vitals=[{"type": "BP", "value": "142/88", "unit": "mmHg", "is_estimate": False}],
        labs=[{"test_name": "Haemoglobin", "value": 9.8, "unit": "g/dL", "flag": "low"}],
        correlation_notes=["Household family signal: Type 2 Diabetes"],
        differentials=[{"explanation": "ACE-inhibitor induced cough", "likelihood_band": "high"}],
    )
    assert res["device"] in ("cuda", "cpu")
    assert isinstance(res["gpu_boosted"], bool)
    assert len(res["nodes"]) >= 6
    assert all("score" in n for n in res["nodes"])
    assert len(res["edges"]) >= 4
    assert 0.0 <= res["temporal_score"] <= 1.0
    assert 0.0 <= res["cnn_motif_score"] <= 1.0
    assert res["customizations"]


async def test_neural_correlation_settings_and_context_endpoint(client, guest):
    r_get = await client.get("/me/settings", headers=guest)
    assert r_get.status_code == 200
    assert r_get.json()["neural_correlation_enabled"] is True

    r_off = await client.put("/me/settings", json={"neural_correlation_enabled": False}, headers=guest)
    assert r_off.status_code == 200
    assert r_off.json()["neural_correlation_enabled"] is False

    r_ctx_off = await client.get("/clinical/context", headers=guest)
    assert r_ctx_off.status_code == 200
    ng_off = r_ctx_off.json()["neural_graph"]
    assert ng_off["enabled"] is False
    assert ng_off["nodes"] == []

    r_on = await client.put("/me/settings", json={"neural_correlation_enabled": True}, headers=guest)
    assert r_on.status_code == 200
    assert r_on.json()["neural_correlation_enabled"] is True

    r_ctx_on = await client.get("/clinical/context", headers=guest)
    assert r_ctx_on.status_code == 200
    ng_on = r_ctx_on.json()["neural_graph"]
    assert ng_on["enabled"] is True
    assert ng_on["device"] in ("cuda", "cpu")


async def test_third_party_friend_and_own_gender_profile_gap_and_relation_graph(client, guest):
    from app.clinical.subject_context import detect_subject_relation, load_subject_relations, upsert_subject_relation_fact
    from app.clinical.schema import SymptomExtracted
    from app.memory.neural_correlator import build_clinical_neural_graph

    subj = detect_subject_relation("my friend has high fever since yesterday")
    assert subj["is_third_party"] is True
    assert subj["relation"] == "friend"
    assert subj["is_family"] is False
    assert subj["age"] is None
    assert subj["gender"] is None

    async with SessionLocal() as db:
        holder = await db.scalar(select(User).limit(1))
        assert holder is not None
        hcipher = Cipher(holder.dek_wrapped, holder.id)
        cu = type("CU", (), {"id": holder.id, "account_id": holder.id, "cipher": hcipher})()

        enc = Encounter(user_id=holder.id, channel="text", language="en")
        db.add(enc)
        await db.flush()

        # 1. Own profile gender gap-filling when dob already exists
        prof = await db.get(PatientProfile, holder.id)
        if prof is None:
            prof = PatientProfile(user_id=holder.id, dob_enc=hcipher.enc("1980-01-01"))
            db.add(prof)
        else:
            prof.dob_enc = hcipher.enc("1980-01-01")
            prof.sex_enc = None
        await db.commit()

        mem_own = MemoryContext(short_term={}, long_term={"demographics": {"dob": "1980-01-01"}})
        safety = SafetyAssessment(
            severity="low", escalate_now=False, interrupt_questioning=False,
            rule_ids=[], messages=[], call_numbers=[], positive_findings=[], negative_findings=[],
        )
        ext_own = ClinicalExtractionPayload(patient_id=holder.id, encounter_id=enc.id)
        res_own = await AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
            db, cu, encounter_id=enc.id, user_text="I have mild backache", extraction=ext_own, mem=mem_own, safety=safety, lang="en"
        )
        assert res_own["question"] is not None
        assert res_own["question"]["question_key"] == "profile_gap_gender"
        await record_followup_answer(db, cu, encounter_id=enc.id, answer_text="Female", extraction=ext_own)
        prof_after = await db.get(PatientProfile, holder.id)
        assert prof_after is not None and prof_after.sex_enc is not None
        assert hcipher.dec(prof_after.sex_enc) == "female"

        # 2. Third-party friend symptom -> asks age, gender, context & builds relation graph
        enc2 = Encounter(user_id=holder.id, channel="text", language="en")
        db.add(enc2)
        await db.flush()
        ext_friend = ClinicalExtractionPayload(
            patient_id=holder.id,
            encounter_id=enc2.id,
            symptoms=[SymptomExtracted(
                symptom_id="s1",
                name="backache",
                status="active",
                original_statement="my friend has mild backache",
                normalized_description="backache",
            )],
        )
        await upsert_subject_relation_fact(
            db, cu, encounter_id=enc2.id, relation="friend", is_family=False, symptoms=["backache"]
        )
        await db.commit()

        mem_friend = MemoryContext(
            short_term={"answered_questions": [{"question": "complaint", "answer": "my friend has mild backache"}]},
            long_term={"demographics": {"dob": "1980-01-01"}},
        )
        res_age = await AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
            db, cu, encounter_id=enc2.id, user_text="my friend has mild backache", extraction=ext_friend, mem=mem_friend, safety=safety, lang="en"
        )
        assert res_age["question"]["question_key"] == "subject_gap_age"
        await record_followup_answer(db, cu, encounter_id=enc2.id, answer_text="29 years old", extraction=ext_friend)

        res_gen = await AdaptiveClinicalInterviewEngine().evaluate_and_next_question(
            db, cu, encounter_id=enc2.id, user_text="29 years old", extraction=ext_friend, mem=mem_friend, safety=safety, lang="en"
        )
        assert res_gen["question"]["question_key"] == "subject_gap_gender"
        await record_followup_answer(db, cu, encounter_id=enc2.id, answer_text="male", extraction=ext_friend)

        rels = await load_subject_relations(db, cu)
        assert rels and rels[0]["relation"] == "friend"
        assert rels[0]["age"] == 29
        assert rels[0]["gender"] == "male"

        graph = build_clinical_neural_graph(
            symptoms=[{"name": "backache", "status": "active"}],
            medications=[], conditions=[], vitals=[], labs=[],
            subject_relations=rels,
        )
        assert any(n["kind"] == "family" and "Friend (29y, Male)" in n["label"] for n in graph["nodes"])
        assert any(e["relation"] == "subject_of_symptom" for e in graph["edges"])


def test_brother_not_confused_with_mother_relation():
    from app.clinical.subject_context import detect_subject_relation

    # Even if an earlier turn mentioned mother, a current turn about brother must resolve to brother (male)
    res = detect_subject_relation("my brother has fever and body ache since yesterday")
    assert res["is_third_party"] is True
    assert res["relation"] == "brother"
    assert res["gender"] == "male"

    res_after = detect_subject_relation("earlier mother had cold, now my brother has headache")
    assert res_after["relation"] == "brother"
    assert res_after["gender"] == "male"

    # Bare "ma'am" must not trigger "mother"
    res_maam = detect_subject_relation("thank you ma'am for the advice")
    assert res_maam["is_third_party"] is False


async def test_clear_and_custom_delete_context_endpoints(client, guest):
    from app.clinical.subject_context import upsert_subject_relation_fact
    from tests.conftest import current_user_for

    cu = await current_user_for(guest)
    async with SessionLocal() as db:
        enc = Encounter(user_id=cu.id, channel="text", language="en")
        db.add(enc)
        await db.flush()
        f_rel = await upsert_subject_relation_fact(
            db, cu, encounter_id=enc.id, relation="brother", is_family=True, age=24, gender="male", symptoms=["fever"]
        )
        sym = ClinicalSymptom(user_id=cu.id, encounter_id=enc.id, name="fever", normalized_concept="fever")
        db.add(sym)
        await db.commit()
        rel_id = f_rel.id

    # Custom delete of a single relation fact by id
    r_del_one = await client.post("/clinical/context/delete", json={"categories": [], "item_ids": {"facts": [rel_id]}}, headers=guest)
    assert r_del_one.status_code == 200
    assert r_del_one.json()["deleted"].get("facts", 0) >= 1

    # Custom delete by category ("symptoms")
    r_del_cat = await client.post("/clinical/context/delete", json={"categories": ["symptoms"], "item_ids": {}}, headers=guest)
    assert r_del_cat.status_code == 200
    assert r_del_cat.json()["deleted"].get("symptoms", 0) >= 1

    # Clear all context history
    r_clear = await client.delete("/clinical/context", headers=guest)
    assert r_clear.status_code == 200
    assert r_clear.json()["cleared"] is True

    r_ctx = await client.get("/clinical/context", headers=guest)
    assert r_ctx.status_code == 200
    assert r_ctx.json()["facts"] == []
    assert r_ctx.json()["symptom_details"] == []


def test_lab_education_normal_and_outside_range():
    from app.clinical.labs import educate_lab_mentions

    high_txt = educate_lab_mentions("HbA1c 7.4 %", sex="M", age_years=45)
    assert "High (above normal range)" in high_txt
    assert "5.6" in high_txt

    norm_txt = educate_lab_mentions("Haemoglobin 14.0 g/dL", sex="M", age_years=35)
    assert "Normal" in norm_txt
    assert "13.0" in norm_txt

    topic_txt = educate_lab_mentions("What is a normal TSH range?")
    assert "TSH" in topic_txt
    assert "0.4" in topic_txt


async def test_advanced_gnn_followup_and_cross_family_retrieval(guest):
    from types import SimpleNamespace
    from sqlalchemy import select
    from app.clinical.persistence import get_or_create_encounter
    from app.clinical.subject_context import retrieve_family_member_context, upsert_subject_relation_fact
    from app.db import SessionLocal
    from app.memory.neural_correlator import build_clinical_neural_graph
    from app.models import User

    ng = build_clinical_neural_graph(
        symptoms=[{"name": "fever", "severity": "moderate", "status": "active"}],
        medications=[{"name": "Paracetamol", "dose": "500mg", "status": "active"}],
        conditions=[],
        vitals=[{"type": "temp", "value": "101", "unit": "F"}],
        labs=[{"test_name": "CRP", "value": 18, "unit": "mg/L", "flag": "High"}],
        subject_relations=[
            {"relation": "mother", "is_family": True, "age": 65, "gender": "female", "symptoms": ["fever", "cough"]},
            {"relation": "self", "is_family": True, "age": 34, "gender": "female", "symptoms": ["fever"]},
        ],
        followup_questions=[
            {"question_key": "fever_duration", "question": "How many days have you had the fever?", "status": "pending", "dimension": "duration"},
        ],
    )
    assert ng["adaptive_followup_priorities"]
    assert any(n["kind"] == "followup" for n in ng["nodes"])
    assert any(e.get("relation") == "shared_household_exposure" and "attention" in e for e in ng["edges"])

    async with SessionLocal() as db:
        u = await db.scalar(select(User).limit(1))
        cu = SimpleNamespace(
            id=u.id, account_id=u.id, is_member=False,
            user=SimpleNamespace(preferred_lang="en"),
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8") if b else ""),
        )
        enc = await get_or_create_encounter(db, cu, chat_session_id="fam-graph-1", channel="voice", language="en")
        await upsert_subject_relation_fact(
            db, cu, encounter_id=enc.id, relation="mother", is_family=True, age=65, gender="female", symptoms=["fever", "cough"],
        )
        await upsert_subject_relation_fact(
            db, cu, encounter_id=enc.id, relation="self", is_family=True, age=34, gender="female", symptoms=["fever"],
        )
        await db.commit()

        ctx_lines = await retrieve_family_member_context(db, cu, "How is my mother's fever?")
        joined = "\n".join(ctx_lines)
        assert "mother" in joined.lower()
        assert "cough" in joined.lower()
        assert "cross-family correlation" in joined.lower()
