"""Fill the app's UI translations (res/values-<lang>/strings.xml) from the English strings with the Gemini API.

Only strings a language is missing are translated; existing translations are kept, so hand-corrected text stays.
Placeholders (%1$s, %d, %%) and line breaks must come back unchanged, or the string is retried and finally left
out (Android then shows the English text for it).

    GEMINI_API_KEY=... python tools/translate_strings.py            # all languages
    GEMINI_API_KEY=... python tools/translate_strings.py hi ta      # some
"""
from __future__ import annotations

import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

RES = Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "res"
LANGS = {  # the app's languages (conversation.Languages) minus English
    "hi": "Hindi", "bn": "Bengali", "mr": "Marathi", "te": "Telugu", "ta": "Tamil", "gu": "Gujarati",
    "kn": "Kannada", "ml": "Malayalam", "or": "Odia", "pa": "Punjabi (Gurmukhi script)", "as": "Assamese",
}
MODELS = ["gemini-3.5-flash", "gemini-3.5-flash-lite"]
URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
PH = re.compile(r"%(?:\d+\$)?[sdf]|%%")
CHUNK = 90

RULES = """You translate the screens of Sushrut AI, a voice-first health app for people in India, many of them
elderly or in villages. Translate each English UI string into {lang}.
- Plain, everyday spoken words that a person with little schooling understands; short, like the English.
- Native script only. Common English loan words people really use (doctor, BP, sugar, app, PDF) may stay.
- Keep exactly as they are: placeholders like %1$s %2$d %s %d %%, emoji, the names Sushrut AI, Gemini, Firebase,
  ABHA, FHIR, SOS, and phone numbers 108, 112, 14416.
- Keep line breaks (\\n) in the same places. Do not add quotes or notes.
The key names tell you where the text appears (nav_ = menu, btn = button, _hint = example text, _desc = screen reader).
Reply with one JSON object mapping every key to its translation."""


def unescape(v: str) -> str:
    out, i = [], 0
    while i < len(v):
        if v[i] == "\\" and i + 1 < len(v):
            nxt = v[i + 1]
            out.append({"n": "\n", "t": "\t"}.get(nxt, nxt)); i += 2
        else:
            out.append(v[i]); i += 1
    return "".join(out)


def escape(v: str) -> str:
    v = v.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")
    v = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return "\\" + v if v[:1] in ("@", "?") else v


def read(path: Path) -> dict[str, str]:
    if not path.exists():
        return {}
    return {e.get("name"): unescape(e.text or "") for e in ET.parse(path).getroot()
            if e.tag == "string" and e.get("translatable") != "false"}


# Each language's script (Unicode block). Seen in a first run: Kannada written in Latin letters ("namaskara"),
# Malayalam with Devanagari mixed in ("नमस्कारം"), Gujarati with a Latin syllable ("નમaste").
SCRIPT = {"hi": (0x0900, 0x097F), "mr": (0x0900, 0x097F), "bn": (0x0980, 0x09FF), "as": (0x0980, 0x09FF),
          "pa": (0x0A00, 0x0A7F), "gu": (0x0A80, 0x0AFF), "or": (0x0B00, 0x0B7F), "ta": (0x0B80, 0x0BFF),
          "te": (0x0C00, 0x0C7F), "kn": (0x0C80, 0x0CFF), "ml": (0x0D00, 0x0D7F)}
LATIN_OK = {"app", "ai", "ok", "sos", "pdf", "bp", "otp", "sms", "wi", "fi", "gps", "id", "qr", "abha", "fhir",
            "gemini", "firebase", "sushrut", "live", "mg", "ml", "kg", "cm", "mmhg", "mg/dl", "hb", "ecg", "x"}


def script_ok(code: str, src: str, dst: str) -> bool:
    lo, hi = SCRIPT[code]
    # letters from another Indian script (the danda । ॥ is shared by Bengali, Odia, Punjabi, Assamese...)
    if any(0x0900 <= ord(ch) <= 0x0DFF and not lo <= ord(ch) <= hi and ch not in "।॥" for ch in dst):
        return False
    # Latin words are fine only when the English has them (names, units) — not a transliteration like "namaskara"
    src_words = {w.lower() for w in re.findall(r"[A-Za-z]+", src)}
    text = PH.sub("", dst)
    if [w for w in re.findall(r"[A-Za-z]+", text) if w.lower() not in src_words | LATIN_OK]:
        return False
    # An English word glued to native letters is fine for names ("AIಗೆ", "Sushrut AIతో") but not for everyday
    # words ("urgentಆಗಿ", "phoneನಲ್ಲಿ") or a stray letter ("ಸಾಮಾನ್ಯIವಾಗಿ") — seen in Kannada
    for w in re.findall(rf"[A-Za-z]+(?=[{chr(lo)}-{chr(hi)}])|(?<=[{chr(lo)}-{chr(hi)}])[A-Za-z]+", text):
        if w.lower() not in LATIN_OK and not (len(w) > 1 and w[0].isupper()):
            return False
    return True


# Strings that rightly stay as in English (an address, a scheme's name, a helpline)
SAME_OK = {"settings_server_url_hint", "cat_mrp", "call_mental_health", "cat_janaushadhi"}


def ok(src: str, dst: str, code: str = "", key: str = "") -> bool:
    if not dst.strip() or sorted(PH.findall(src)) != sorted(PH.findall(dst)) or src.count("\n") != dst.count("\n"):
        return False
    # Copied English ("Language", "Doctor") is not a translation — seen in Kannada and Odia
    words = [w.lower() for w in re.findall(r"[A-Za-z]+", PH.sub("", src))]
    # ...nor is a version without any of the language's own letters ("settings", "sugar mg/dL")
    if code in SCRIPT and key not in SAME_OK and not any(SCRIPT[code][0] <= ord(ch) <= SCRIPT[code][1] for ch in dst) \
            and any(w.lower() not in LATIN_OK for w in re.findall(r"[A-Za-z]{3,}", PH.sub("", src))):
        return False
    if dst.strip().lower() == src.strip().lower() and key not in SAME_OK and any(w not in LATIN_OK for w in words):
        return False
    return script_ok(code, src, dst) if code in SCRIPT else True


def ask(lang: str, chunk: dict[str, str], key: str) -> dict[str, str]:
    body = {"messages": [{"role": "system", "content": RULES.format(lang=lang)},
                         {"role": "user", "content": json.dumps(chunk, ensure_ascii=False)}],
            "response_format": {"type": "json_object"}, "temperature": 0.2}
    last = ""
    for attempt in range(4):
        body["model"] = MODELS[0] if attempt < 2 else MODELS[1]
        req = urllib.request.Request(URL, json.dumps(body).encode(), {"Authorization": f"Bearer {key}",
                                                                       "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                text = json.load(r)["choices"][0]["message"]["content"]
            text = re.sub(r"^```(?:json)?\s*|\s*```$", "", text.strip())
            text = re.sub(r",\s*([}\]])", r"\1", text)      # a trailing comma (seen with Tamil)
            data = json.loads(text)
            return {k: v for k, v in data.items() if isinstance(v, str)}
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, KeyError) as e:
            last = str(e)[:120]
            time.sleep(4 * (attempt + 1))
    if len(chunk) > 1:   # one string can break the reply: split the batch until the rest goes through
        keys = list(chunk)
        half = len(keys) // 2
        return {**ask(lang, {k: chunk[k] for k in keys[:half]}, key), **ask(lang, {k: chunk[k] for k in keys[half:]}, key)}
    print(f"  {lang}: {list(chunk)[0]} failed ({last})", file=sys.stderr)
    return {}


def write(path: Path, order: list[str], values: dict[str, str]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    lines = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    lines += [f'    <string name="{k}">{escape(values[k])}</string>' for k in order if k in values]
    path.write_text("\n".join(lines + ["</resources>", ""]), encoding="utf-8")


def run(code: str, en: dict[str, str], key: str) -> str:
    path = RES / f"values-{code}" / "strings.xml"
    # Existing translations are kept unless they fail the checks (then they are translated again)
    have = {k: v for k, v in read(path).items() if k in en and ok(en[k], v, code, k)}
    todo = {k: v for k, v in en.items() if k not in have}
    for attempt in range(3):
        if not todo:
            break
        keys = list(todo)
        size = CHUNK if attempt == 0 else 12   # in big batches Kannada drifted into Latin letters; small ones hold
        for i in range(0, len(keys), size):
            part = {k: todo[k] for k in keys[i:i + size]}
            got = ask(LANGS[code], part, key)
            for k, src in part.items():
                if k in got and ok(src, got[k], code, k):
                    have[k] = got[k].strip()
        todo = {k: v for k, v in en.items() if k not in have}
    write(path, list(en), have)
    return f"{code}: {len(have)}/{len(en)} strings" + (f", English kept for {sorted(todo)}" if todo else "")


def main() -> None:
    key = os.environ.get("GEMINI_API_KEY", "")
    if not key:
        sys.exit("GEMINI_API_KEY not set")
    en = read(RES / "values" / "strings.xml")
    codes = sys.argv[1:] or list(LANGS)
    with ThreadPoolExecutor(max_workers=4) as pool:
        for line in pool.map(lambda c: run(c, en, key), codes):
            print(line)


if __name__ == "__main__":
    main()
