"""Spoken record explanations (app/speech/record_explain.py): the fact sheet built from checked values, the Gemini 4
Live setup frame, and a whole session against a fake Google socket. No network."""
import asyncio
import json
from datetime import datetime
from types import SimpleNamespace

from app.speech import record_explain as rex
from tests.test_report_review import _doc


def test_low_value_gets_range_distance_meaning_and_trend():
    line, out = rex.lab_line("Haemoglobin", "718-7", 10.2, None, "g/dL", 12, 15, "L", None,
                             [(11.8, None, datetime(2026, 3, 1)), (11.0, None, datetime(2026, 7, 1))])
    assert out == "L"
    assert "Normal range on the report: 12 to 15 g/dL" in line
    assert "LOW, about 15% below the bottom of the range" in line
    assert "Oxygen-carrying protein" in line and "A low value can be seen when" in line
    assert "11.8 on 01 Mar 2026, 11 on 01 Jul 2026" in line and "it is lower." in line
    assert "far outside" not in line


def test_far_outside_and_recheck_and_no_range():
    line, out = rex.lab_line("Fasting glucose", "1558-6", 260, None, "mg/dL", 70, 100, None)
    assert out == "H" and "HIGH, about 160% above" in line and "far outside the usual range" in line
    line, out = rex.lab_line("Haemoglobin", "718-7", 102, None, "g/dL", 12, 15, "H", "implausible")
    assert out is None and "RECHECK" in line and "HIGH" not in line  # a misread value is not explained
    line, out = rex.lab_line("Urine colour", None, None, "pale yellow", None, None, None, None)
    assert out is None and "no normal range" in line


def _lr(name, loinc, v, unit, lo, hi, flag, doc="d1", when=datetime(2026, 11, 1)):
    return SimpleNamespace(test_name=name, loinc_code=loinc, value=v, value_text=None, unit=unit, ref_low=lo,
                           ref_high=hi, flag=flag, document_id=doc, observed_at=when)


def test_report_brief_lists_out_of_range_first_and_counts_the_rest():
    rows = [_lr("TSH", "3016-3", 2.1, "mIU/L", 0.4, 4.0, "N"), _lr("Haemoglobin", "718-7", 10.2, "g/dL", 12, 15, "L")]
    text, flagged = rex.lab_report_brief(rows, {}, when=datetime(2026, 11, 1), title="City Lab")
    assert flagged == ["Haemoglobin"]
    assert "lab report (City Lab), dated 01 Nov 2026. 2 values: 1 outside the normal range, 1 within it" in text
    body = text.split("\n")[2:]
    assert body[0].startswith("- Haemoglobin") and body[1].startswith("- TSH")


def test_prescription_brief_keeps_schedule_and_alerts():
    parsed = {"date": "12/11/2026", "diagnosis": ["Acute pharyngitis"],
              "medications": [{"name": "Azee", "strength": "500 mg",
                               "composition": [{"generic": "Azithromycin", "strength": "500", "unit": "mg"}],
                               "frequency": {"label": "1 morning, 0 afternoon, 0 night"}, "timing": "after_food",
                               "duration_days": 3}],
              "tests": ["CBC"], "advice": ["Warm saline gargles"], "follow_up": "after 5 days",
              "alerts": [{"type": "allergy", "text": "This prescription contains azithromycin, which is listed in your allergies."}]}
    text = rex.prescription_brief(parsed, when=None)
    assert "Diagnosis written on it: Acute pharyngitis." in text
    assert "- Azee 500 mg; contains Azithromycin 500mg; take: 1 morning, 0 afternoon, 0 night; after food; for 3 days." in text
    assert "Tests written: CBC." in text and "ALERT: This prescription contains azithromycin" in text


def test_setup_frame_is_audio_with_the_tool_language_and_facts(monkeypatch):
    brief = rex.Brief("lab_report", "City Lab", "RECORD FACTS\n- Haemoglobin: 10.2 g/dL.")
    s = rex.setup_message("gemini-4-live", brief, lang="bn")["setup"]
    assert s["model"] == "models/gemini-4-live"
    assert s["generationConfig"]["responseModalities"] == ["AUDIO"]  # Gemini 4 Live refuses TEXT
    assert s["tools"][0]["functionDeclarations"][0]["name"] == "answer_health_question"
    assert s["inputAudioTranscription"]["languageCodes"] == ["bn-IN"] and s["outputAudioTranscription"] == {}
    inst = s["systemInstruction"]["parts"][0]["text"]
    assert "ONLY in Bengali" in inst and inst.endswith("- Haemoglobin: 10.2 g/dL.")
    from app.config import get_settings
    assert get_settings().gemini_explain_live_model == "gemini-4-live"


# ---------------------------------------------------------------- whole session

class FakeGemini:
    """Stands in for Google's socket: replies to the setup and kickoff the way the Live API frames them."""

    def __init__(self, script):
        self.sent: list[dict] = []
        self.inbox: asyncio.Queue = asyncio.Queue()
        self.script = script
        self.closed = False

    async def send(self, raw):
        msg = json.loads(raw)
        self.sent.append(msg)
        for reply in self.script(msg):
            await self.inbox.put(reply)

    def __aiter__(self):
        return self

    async def __anext__(self):
        item = await self.inbox.get()
        if item is None:
            raise StopAsyncIteration
        return json.dumps(item)

    async def close(self):
        self.closed = True


class FakeBrowser:
    def __init__(self, start):
        self.start, self.out, self.closed = start, [], None
        self.done = asyncio.Event()

    async def accept(self):
        pass

    async def close(self, code=1000):
        self.closed = code

    async def receive_text(self):
        return json.dumps(self.start)

    async def receive(self):
        await self.done.wait()
        return {"type": "websocket.disconnect"}

    async def send_json(self, data):
        self.out.append(data)

    async def send_bytes(self, b):
        self.out.append(b)


async def _checked_report(client, guest):
    doc = await _doc(client, guest)
    await client.post(f"/reports/{doc}/confirm", headers=guest, json={"report_date": "2026-11-01", "title": "City Lab",
        "results": [{"test_name": "Haemoglobin", "loinc_code": "718-7", "value": 10.2, "unit": "g/dL", "ref_low": 12, "ref_high": 15},
                    {"test_name": "TSH", "loinc_code": "3016-3", "value": 2.1, "unit": "mIU/L", "ref_low": 0.4, "ref_high": 4.0}]})
    await client.post("/consents", json={"purposes": ["core_service", "history_storage", "cloud_llm_live"]}, headers=guest)
    return doc


async def test_session_speaks_first_and_routes_other_questions_with_the_record(client, guest, monkeypatch):
    doc = await _checked_report(client, guest)
    token = guest["Authorization"].split()[1]
    seen = {}

    async def fake_answer(db, cu, text, **kw):
        seen.update(kw, question=text)
        return SimpleNamespace(reply="Iron-rich foods such as dal and leafy greens can help.", red_flag=None,
                               kind="report_question", model="test")

    monkeypatch.setattr("app.llm.orchestrator.answer", fake_answer)
    browser = FakeBrowser({"type": "start", "refs": [f"doc:{doc}"], "lang": "hi"})
    gem = {}

    def script(msg):
        if "setup" in msg:
            return [{"setupComplete": {}}]
        if "clientContent" in msg:  # the kickoff: Gemini explains, then the person asks a question
            return [{"serverContent": {"outputTranscription": {"text": "आपका हीमोग्लोबिन थोड़ा कम है।"},
                                       "modelTurn": {"parts": [{"inlineData": {"data": "YWI="}}]}}},
                    {"serverContent": {"turnComplete": True}},
                    {"serverContent": {"inputTranscription": {"text": "क्या खाऊँ?"}}},
                    {"toolCall": {"functionCalls": [{"id": "c1", "name": "answer_health_question",
                                                     "args": {"question": "What should I eat for low haemoglobin?"}}]}}]
        if "toolResponse" in msg:
            return [None]
        return []

    async def connector(model, brief, **kw):
        ws = FakeGemini(script)
        gem["ws"], gem["model"], gem["brief"] = ws, model, brief
        from app.speech.gemini_live import LiveSession
        await ws.send(json.dumps(rex.setup_message(model, brief, lang=kw["lang"])))
        return LiveSession(ws=ws, mode="explain", lang=kw["lang"])

    task = asyncio.create_task(rex.serve(browser, token=token, profile_id=None, connector=connector))
    for _ in range(100):
        await asyncio.sleep(0.02)
        if any("toolResponse" in m for m in gem.get("ws", FakeGemini(lambda m: [])).sent):
            break
    await asyncio.sleep(0.05)
    browser.done.set()
    await asyncio.wait_for(task, 5)

    assert gem["model"] == "gemini-4-live"
    assert browser.out[0] == {"type": "brief", "kind": "lab_report", "title": "City Lab", "flagged": ["Haemoglobin"]}
    sent = gem["ws"].sent
    assert "setup" in sent[0] and sent[1]["clientContent"]["turns"][0]["parts"][0]["text"] == rex.KICKOFF
    assert b"ab" in browser.out  # the spoken audio reached the browser
    assert {"type": "output_transcript", "text": "आपका हीमोग्लोबिन थोड़ा कम है।"} in browser.out
    # the follow-up went to the checked answer with this report attached
    assert seen["hint_kind"] == "report_question" and "Haemoglobin: 10.2 g/dL" in seen["context"]
    assert seen["lang"] == "hi" and seen["history"][-1]["content"].startswith("आपका")
    tr = next(m for m in sent if "toolResponse" in m)["toolResponse"]["functionResponses"][0]
    assert tr["id"] == "c1" and tr["response"]["result"].startswith("Iron-rich foods")
    assert gem["ws"].closed


async def test_emergency_words_stop_the_explanation(client, guest):
    doc = await _checked_report(client, guest)
    token = guest["Authorization"].split()[1]
    browser = FakeBrowser({"type": "start", "refs": [f"doc:{doc}"], "lang": "en"})
    gem = {}

    def script(msg):
        if "setup" in msg:
            return [{"setupComplete": {}}]
        if msg.get("clientContent", {}).get("turns", [{}])[0].get("parts", [{}])[0].get("text") == rex.KICKOFF:
            return [{"serverContent": {"inputTranscription": {"text": "I have crushing chest pain and I can't breathe"}}}]
        return [None]

    async def connector(model, brief, **kw):
        from app.speech.gemini_live import LiveSession
        gem["ws"] = FakeGemini(script)
        await gem["ws"].send(json.dumps(rex.setup_message(model, brief, lang="en")))
        return LiveSession(ws=gem["ws"], mode="explain", lang="en")

    task = asyncio.create_task(rex.serve(browser, token=token, profile_id=None, connector=connector))
    await asyncio.sleep(0.3)
    browser.done.set()
    await asyncio.wait_for(task, 5)
    flags = [m for m in browser.out if isinstance(m, dict) and m.get("type") == "red_flag"]
    assert flags and "108" in flags[0]["text"]
    assert gem["ws"].sent[-1]["clientContent"]["turns"][0]["parts"][0]["text"].startswith("Stop. Say only this")


async def test_unchecked_report_and_missing_consent_are_refused(client, guest):
    doc = await _doc(client, guest)  # uploaded, values not checked yet
    token = guest["Authorization"].split()[1]
    b = FakeBrowser({"type": "start", "refs": [f"doc:{doc}"]})
    await rex.serve(b, token=token, profile_id=None)
    assert b.closed == 4403  # no Gemini Live consent yet
    await client.post("/consents", json={"purposes": ["core_service", "history_storage", "cloud_llm_live"]}, headers=guest)
    b = FakeBrowser({"type": "start", "refs": [f"doc:{doc}"]})
    await rex.serve(b, token=token, profile_id=None)
    assert b.out[0]["code"] == "not_checked"
    b = FakeBrowser({"type": "start", "refs": []})
    await rex.serve(b, token="", profile_id=None)
    assert b.closed == 4401


async def test_written_explain_this_gets_the_same_facts(client, guest):
    doc = await _checked_report(client, guest)
    from app.db import SessionLocal
    from app.llm.context_refs import resolve
    from app.security.auth import authenticate_token
    async with SessionLocal() as db:
        cu = await authenticate_token(guest["Authorization"].split()[1], db)
        text, hint = await resolve(db, cu, [f"doc:{doc}"])
    assert hint == "report_question"
    assert "What it measures: Oxygen-carrying protein" in text and "LOW, about 15% below" in text


def test_route_is_mounted():
    from app.routers.voice import router
    assert any(getattr(r, "path", "") == "/voice/explain" for r in router.routes)
