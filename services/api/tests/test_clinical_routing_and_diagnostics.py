"""End-to-end tests for Phase 2 (Specialty Classification), Phase 3 (MBBS/MD/DM Routing), and Phase 4 (Diagnostic Engine)."""
from types import SimpleNamespace

import pytest

from app.clinical.investigations import InvestigationRecommendationEngine, _CATALOGUE
from app.clinical.routing import (
    CREDENTIAL_NOTICE,
    SPECIALTY_CATALOG,
    MedicalCategoryClassifier,
    SpecialistRoutingEngine,
)
from app.clinical.schema import ClinicalExtractionPayload, SymptomExtracted, TemporalInfo
from app.memory.context import MemoryContext
from sqlalchemy import select
from app.db import SessionLocal
from app.models import Encounter, User
from app.safety.clinical_safety import SafetyAssessment


def _mem(*, age=None, pregnant=False, conditions=None, medications=None, allergies=None, active_symptoms=None) -> MemoryContext:
    return MemoryContext(
        short_term={"active_symptoms": active_symptoms or []},
        long_term={
            "demographics": {"age": age, "pregnant": pregnant},
            "conditions": conditions or [],
            "medications": medications or [],
            "allergies": allergies or [],
        },
    )


def _safety(*, escalate_now=False, severity="low", positive=None) -> SafetyAssessment:
    return SafetyAssessment(
        severity=severity,
        escalate_now=escalate_now,
        interrupt_questioning=escalate_now,
        rule_ids=[],
        messages=[],
        call_numbers=[],
        positive_findings=positive or [],
        negative_findings=[],
    )


def _sym(name: str, days: float) -> SymptomExtracted:
    return SymptomExtracted(
        symptom_id=f"s_{name.replace(' ', '_')}",
        name=name,
        original_statement=name,
        normalized_description=name,
        temporal=TemporalInfo(duration_days=days),
    )


def test_phase2_27_specialties_and_multidisciplinary_classification():
    assert len(SPECIALTY_CATALOG) >= 27
    clf = MedicalCategoryClassifier()
    ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("chest pain", 1), _sym("sweating", 1)])
    res = clf.classify(
        user_text="I have chest pain and sweating for 2 hours",
        extraction=ext,
        mem=_mem(),
        safety=_safety(escalate_now=True, severity="emergency", positive=["chest pain", "sweating"]),
    )
    assert res["primary_specialty"] in ("Emergency Medicine", "Cardiology")
    assert res["multidisciplinary"] is True
    assert len(res["secondary_specialties"]) >= 1


def test_phase3_mbbs_for_mild_undifferentiated_md_for_specialist_dm_gated():
    clf = MedicalCategoryClassifier()
    router = SpecialistRoutingEngine()

    # 1. Targeted care: even a mild, vague complaint goes to the best-matching specialist, never a GP first
    mild_ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("fatigue", 1)])
    c1 = clf.classify(user_text="mild tiredness since today", extraction=mild_ext, mem=_mem(), safety=_safety())
    r1 = router.route(classification=c1, user_text="mild tiredness since today", safety=_safety(), mem=_mem())
    assert r1["qualification_tier"] != "mbbs" and "MBBS" not in r1["recommended_title"]
    assert "General Physician" not in r1["doctor_title"]
    assert r1["confidence"] == "best_guess" and r1["gp_first"]["appropriate"] is False

    # 2. Persistent joint trauma/pain -> MS Orthopaedics (MD/MS/DNB)
    ortho_ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("knee pain", 10)])
    c2 = clf.classify(user_text="fall and knee pain with swelling for 10 days, cannot walk", extraction=ortho_ext, mem=_mem(), safety=_safety())
    r2 = router.route(classification=c2, user_text="fall and knee pain with swelling for 10 days, cannot walk", safety=_safety(), mem=_mem())
    assert r2["qualification_tier"] == "md_ms_dnb"
    assert "Orthopaedics" in r2["recommended_title"]

    # 3. Advanced cardiac disorder -> DM Cardiology + credential notice when doctor name requested
    dm_ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("exertional breathlessness", 21)])
    c3 = clf.classify(
        user_text="heart failure with swollen ankles and recurrent fainting for 3 weeks, recommend a doctor name",
        extraction=dm_ext,
        mem=_mem(),
        safety=_safety(),
    )
    r3 = router.route(
        classification=c3,
        user_text="heart failure with swollen ankles and recurrent fainting for 3 weeks, recommend a doctor name",
        safety=_safety(),
        mem=_mem(),
    )
    assert r3["qualification_tier"] == "dm_mch"
    assert "DM Cardiology" in r3["recommended_title"]
    assert r3["credential_notice"] == CREDENTIAL_NOTICE

    # 4. Clear neurological picture -> Neurologist. There is no "MD Neurology": a Neurologist holds
    #    DM / DrNB Neurology (after MD Medicine), so the super-speciality tier is the correct one here.
    neuro_ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("migraine", 0)])
    c4 = clf.classify(user_text="migraine with blurry vision and numbness", extraction=neuro_ext, mem=_mem(), safety=_safety())
    r4 = router.route(classification=c4, user_text="migraine with blurry vision and numbness", safety=_safety(), mem=_mem())
    assert r4["qualification_tier"] == "dm_mch"
    assert "DM Neurology" in r4["recommended_title"] and "DrNB Neurology" in r4["recommended_title"]
    assert "MD Neurology" not in str(r4)

    # 5. Weak, single-cue organ hint -> straight to that specialist; a physician only as the fallback alternative
    gi_ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("acidity", 14)])
    c5 = clf.classify(user_text="acidity for 2 weeks", extraction=gi_ext, mem=_mem(), safety=_safety())
    r5 = router.route(classification=c5, user_text="acidity for 2 weeks", safety=_safety(), mem=_mem())
    assert r5["doctor_title"] == "Gastroenterologist" and r5["qualification_tier"] == "dm_mch"
    assert r5["gp_first"]["appropriate"] is False
    assert r5["alternative"]["specialty"] == "Internal Medicine"


def test_multi_system_referral_order_and_required_fields():
    from app.clinical.routing import classify_and_route

    text = "swollen ankles and breathless on walking, tired all the time, for 3 weeks"
    ext = ClinicalExtractionPayload(patient_id="p1", encounter_id="e1", symptoms=[_sym("shortness of breath", 21)])
    rt = classify_and_route(text, extraction=ext, safety=_safety())
    d = rt.details
    # Heart failure is ruled out first; kidney, lung and blood are named second-line with the findings that justify them
    assert d["primary_specialty"] == "Cardiology"
    plan = {r["specialty"]: r["when"] for r in d["referral_plan"]}
    assert {"Nephrology", "Pulmonology", "Haematology"} <= set(plan)
    assert "creatinine" in plan["Nephrology"].lower()
    for key in ("doctor_title", "department", "recommended_qualification", "qualification_pathway", "gp_first",
                "super_specialist", "next_steps", "carry_to_visit", "emergency_warning_signs", "consult_timing",
                "qualification_glossary"):
        assert d.get(key), key
    assert set(d["qualification_glossary"]) >= {"DM", "DrNB"}

    # When the safety layer escalates the same story, emergency care comes first and Cardiology is the named follow-up
    emg = classify_and_route(text, extraction=ext, safety=_safety(escalate_now=True, severity="emergency")).details
    assert emg["qualification_tier"] == "emergency"
    assert emg["referral_plan"][0]["specialty"] == "Cardiology"


def test_qualification_kb_never_invents_degrees():
    from app.clinical.specialist_kb import SPECIALISTS

    blob = " ".join(f"{s.specialist_qualification} {s.super_qualification or ''}" for s in SPECIALISTS.values())
    for fake in ("MD Neurology", "MD Cardiology", "MD Nephrology", "MD Gastroenterology", "MD Endocrinology", "MS Urology", "MD Radiotherapy / Oncology Evaluation"):
        assert fake not in blob, fake
    assert SPECIALISTS["Urology"].super_qualification.startswith("MCh Urology")
    assert "MS ENT" in SPECIALISTS["ENT"].specialist_qualification


def test_routing_urgency_floor_for_one_sided_weakness():
    from app.clinical.routing import classify_and_route

    rt = classify_and_route("numbness and weakness on one side since 2 days")
    assert rt.details["primary_specialty"] == "Neurology"
    assert rt.urgency_code in ("priority", "emergency")


async def test_phase4_investigations_safety_and_priority_filtering(client, guest):
    groups = {t.group for t in _CATALOGUE}
    assert len(groups) == 7

    async with SessionLocal() as db_session:
        u = await db_session.scalar(select(User).limit(1))
        assert u is not None
        enc = Encounter(user_id=u.id, channel="text", language="en")
        db_session.add(enc)
        await db_session.flush()
        cu = SimpleNamespace(
            id=u.id,
            cipher=SimpleNamespace(enc=lambda s: s.encode("utf-8"), dec=lambda b: b.decode("utf-8")),
        )

        engine = InvestigationRecommendationEngine()

        # Pregnancy + cough/fever -> radiation safety caution on X-ray, clinician_decision_required=True, capped <= 5
        mem = _mem(pregnant=True, active_symptoms=[{"name": "cough", "duration": "5 days"}])
        out = await engine.recommend(
            db_session,
            cu,
            encounter_id=enc.id,
            mem=mem,
            safety=_safety(),
            user_text="pregnant 2nd trimester with cough and fever for 5 days",
            max_items=5,
        )
        assert 1 <= len(out) <= 5
        assert all(x["clinician_decision_required"] is True for x in out)
        assert all("what_it_evaluates" in x and "priority_context" in x for x in out)
        xray = next((x for x in out if "X-ray" in x["investigation_name"]), None)
        if xray:
            assert xray["safety_considerations"] and "Pregnancy" in xray["safety_considerations"]

        # Emergency chest pain -> suppresses later_only routine panels like Lipid Profile
        out_emg = await engine.recommend(
            db_session,
            cu,
            encounter_id=enc.id,
            mem=_mem(),
            safety=_safety(escalate_now=True, severity="emergency"),
            user_text="crushing chest pain and sweating",
            max_items=5,
        )
        assert all(x["priority_context"] != "considered_later" for x in out_emg)


@pytest.mark.parametrize("text", ["I have had a mild headache since morning", "I have a cold and runny nose", "sore throat since yesterday", "cough for 2 days",
                                  "मुझे सुबह से हल्का सिरदर्द है", "sardi aur khansi hai kal se", "আমার সর্দি হয়েছে"])
def test_new_mild_everyday_complaint_is_home_care_then_a_gp(text):
    from app.clinical.routing import classify_and_route
    from app.conversation.differential import routing_line

    d = classify_and_route(text)
    assert d.details["qualification_tier"] == "mbbs" and d.details["everyday"] and d.legacy_specialist == "General Physician"
    line, _ = routing_line(d.details, [{"investigation_name": "CT Brain", "priority": "Routine"}], "en", "")
    assert "3 days" in line and "CT" not in line and "Neurologist" not in line


@pytest.mark.parametrize("text,doctor", [
    ("severe headache for 3 days", "Neurologist"), ("headache for 3 weeks", "Neurologist"), ("I often get migraine headaches", "Neurologist"),
    ("headache with blurred vision", None), ("cough for 4 weeks", "Pulmonologist"), ("cough with wheezing", "Pulmonologist"), ("cough and weight loss", None),
    ("headache and I am pregnant", None), ("I have diabetes and a cough", None), ("headache with a stiff neck and fever", None)])
def test_anything_more_than_everyday_still_goes_to_the_specialist(text, doctor):
    from app.clinical.routing import classify_and_route

    d = classify_and_route(text)
    assert not d.details.get("everyday") and d.details["qualification_tier"] != "mbbs"
    assert doctor is None or doctor in d.specialty_title


def test_everyday_is_not_for_small_children_or_known_illness():
    from app.clinical.routing import classify_and_route

    assert not classify_and_route("I have a cold and runny nose", age_years=2).details.get("everyday")
    assert not classify_and_route("cough for 2 days", comorbidities=["Asthma"]).details.get("everyday")
