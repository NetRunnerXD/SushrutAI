"""Values that got worse in each of the last three reports (app/clinical/trends.py): the pure rules, no database."""
from datetime import date, datetime
from types import SimpleNamespace as P

from app.clinical import trends


def pts(*vals, source="lab", v2=None):
    """newest first, one per month"""
    return [P(at=datetime(2026, 12 - i, 1), value=v, value2=(v2[i] if v2 else None), source=source)
            for i, v in enumerate(vals)]


def test_hba1c_rising_three_reports_flags():
    f = trends.worsening("hba1c", pts(7.0, 6.5, 6.1), (4.0, 5.6))
    assert f and f["direction"] == "up" and f["outside_range"]
    assert [p["value"] for p in f["points"]] == [6.1, 6.5, 7.0]
    assert "gone up in each of the last 3 reports (6.1 → 6.5 → 7 %)" in trends.sentence(f, "HbA1c", "%")


def test_not_flagged_when_one_step_is_flat_or_small():
    assert trends.worsening("hba1c", pts(7.0, 6.5, 6.5), (4.0, 5.6)) is None
    assert trends.worsening("hba1c", pts(6.2, 6.1, 6.0), (4.0, 5.6)) is None  # 0.1 steps: lab wobble


def test_home_readings_do_not_count():
    assert trends.worsening("glucose_f", pts(140, 125, 110, source="home"), (70, 99)) is None


def test_inside_range_needs_a_big_change():
    assert trends.worsening("chol", pts(180, 170, 160), (None, 200)) is not None   # +12.5%
    assert trends.worsening("ldl", pts(96, 87, 79), (None, 100)) is not None
    assert trends.worsening("hb", pts(13.0, 13.4, 13.8), (12, 16)) is None          # -6%, still normal


def test_falling_is_worse_for_hdl_and_hb():
    f = trends.worsening("hdl", pts(34, 38, 42), (40, None))
    assert f and f["direction"] == "down" and f["outside_range"]


def test_bp_either_number():
    f = trends.worsening("bp", pts(132, 133, 132, v2=[96, 90, 84]), (None, 130), (None, 80))
    assert f and f["outside_range"] and f["points"][-1]["value2"] == 96


def test_one_reading_per_day_and_unknown_measure():
    same_day = [P(at=datetime(2026, 12, 1, 9), value=7.2, source="lab"),
                P(at=datetime(2026, 12, 1, 8), value=6.9, source="lab")] + pts(6.5, 6.1)[0:2]
    assert trends.worsening("hba1c", same_day, (4.0, 5.6)) is None  # two report days only: no flag
    assert trends.worsening("weight", pts(80, 78, 76), None) is None
