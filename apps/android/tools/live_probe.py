"""Open a Gemini Live session through Firebase AI Logic the way the app does, and print why it ends.

The app's Firebase library only says "the channel was closed by the server"; this shows the server's close code
and reason (quota, unknown model, App Check, bad setup …).

    python live_probe.py <google-services.json> <App Check debug token> [model] [--tool]
    (needs the `websockets` package — the API's venv has it)
"""
import asyncio
import json
import sys
import time
import urllib.request

import websockets

cfg_path, debug_token = sys.argv[1], sys.argv[2]
model = next((a for a in sys.argv[3:] if not a.startswith("--")), "gemini-3.8-live")
with_tool = "--tool" in sys.argv

cfg = json.load(open(cfg_path, encoding="utf-8"))
project = cfg["project_info"]["project_id"]
client = cfg["client"][0]
app_id = client["client_info"]["mobilesdk_app_id"]
key = client["api_key"][0]["current_key"]


def app_check_token() -> str:
    req = urllib.request.Request(
        f"https://firebaseappcheck.googleapis.com/v1/projects/{project}/apps/{app_id}:exchangeDebugToken?key={key}",
        data=json.dumps({"debugToken": debug_token}).encode(), method="POST", headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)["token"]


async def main() -> None:
    ac = app_check_token()
    url = f"wss://firebasevertexai.googleapis.com/ws/google.firebase.vertexai.v1beta.GenerativeService/BidiGenerateContent?key={key}"
    headers = {"x-goog-api-key": key, "X-Firebase-AppCheck": ac, "X-Firebase-AppId": app_id}
    setup = {"model": f"projects/{project}/models/{model}",
             "generationConfig": {"responseModalities": ["AUDIO"]},
             "inputAudioTranscription": {}, "outputAudioTranscription": {}}
    if with_tool:
        setup["tools"] = [{"functionDeclarations": [{"name": "answer_health_question", "description": "probe",
                                                     "parameters": {"type": "OBJECT", "properties": {"question": {"type": "STRING"}},
                                                                    "required": ["question"]}}]}]
    t0 = time.time()
    try:
        async with websockets.connect(url, additional_headers=headers, max_size=None) as ws:
            await ws.send(json.dumps({"setup": setup}))
            print(f"[{time.time() - t0:.1f}s] sent setup for {model}")
            await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": "Say hello in one short sentence."}]}],
                                                        "turnComplete": True}}))
            audio = 0
            async for msg in ws:
                m = json.loads(msg)
                if "setupComplete" in m:
                    print(f"[{time.time() - t0:.1f}s] setupComplete")
                sc = m.get("serverContent", {})
                for p in sc.get("modelTurn", {}).get("parts", []):
                    if "inlineData" in p:
                        audio += len(p["inlineData"].get("data", ""))
                if sc.get("outputTranscription"):
                    print(f"[{time.time() - t0:.1f}s] said: {sc['outputTranscription'].get('text', '')!r}")
                if sc.get("turnComplete"):
                    print(f"[{time.time() - t0:.1f}s] turnComplete, audio chars={audio} — Live works")
                    return
                if "goAway" in m or "error" in m:
                    print(f"[{time.time() - t0:.1f}s] {json.dumps(m)[:400]}")
    except websockets.ConnectionClosed as e:
        print(f"[{time.time() - t0:.1f}s] CLOSED by server: code={e.rcvd.code if e.rcvd else None} reason={e.rcvd.reason if e.rcvd else ''!r}")
    except websockets.InvalidStatus as e:
        print(f"handshake refused: HTTP {e.response.status_code} {e.response.body[:300] if e.response.body else ''}")


asyncio.run(main())
