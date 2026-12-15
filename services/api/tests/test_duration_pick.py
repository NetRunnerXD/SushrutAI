from app.clinical.temporal import corrected_after, extract_temporal


def test_corrected_or_longer_duration_wins():
    assert "week" in extract_temporal("weak for two days, likely for the past few weeks").duration_text
    assert extract_temporal("headache for 2 days, but on and off for a month").duration_days == 30.0
    assert extract_temporal("headache for 3 days").duration_text == "3 days"
    t = "Fever for 3 days. Actually it's been 2 weeks."
    assert corrected_after(t, t.index("days"))
    assert not corrected_after("Fever for 3 days.", 0)
