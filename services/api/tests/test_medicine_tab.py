"""Medicine tab: dose times, notes, supply, prescription line boxes, Kendras and their hours. Pure rules, no database."""
from datetime import date

from app.medicine import kendras
from app.medicine import schedule as sch
from app.ocr.transcript import from_structured, page_box

# ---------------------------------------------------------------- Jan Aushadhi Kendras
ROW = {"storeCode": "pmbjk00123", "latitude": "22.5726", "longitude": "88.3639", "pinCode": "700001",
       "districtName": "KOLKATA", "stateName": "WEST BENGAL", "kendraAddress": "12  College Street",
       "contactNumber": "98300 12345", "contactPerson": "Owner Name", "status": 1}


def test_from_pmbi_keeps_what_is_needed_and_drops_the_owner():
    k = kendras.from_pmbi(ROW)
    assert k.code == "PMBJK00123" and k.pin == "700001" and k.phone == "9830012345"
    assert k.district == "Kolkata" and k.address == "12 College Street"
    assert "Owner" not in str(vars(k))


def test_from_pmbi_skips_closed_and_bad_positions():
    assert kendras.from_pmbi({**ROW, "status": 0}) is None
    assert kendras.from_pmbi({**ROW, "latitude": "0", "longitude": "0"}) is None
    assert kendras.from_pmbi({**ROW, "latitude": "abc"}) is None


def test_nearest_sorted_and_capped(tmp_path):
    rows = [kendras.from_pmbi({**ROW, "storeCode": f"K{i}", "latitude": 22.5726 + i * 0.05}) for i in range(6)]
    rows.append(kendras.from_pmbi({**ROW, "storeCode": "FAR", "latitude": 28.61, "longitude": 77.21}))
    near = kendras.nearest(rows, 22.57, 88.36, n=3)
    assert [k["code"] for k in near] == ["K0", "K1", "K2"]
    assert near[0]["distance_km"] < near[1]["distance_km"] < near[2]["distance_km"]
    assert all(k["code"] != "FAR" for k in kendras.nearest(rows, 22.57, 88.36, n=10))
    p = tmp_path / "kendras.json"
    kendras.save(p, rows + rows[:1], fetched_at="2026-12-17")
    lst = kendras.load(p)
    assert len(lst.rows) == 7 and lst.fetched_at == "2026-12-17"


def test_from_osm_filters_by_name():
    data = {"elements": [
        {"type": "node", "lat": 22.58, "lon": 88.37, "tags": {"amenity": "pharmacy", "name": "Pradhan Mantri Bhartiya Janaushadhi Kendra", "phone": "+91 33 1234 5678"}},
        {"type": "way", "center": {"lat": 22.6, "lon": 88.4}, "tags": {"amenity": "pharmacy", "name": "Jan Aushadhi Store"}},
        {"type": "node", "lat": 22.575, "lon": 88.365, "tags": {"amenity": "pharmacy", "name": "Apollo Pharmacy"}},
    ]}
    out = kendras.from_osm(data, 22.57, 88.36)
    assert len(out) == 2 and out[0]["phone"] == "+91 33 1234 5678" and out[0]["distance_km"] < out[1]["distance_km"]


# ---------------------------------------------------------------- dose times follow meals
def test_dose_times_before_and_after_food():
    assert sch.dose_time("morning", "before_food", None) == "08:00"   # 30 min before breakfast at 08:30
    assert sch.dose_time("morning", "after_food", None) == "09:00"
    assert sch.dose_time("night", "after_food", None) == "21:00"      # after dinner at 20:30
    assert sch.dose_time("morning", None, None) == "08:00"            # the person's own slot time
    assert sch.dose_time("afternoon", None, {"afternoon": "15:00"}) == "15:00"


def test_dose_times_move_with_the_persons_slot():
    # someone whose morning reminder is 09:00 has breakfast an hour later too
    assert sch.dose_time("morning", "before_food", {"morning": "09:00"}) == "09:00"
    assert sch.dose_time("morning", "after_food", {"morning": "09:00"}) == "10:00"
    assert sch.dose_time("as_needed", None, None) is None


def test_dose_notes():
    assert sch.dose_note("morning", "before_food", "TAB") == "1 tablet · 30 min before breakfast"
    assert sch.dose_note("night", "after_food", "TAB") == "1 tablet · after dinner"
    assert sch.dose_note("morning", None, "CAP", 2) == "2 capsules"
    assert sch.dose_note("night", "bedtime", None) == "1 dose · at bedtime"


def test_slots_and_code():
    f = {"morning": 1, "afternoon": 0, "night": 1, "per_day": 2}
    assert sch.code(f) == "1-0-1"
    assert sch.slot_counts(f, "after_food") == {"morning": 1, "afternoon": 0, "night": 1, "bedtime": 0}
    assert sch.slot_counts({"morning": 0, "afternoon": 0, "night": 1, "per_day": 1}, "bedtime")["bedtime"] == 1
    assert sch.code({"per_day": None}) is None
    assert sch.per_day(f) == 2


def test_supply_counts_the_course_less_doses_taken():
    today = date(2026, 12, 20)
    s = sch.supply(per_day_n=1, start=today, end=date(2027, 1, 19), taken=1, today=today)
    assert (s.units_total, s.units_left, s.days_left, s.runs_out_on) == (30, 29, 29, date(2027, 1, 18))
    s = sch.supply(per_day_n=2, start=today, end=date(2027, 1, 19), taken=0, today=today)
    assert (s.days_left, s.runs_out_on) == (30, date(2027, 1, 19))
    assert sch.supply(per_day_n=1, start=today, end=None, taken=0, today=today).days_left is None


def test_saving_over_a_course():
    assert sch.saving(16, 1.10, 30) == 447
    assert sch.saving(1.0, 1.10, 30) is None
    assert sch.saving(None, 1.10, 30) is None


# ---------------------------------------------------------------- where each line is on the photo
def test_page_box_converts_and_rejects():
    assert page_box([250, 100, 300, 900]) == [0.1, 0.25, 0.8, 0.05]
    assert page_box([300, 100, 300, 900]) is None          # no height
    assert page_box([1, 2, 3]) is None
    assert page_box("box") is None
    assert page_box([-10, 0, 2000, 500]) == [0.0, 0.0, 0.5, 1.0]


def test_structured_read_keeps_boxes():
    raw = {"is_prescription": True, "doctor_name": "Dr. A. Sharma", "doctor_box_2d": [60, 40, 140, 900],
           "medicines": [{"as_written": "Tab. Pan 40 1-0-0 x 30 days before food", "name": "Pan 40",
                          "legibility": "clear", "box_2d": [400, 50, 480, 950]},
                         {"as_written": "Tab. Glycomet 500 1-0-1", "name": "Glycomet 500", "legibility": "clear"}]}
    out = from_structured(raw)
    assert out["medicines"][0]["box"] == [0.05, 0.4, 0.9, 0.08]
    assert out["medicines"][1]["box"] is None
    assert out["doctor_box"] == [0.04, 0.06, 0.86, 0.08]


# ---------------------------------------------------------------- opening hours from the map
def test_open_status_simple_forms():
    assert kendras.open_status("Mo-Sa 09:00-21:00; Su off", 0, "14:00") == {"open": True, "until": "21:00"}
    assert kendras.open_status("Mo-Sa 09:00-21:00; Su off", 6, "14:00") == {"open": False, "opens": None}
    assert kendras.open_status("09:00-13:00,17:00-21:00", 3, "15:00") == {"open": False, "opens": "17:00"}
    assert kendras.open_status("24/7", 2, "03:00")["open"] is True
    assert kendras.open_status("sunrise-sunset", 2, "12:00") is None   # not guessed
    assert kendras.open_status(None, 2, "12:00") is None


# ---------------------------------------------------------------- the tab end to end (API)
async def _saved_rx(guest):
    import json

    from app.db import SessionLocal
    from app.models import Prescription
    from tests.conftest import current_user_for

    cu = await current_user_for(guest)
    parsed = {"doctor": {"name": "Dr. A. Sharma", "qualification": "MD", "clinic": "City Care Clinic"}, "date": "12 Dec 2026",
              "medications": [
                  {"name": "Glycomet", "strength": "500", "form": "TAB", "frequency": {"morning": 1, "afternoon": 0, "night": 1, "per_day": 2},
                   "timing": "after_food", "duration_days": 30, "composition": [{"generic": "metformin", "strength": 500, "unit": "mg"}],
                   "box": [0.05, 0.3, 0.9, 0.1]},
                  {"name": "Pan", "strength": "40", "form": "TAB", "frequency": {"morning": 1, "afternoon": 0, "night": 0, "per_day": 1},
                   "timing": "before_food", "duration_days": 30, "composition": [{"generic": "pantoprazole", "strength": 40, "unit": "mg"}]}],
              "alerts": []}
    async with SessionLocal() as db:
        rx = Prescription(user_id=cu.id, parsed_enc=cu.cipher.enc(json.dumps(parsed)), pipeline_version="test")
        db.add(rx)
        await db.commit()
        return rx.id


async def test_medicine_tab_doses_supply_and_undo(client, guest):
    rx = await _saved_rx(guest)
    assert (await client.get("/me/medicine-tab", headers=guest)).json()["medicines"] == []
    r = await client.post(f"/prescriptions/{rx}/confirm", headers=guest)
    assert r.status_code == 200 and r.json()["status"] == "confirmed"
    assert r.json()["medications"][0]["box"] == [0.05, 0.3, 0.9, 0.1]

    d = (await client.get("/me/doses", headers=guest)).json()
    got = [(i["time"], i["name"], i["section"], i["note"]) for i in d["items"]]
    assert got == [("08:00", "Pan 40", "morning", "1 tablet · 30 min before breakfast"),
                   ("09:00", "Glycomet 500", "morning", "1 tablet · after breakfast"),
                   ("21:00", "Glycomet 500", "night", "1 tablet · after dinner")]
    assert d["progress"] == {"done": 0, "total": 3} and d["today"] == d["day"]

    pan = d["items"][0]
    r = await client.post("/me/doses", json={"medication_id": pan["medication_id"], "slot": "morning", "status": "taken"}, headers=guest)
    assert r.status_code == 200
    d = (await client.get("/me/doses", headers=guest)).json()
    assert d["items"][0]["status"] == "taken" and len(d["items"][0]["marked_at"]) == 5 and d["progress"]["done"] == 1

    ov = (await client.get("/me/medicine-tab", headers=guest)).json()
    by = {m["name"]: m for m in ov["medicines"]}
    assert by["Pan 40"]["supply"]["days_left"] == 29 and by["Glycomet 500"]["supply"]["days_left"] == 30
    assert by["Pan 40"]["salt"] == "Pantoprazole 40 mg" and by["Pan 40"]["code"] == "1-0-0"
    assert by["Pan 40"]["doctor"] == "Dr. A. Sharma" and by["Pan 40"]["rx_id"] == rx
    assert by["Glycomet 500"]["slots"] == {"morning": 1, "afternoon": 0, "night": 1, "bedtime": 0}
    assert [h["note"] for h in by["Pan 40"]["how_to_take"]] == ["1 tablet · 30 min before breakfast"]

    det = (await client.get(f"/me/medicine-tab/{by['Pan 40']['id']}", headers=guest)).json()
    assert [o["name"] for o in det["with_others"]] == ["Glycomet 500"]
    assert (await client.get("/me/medicine-tab/nope", headers=guest)).status_code == 404

    ics = (await client.get("/me/reminders.ics", headers=guest)).text
    assert "T080000" in ics and "T090000" in ics and "T210000" in ics

    r = await client.post(f"/prescriptions/{rx}/undo", headers=guest)
    assert r.status_code == 200 and r.json()["status"] == "draft"
    assert (await client.get("/me/medicine-tab", headers=guest)).json()["medicines"] == []
    assert (await client.get("/me/doses", headers=guest)).json()["items"] == []
    fu = (await client.get("/me/follow-ups", headers=guest)).json()
    assert not any("Glycomet" in str(f) for f in fu)


async def test_undo_only_soon_after_saving(client, guest):
    from datetime import timedelta

    from app.db import SessionLocal
    from app.models import Prescription
    from app.models import _now as utcnow

    rx = await _saved_rx(guest)
    await client.post(f"/prescriptions/{rx}/confirm", headers=guest)
    async with SessionLocal() as db:
        row = await db.get(Prescription, rx)
        row.confirmed_at = utcnow() - timedelta(hours=2)
        await db.commit()
    assert (await client.post(f"/prescriptions/{rx}/undo", headers=guest)).status_code == 409
    assert len((await client.get("/me/medicine-tab", headers=guest)).json()["medicines"]) == 2
