#!/usr/bin/env python3
"""
Records Sushrut AI's spoken introduction (also the reply to "hello" / "who are you") in every app language with
Gemini Live native audio (the same Live model and voice the app talks with), checks each take against the text, and
bundles it in the Android app:

  apps/android/app/src/main/res/raw/intro_<lang>.m4a    AAC-LC mono, 64 kbps, silence trimmed, about -16 LUFS
  apps/android/app/src/main/assets/intro/<lang>.json    text, duration, per-word start times, amplitude envelope

The API key is read from the environment (GEMINI_TTS_API_KEY) and is never written anywhere. Needs `websockets`
(pip install websockets) and ffmpeg.

  python3 tools/gen_intro_tts.py                       # all languages
  python3 tools/gen_intro_tts.py --langs bn,hi         # some of them
"""
import argparse, base64, json, math, os, re, struct, subprocess, sys, time, unicodedata, urllib.request, wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TEXTS = json.loads((ROOT / "tools/intro_texts.json").read_text(encoding="utf-8"))
RAW = ROOT / "apps/android/app/src/main/res/raw"
ASSETS = ROOT / "apps/android/app/src/main/assets/intro"
MODEL = "gemini-3.8-live"   # the app's default Live model (core/data Settings.DEFAULT_LIVE_MODEL)
VOICE = "Aoede"             # the app's default Live voice (FirebaseLiveSession)
BCP47 = {k: f"{k}-IN" for k in ["en", "bn", "hi", "ta", "te", "mr", "gu", "kn", "ml", "or", "pa", "as"]}
LANG_NAMES = {"en": "Indian English", "bn": "Bengali", "hi": "Hindi", "ta": "Tamil", "te": "Telugu", "mr": "Marathi",
              "gu": "Gujarati", "kn": "Kannada", "ml": "Malayalam", "or": "Odia", "pa": "Punjabi", "as": "Assamese"}
MAX_TAKES = 5
MAX_MS = 17_000            # longer reads as dragging: record again
LIVE_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
RATE = 24_000
FRAME_MS = 30  # the app's audio frame; one envelope value per frame


def instruction(lang: str) -> str:
    name = LANG_NAMES[lang]
    return (f"You are the voice of Sushrut AI, recording its greeting. When you receive a text, say it aloud in {name} "
            "exactly as written, word for word, warmly and calmly like a caring doctor, at a natural conversational pace. "
            "Do not add, drop, translate, reorder or change any word, and say nothing before or after it. "
            "Say the name 'Sushrut AI' as 'Sushrut A-I'.")


def live_take(text: str, lang: str, voice: str, model: str):
    """One Live turn: returns (24 kHz PCM, the model's own transcript of what it said)."""
    import asyncio, websockets

    async def run():
        hdr = {"x-goog-api-key": os.environ["GEMINI_TTS_API_KEY"]}
        async with websockets.connect(LIVE_URL, additional_headers=hdr, max_size=None) as ws:
            await ws.send(json.dumps({"setup": {
                "model": f"models/{model}",
                "generationConfig": {"responseModalities": ["AUDIO"], "speechConfig": {
                    "voiceConfig": {"prebuiltVoiceConfig": {"voiceName": voice}}, "languageCode": BCP47[lang]}},
                "systemInstruction": {"parts": [{"text": instruction(lang)}]},
                "outputAudioTranscription": {}}}))
            first = json.loads(await asyncio.wait_for(ws.recv(), 30))
            if "setupComplete" not in first:
                raise RuntimeError(f"setup refused: {list(first)}")
            await ws.send(json.dumps({"clientContent": {"turns": [{"role": "user", "parts": [{"text": text}]}], "turnComplete": True}}))
            pcm, said = bytearray(), []
            while True:
                m = json.loads(await asyncio.wait_for(ws.recv(), 60))
                sc = m.get("serverContent", {})
                for p in sc.get("modelTurn", {}).get("parts", []):
                    if "inlineData" in p:
                        pcm += base64.b64decode(p["inlineData"]["data"])
                if "outputTranscription" in sc:
                    said.append(sc["outputTranscription"].get("text", ""))
                if sc.get("turnComplete"):
                    return bytes(pcm), "".join(said)
    return asyncio.run(run())


def norm_words(s: str) -> list:
    s = unicodedata.normalize("NFC", s).lower().replace("’", "'")
    s = re.sub(r"sushrut\s*a\.?\s*-?\s*i\b\.?|sushrut", " name ", s)
    s = "".join(c if unicodedata.category(c)[0] in "LMN" or c in "' " else " " for c in s)
    for short, full in (("i'm", "i am"), ("what's", "what is"), ("you're", "you are"), ("it's", "it is")):
        s = re.sub(rf"\b{re.escape(short)}\b", full, s)
    return s.replace("'", " ").split()


def check(target: str, said: str) -> float:
    """How closely the model's transcript matches the text (1.0: every word; the name may be in any script)."""
    import difflib
    t, h = norm_words(target), norm_words(said)
    # The transcript writes the name in the language's own script: drop the name and its neighbours' spellings
    name_like = re.compile(r"^(name|ai|এআই|এ\.আই|सुश्रुत|एआई|সুশ্রুত|সুশ্ৰুত|.*ुश्रुत.*|.*ুশ্রুত.*)$")
    t = [w for w in t if not name_like.match(w)]
    h = [w for w in h if not name_like.match(w)]
    return difflib.SequenceMatcher(None, "".join(t), "".join(h)).ratio()


# Tried in turn: the free tier limits each model separately
ASR_MODELS = ["gemini-3-flash-preview", "gemini-3.5-flash", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-flash-latest"]


def transcribe(pcm: bytes, lang: str) -> str:
    """An independent transcript of the take (Live's own transcript repeats the text it was given, so it can't check)."""
    import io
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE); w.writeframes(pcm)
    body = {"contents": [{"parts": [
        {"inlineData": {"mimeType": "audio/wav", "data": base64.b64encode(buf.getvalue()).decode()}},
        {"text": f"Transcribe this {LANG_NAMES[lang]} speech exactly as spoken, word for word, in the language's own script "
                 "(write the assistant's name as 'Sushrut AI'). Include every word, even if cut off. Output only the transcript."}]}],
        "generationConfig": {"temperature": 0}}
    for attempt in range(8):
        model = ASR_MODELS[attempt % len(ASR_MODELS)]
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"
        req = urllib.request.Request(url, json.dumps(body).encode(),
                                     {"Content-Type": "application/json", "x-goog-api-key": os.environ["GEMINI_TTS_API_KEY"]})
        try:
            d = json.load(urllib.request.urlopen(req, timeout=120))
            return "".join(p.get("text", "") for p in d["candidates"][0]["content"]["parts"])
        except Exception as e:
            print(f"  {lang}: transcription with {model} failed ({getattr(e, 'code', type(e).__name__)})", file=sys.stderr)
            time.sleep(60 if attempt % len(ASR_MODELS) == len(ASR_MODELS) - 1 else 5)
    return ""


def ending_ok(target: str, heard: str) -> bool:
    """The take wasn't cut short: the last words of the text are at the end of what was heard."""
    import difflib
    t, h = "".join(norm_words(target))[-12:], "".join(norm_words(heard))[-16:]
    return difflib.SequenceMatcher(None, t, h).find_longest_match(0, len(t), 0, len(h)).size >= 6


def differing_words(target: str, heard: str) -> list:
    """Words of the text that were said differently (spelling variants such as কি/কী count as the same)."""
    import difflib
    name_like = re.compile(r"^(name|ai|a|i|এআই|এ|আই|एआई|ए|आई|.*ुश्रुत.*|.*ुश्रुत.*|.*ুশ্রুত.*|.*ুশ্ৰুত.*|.*ஷ்ருத்.*|.*శ్రుత్.*|.*ಶ್ರುತ.*|.*ശ്രുത്.*|.*ଶ୍ରୁତ.*|.*ਸ਼ਰੁਤ.*|.*શ્રુત.*)$")
    t = [w for w in norm_words(target) if not name_like.match(w)]
    h = [w for w in norm_words(heard) if not name_like.match(w)]
    out = []
    for op, a0, a1, b0, b1 in difflib.SequenceMatcher(None, t, h, autojunk=False).get_opcodes():
        if op == "equal":
            continue
        tw, hw = t[a0:a1], h[b0:b1]
        skel = lambda w: "".join(c for c in unicodedata.normalize("NFD", w) if unicodedata.category(c)[0] != "M")
        if op == "replace" and len(tw) == len(hw) and all(skel(x) == skel(y) or difflib.SequenceMatcher(None, x, y).ratio() >= 0.75
                                                          for x, y in zip(tw, hw)):
            continue
        if op == "replace" and difflib.SequenceMatcher(None, "".join(tw), "".join(hw)).ratio() >= 0.85:
            continue  # the same words split or joined differently
        out.append((" ".join(tw), " ".join(hw)))
    return out


def tts(text: str, lang: str, voice: str, model: str) -> bytes:
    """Records takes until one says the text (transcript check) at a natural pace; returns the best one."""
    best = None
    for take in range(1, MAX_TAKES + 1):
        try:
            pcm, said = live_take(text, lang, voice, model)
        except Exception as e:
            code = getattr(e, "code", "") or getattr(getattr(e, "rcvd", None), "code", "") or type(e).__name__
            print(f"  {lang} take {take}: failed ({code}); waiting 60 s", file=sys.stderr)
            time.sleep(60)
            continue
        ms = len(pcm) / 2 / RATE * 1000
        heard = transcribe(pcm, lang) if 4_000 < ms <= MAX_MS * 1.3 else ""
        score = check(text, heard)
        diff = differing_words(text, heard) if heard else [("?", "?")]
        ok = not diff and ending_ok(text, heard) and 4_000 < ms <= MAX_MS
        print(f"  {lang} take {take}: {ms / 1000:.1f} s, match {score:.2f}, differs {diff}{'' if ok else ' -> again'}", file=sys.stderr)
        score = score - 0.05 * len(diff)
        (Path(TAKES) / f"{lang}_take{take}.txt").write_text(f"LIVE: {said}\nHEARD: {heard}\n", encoding="utf-8")
        if best is None or (score, -ms) > (best[1], -best[2]):
            best = (pcm, score, ms, take)
        if ok:
            break
        time.sleep(6)
    if best is None:
        raise SystemExit(f"no take for {lang}")
    TAKE_LOG[lang] = {"takes": take, "kept": best[3], "match": round(best[1], 3), "seconds": round(best[2] / 1000, 1)}
    return best[0]


TAKES = "."
TAKE_LOG = {}


def write_wav(path: Path, pcm: bytes, rate: int = RATE):
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate); w.writeframes(pcm)


def read_pcm(path: Path) -> list:
    with wave.open(str(path)) as w:
        raw = w.readframes(w.getnframes())
    return list(struct.unpack(f"<{len(raw) // 2}h", raw))


def ff(*args):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", *args], check=True)


def master(src: Path, out_wav: Path):
    """Trim leading/trailing silence (keep 60 ms of air), normalise to about -16 LUFS, 24 kHz mono."""
    trim = ("silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.06,"
            "areverse,silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.12,areverse")
    ff("-i", str(src), "-af", f"{trim},loudnorm=I=-16:TP=-1.5:LRA=11", "-ar", str(RATE), "-ac", "1", str(out_wav))


def envelope(samples: list) -> list:
    """RMS per 30 ms frame, scaled 0..100 against the loud parts of the clip (the orb's level while it plays)."""
    n = RATE * FRAME_MS // 1000
    rms = [math.sqrt(sum(s * s for s in samples[i:i + n]) / max(1, len(samples[i:i + n]))) / 32768 for i in range(0, len(samples), n)]
    ref = sorted(rms)[int(len(rms) * 0.95)] or 1e-6
    return [min(100, round(100 * r / ref)) for r in rms]


def weight(word: str) -> float:
    """Rough spoken length: vowels and vowel signs (syllables) for Indic scripts, vowel groups for Latin."""
    letters = [c for c in word if unicodedata.category(c)[0] in "LM"]
    if not letters:
        return 0.3
    if all(ord(c) < 0x250 for c in letters):
        w = word.lower()
        if w.strip(".,!?'’") in ("ai",):
            return 2.0  # "A-I"
        return max(1, len(re.findall(r"[aeiouy]+", w)))
    syl = sum(1 for c in letters if unicodedata.category(c) in ("Lo",) and "VOWEL" in unicodedata.name(c, "")) \
        + sum(1 for c in letters if "VOWEL SIGN" in unicodedata.name(c, ""))
    consonants = sum(1 for c in letters if "LETTER" in unicodedata.name(c, "") and "VOWEL" not in unicodedata.name(c, ""))
    return max(1.0, 0.6 * consonants + 0.4 * syl)


def word_times(text: str, samples: list) -> list:
    """
    Start time (ms) of each word. Pauses in the audio are matched, in order, to the punctuation in the text, and the
    words between two pauses share the speech between them by their syllable weight.
    """
    words = text.split()
    n = RATE * 20 // 1000
    loud = [math.sqrt(sum(s * s for s in samples[i:i + n]) / n) / 32768 > 0.012 for i in range(0, len(samples) - n, n)]
    gaps, run = [], 0
    for i, v in enumerate(loud + [True]):
        if not v: run += 1
        else:
            if run * 20 >= 140: gaps.append(((i - run) * 20, i * 20))
            run = 0
    breaks = [i for i, w in enumerate(words[:-1]) if re.search(r"[.!?।,—:;]$", w) or words[i + 1] in ("—",)]
    # The biggest pauses, as many as there are punctuation breaks, in time order
    chosen = sorted(sorted(gaps, key=lambda g: g[0] - g[1])[:len(breaks)])
    pairs = list(zip(breaks, chosen))
    starts, seg_start_word, seg_start_ms = [0.0] * len(words), 0, 0.0
    total = len(samples) * 1000 / RATE
    for b, (g0, g1) in pairs + [(len(words) - 1, (total, total))]:
        seg = list(range(seg_start_word, b + 1))
        ws = [weight(words[i]) for i in seg]
        t, span = seg_start_ms, max(1.0, g0 - seg_start_ms)
        for i, w in zip(seg, ws):
            starts[i] = t; t += span * w / sum(ws)
        seg_start_word, seg_start_ms = b + 1, g1
    return [round(s) for s in starts]


def build(lang: str, voice: str, model: str, work: Path, encode_to: Path = None):
    text = TEXTS[lang]
    work.mkdir(parents=True, exist_ok=True)
    raw_wav = work / f"{lang}_{voice}_{model}.raw.wav"
    if not raw_wav.exists():
        write_wav(raw_wav, tts(text, lang, voice, model))
    mastered = work / f"{lang}_{voice}_{model}.wav"
    master(raw_wav, mastered)
    samples = read_pcm(mastered)
    if encode_to is None:
        return mastered
    RAW.mkdir(parents=True, exist_ok=True); ASSETS.mkdir(parents=True, exist_ok=True)
    ff("-i", str(mastered), "-c:a", "aac", "-b:a", "64k", "-ac", "1", "-ar", str(RATE), "-movflags", "+faststart",
       "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact", str(RAW / f"intro_{lang}.m4a"))
    meta = {"lang": lang, "text": text, "voice": voice, "model": model, "durationMs": round(len(samples) * 1000 / RATE),
            "frameMs": FRAME_MS, "words": word_times(text, samples), "envelope": envelope(samples)}
    (ASSETS / f"{lang}.json").write_text(json.dumps(meta, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"{lang}: {meta['durationMs']} ms, {(RAW / f'intro_{lang}.m4a').stat().st_size // 1024} KB")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--voice", default=VOICE); ap.add_argument("--model", default=MODEL)
    ap.add_argument("--langs", default=",".join(TEXTS))
    ap.add_argument("--work", default=str(ROOT.parent / "scratch/live-intro"))
    a = ap.parse_args()
    work = Path(a.work); work.mkdir(parents=True, exist_ok=True); TAKES = str(work)
    for lang in a.langs.split(","):
        build(lang, a.voice, a.model, work, encode_to=RAW)
        log = work / "takes.json"
        old = json.loads(log.read_text()) if log.exists() else {}
        old.update(TAKE_LOG); log.write_text(json.dumps(old, indent=1))
