"""Times Firebase AI Logic from the PC: App Check debug-token exchange, then generateContent (no secrets printed)."""
import json
import sys
import time
import urllib.error
import urllib.request

cfg = json.load(open(sys.argv[1], encoding="utf-8"))
debug_token = sys.argv[2]
model = sys.argv[3] if len(sys.argv) > 3 else "gemini-3.8-flash"
project = cfg["project_info"]["project_id"]
client = next(c for c in cfg["client"] if c["client_info"]["android_client_info"]["package_name"] == "ai.sushrut.app")
app_id = client["client_info"]["mobilesdk_app_id"]
key = client["api_key"][0]["current_key"]


def post(url, body, headers):
    req = urllib.request.Request(url, data=json.dumps(body).encode(), method="POST",
                                 headers={"Content-Type": "application/json", **headers})
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=200) as r:
            return time.time() - t0, r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return time.time() - t0, e.code, e.read().decode()[:300]


dt, code, out = post(f"https://firebaseappcheck.googleapis.com/v1/projects/{project}/apps/{app_id}:exchangeDebugToken?key={key}",
                     {"debug_token": debug_token}, {})
print(f"App Check exchange: {dt:.1f} s, HTTP {code}")
if code != 200:
    print(out); sys.exit(1)
ac = out["token"]
url = f"https://firebasevertexai.googleapis.com/v1beta/projects/{project}/models/{model}:generateContent"
for i in range(2):
    dt, code, out = post(url, {"contents": [{"role": "user", "parts": [{"text": "Reply with the single word: ready"}]}]},
                         {"X-Goog-Api-Key": key, "X-Firebase-AppCheck": ac})
    text = out["candidates"][0]["content"]["parts"][0]["text"].strip() if code == 200 else out
    print(f"generateContent #{i + 1} ({model}): {dt:.1f} s, HTTP {code} → {text if code == 200 else text[:200]}")
