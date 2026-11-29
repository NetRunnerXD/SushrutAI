"""The working differential is carried and updated through every stage, never presented as confirmed."""
from app.conversation.differential import build_working_differential, differential_line, weave_into_reply


def _s(*names, lik="moderate"):
    return {"possible_conditions": [{"name_en": n, "name": n, "likelihood": lik} for n in names]}


def test_carried_into_question_only_turns_and_trends_tracked():
    hist = [{"role": "user", "content": "dizzy when standing"},
            {"role": "assistant", "content": "…", "structured": _s("Orthostatic hypotension", "Dehydration", "BPPV")}]
    # A pure follow-up-question turn has no new conditions: the earlier picture is still shown, unchanged
    carried = build_working_differential({"reply": "Does your vision go dark?"}, hist)
    assert [c["name_en"] for c in carried["conditions"]] == ["Orthostatic hypotension", "Dehydration", "BPPV"]
    assert carried["changed"] is False and all(c["confirmed"] is False for c in carried["conditions"])
    # New evidence re-ranks: anaemia appears, BPPV drops out (kept as "less likely now")
    hist.append({"role": "assistant", "content": "…", "structured": {"working_differential": carried}})
    upd = build_working_differential(_s("Dehydration", "Orthostatic hypotension", "Anaemia"), hist)
    trends = {c["name_en"]: (c["trend"], c["status"]) for c in upd["conditions"]}
    assert trends["Dehydration"] == ("up", "active")
    assert trends["Anaemia"] == ("new", "active")
    assert trends["BPPV"] == ("down", "less_likely")
    assert upd["changed"] is True


def test_renamed_condition_is_the_same_condition():
    """Seen live: 'Asthma' then 'Bronchial Asthma' must not show as one new and one less-likely condition."""
    hist = [{"role": "assistant", "content": "…", "structured": _s("Chronic Bronchitis", "Asthma")}]
    upd = build_working_differential(_s("Bronchial Asthma", "Chronic Bronchitis"), hist)
    got = {c["name_en"]: (c["trend"], c["status"]) for c in upd["conditions"]}
    assert got == {"Bronchial Asthma": ("up", "active"), "Chronic Bronchitis": ("down", "active")}


def test_routing_line_names_doctor_and_tests_once_then_on_change():
    from app.conversation.differential import routing_line

    rt = {"doctor_title": "Pulmonologist (Chest Physician)", "recommended_qualification": "MD / DNB Respiratory Medicine (x)",
          "urgency": "routine", "qualification_tier": "md_ms_dnb"}
    inv = [{"investigation_name": "Chest X-ray", "priority": "Routine"},
           {"investigation_name": "Sputum Examination (TB NAAT / AFB)", "priority": "Routine"},
           {"investigation_name": "Spirometry / PFT", "priority": "Conditional"}]
    line, said = routing_line(rt, inv, "en", "Thanks for telling me.")
    assert "Pulmonologist" in line and "Chest X-ray" in line and "Sputum Examination" in line
    assert "Spirometry" not in line and "(TB" not in line  # never conditional tests; short names
    hist = [{"role": "assistant", "content": "…", "structured": {"routing_said": said}}]
    assert routing_line(rt, inv, "en", "ok", hist)[0] is None  # unchanged: not repeated
    rt2 = {**rt, "doctor_title": "Cardiologist", "recommended_qualification": "DM Cardiology"}
    assert "Cardiologist" in routing_line(rt2, inv, "en", "ok", hist)[0]  # changed: said again
    bn, _ = routing_line(rt, inv, "bn", "ধন্যবাদ।")
    assert "দেখান" in bn and "পরীক্ষা" in bn
    assert routing_line({**rt, "qualification_tier": "emergency"}, inv, "en", "x")[0] is None


def test_no_clinical_content_means_no_card():
    assert build_working_differential({"reply": "Hello!"}, []) is None


def test_line_woven_before_the_closing_question_and_skipped_when_already_named():
    wd = build_working_differential(_s("Asthma", "Bronchitis"), [])
    line = differential_line(wd, "en", "Thanks for telling me.")
    assert "Asthma or Bronchitis" in line and "not a confirmed diagnosis" in line
    out = weave_into_reply("Thanks for telling me. Is it worse at night?", line)
    assert out.endswith("Is it worse at night?") and "Asthma" in out
    assert differential_line(wd, "en", "This sounds like asthma.") is None
    assert "বা" in differential_line(wd, "bn", "ধন্যবাদ।")
