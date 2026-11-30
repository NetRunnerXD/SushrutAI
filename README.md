<p align="center">
  <img src="apps/web/public/brand/logo-mark-512.png" alt="SushrutAI logo" width="96">
</p>

<h1 align="center">SushrutAI for Android</h1>

<p align="center"><b>Let your voice lead the way to better health.</b><br>
A voice-first health companion app for India. Speak to your phone in Hindi, Bengali, Tamil or 9 other languages, and it spots
emergencies, asks the right follow-up questions, and tells you which doctor and which tests you need.</p>

<p align="center">
  <a href="releases/SushrutAI-0.1.0.apk"><b>📱 Download the APK</b></a> ·
  <a href="#"><b>▶️ Demo video (3 min)</b></a> <!-- TODO: add the YouTube link (public or unlisted) --> ·
  <a href="#"><b>📊 Pitch deck (PDF)</b></a> <!-- TODO: add the pitch-deck PDF link --> ·
  <a href="https://sushrut-ai-orcin.vercel.app"><b>🌐 Web companion</b></a>
</p>

<p align="center">
  Android 8.0+ · <b>6.7 MB</b> app · Works offline for emergencies · 12 languages · Kotlin + Jetpack Compose
</p>

> ⚕️ SushrutAI gives health **information**, not a diagnosis or prescription. In an emergency call **108 / 112**.
> For mental-health support call Tele-MANAS **14416**.

<!-- IMAGE PLACEHOLDER: 3 phone screenshots side by side — home with the voice orb, live conversation, doctor & tests
     card (save as docs/images/android-hero.png, then replace this block with
     ![SushrutAI on Android](docs/images/android-hero.png)) -->
> 🖼️ *Image placeholder: three Android screens — voice orb home · live conversation · doctor & tests — `docs/images/android-hero.png`*

---

## The problem

When someone in India falls ill, the first advice is usually an English web search, a WhatsApp forward or a long
clinic queue. Many people cannot easily describe a symptom in writing, read a prescription, or know which doctor to see.

- **50 crore teleconsultations on eSanjeevani** (*PIB, October 2026*): Indians already trust remote care. What is
  missing is help that listens in their own language and knows when to send them to a doctor.
- **42.7% of health spending is out of pocket** (*National Health Accounts 2023-24*), so a wrong first step costs families money.
- **98% of India's 886 million internet users use Indic languages**, and 488 million are rural (*IAMAI–Kantar, Internet in India 2024*).

**Who it is for:** older people, families caring for a parent, and anyone who finds it easier to speak than to type
English. ASHA workers and clinics are the next users.

**Why a voice-first phone app:** the phone is the one device nearly every family has. Typing symptoms in English is
the barrier; speaking in your own language removes it, and a spoken answer works for people who cannot read a long
screen of text.

## What the app does

Five real workflows, all working on the phone today:

1. **Talk about a symptom.** Tap the orb and say *"Baba feels dizzy and his knee hurts"* in Bengali. The app asks one
   question at a time, like a doctor would, then gives possible causes, how urgent it is, the right specialist (with
   NMC qualification) and the tests to ask for.
2. **Catch emergencies first, even offline.** The red-flag rules run **inside the app**, before any AI model, in every
   language. Chest pain, stroke signs or self-harm get **108 / 112 / 14416** at once, with no network needed.
3. **Read a prescription or lab report.** Photograph it; the app reads the medicines, then finds a cheaper
   **Jan Aushadhi** option with the same salt.
4. **Look after the whole family.** Family profiles, medicine reminders, vaccines and pregnancy check-ups, a daily
   check-in and a timeline; a visit-summary PDF and FHIR R4 export for the doctor.
5. **Built for every phone and every user.** Elderly mode, slower speech, text up to 160%, high-contrast theme,
   TalkBack labels, and an emergency screen that opens the dialer (it never auto-calls).

<!-- IMAGE PLACEHOLDER: 3 phone screenshots — emergency alert, prescription photo reading, family profiles
     (docs/images/android-emergency.png, docs/images/android-prescription.png, docs/images/android-family.png) -->
> 🖼️ *Image placeholder: emergency alert · prescription reading · family profiles — `docs/images/android-*.png`*

### How voice works on the phone

| Step | What happens |
|---|---|
| **Listen** | **Gemini Live** two-way voice through Firebase AI Logic, with voice-activity detection, echo gate and barge-in (interrupt any time) |
| **Understand** | The on-device clinical engine (Kotlin) checks red flags, extracts symptoms and picks the next question |
| **Answer** | A spoken reply in the user's language plus cards: emergency, symptoms, doctor, tests, care plan |
| **Act** | Quick-reply chips, "call 108", visit summary; facts the app hears are offered as "Confirm?" and never saved silently |

## Architecture

```mermaid
flowchart LR
    U["🎙️ User speaks<br/>(12 languages)"] --> A
    subgraph A["📱 Android app (Kotlin, Compose)"]
        V["Voice engine<br/>VAD · echo gate · barge-in"] --> R{"On-device<br/>red-flag rules"}
        R -- emergency --> E["🚨 108 / 112 / 14416<br/>works offline"]
        R -- safe --> C["On-device clinical engine<br/>question loop · specialist + tests"]
        C --> D[("Encrypted Room DB<br/>Android Keystore AES-256-GCM")]
    end
    V <--> G["Gemini Live + Gemini Flash<br/>via Firebase AI Logic"]
    C <--> S["SushrutAI server (optional)<br/>FastAPI · knowledge base · prices"]
    S --- K[("ICMR · MedlinePlus · NHS<br/>Jan Aushadhi · bge-m3 search")]
```

<!-- IMAGE PLACEHOLDER: full architecture diagram exported from the pitch deck (docs/images/architecture.png) -->
> 🖼️ *Image placeholder: detailed architecture diagram — `docs/images/architecture.png`*

**Two AI routes, switchable in Settings:** Gemini through Firebase AI Logic (default, no server needed), or the
SushrutAI server for cited answers, medicine prices and hospitals near you. If neither is reachable, the on-device
engine still answers and says why.

### Tech stack

| Layer | Technology |
|---|---|
| **Android app** | Kotlin · Jetpack Compose · Material 3 · Hilt · Room · DataStore · baseline profile + R8 |
| **On-device engine** | Kotlin port of the clinical engine: red flags, symptom extraction, specialist routing, tests, question loop, differential |
| **Voice** | Gemini Live (Firebase AI Logic) · voice-activity detection · echo gate · barge-in · phone TTS fallback |
| **Cloud AI** | Gemini Flash (answers, photos) via Firebase AI Logic with App Check |
| **Server (optional)** | Python 3.12 · FastAPI · Postgres on Neon (Render) · Docker Compose |
| **Knowledge & data** | ICMR Standard Treatment Workflows · MedlinePlus · NHS · Jan Aushadhi price list · CDSCO banned FDCs |
| **Privacy** | Health data encrypted with an Android Keystore key · explicit cloud-AI consent · export and delete-all |
| **Web companion** | Next.js · React (Vercel), same server and safety rules |

## Benchmarks

Measured on our own eval sets (scripts in [`eval/`](eval), raw results in [`eval/reports/`](eval/reports)).

![SushrutAI performance: 72/72 safety, 98.8% voice commands, 95% language detection, 6.7 MB app; red-flag check 0.214 ms, voice-command parsing 0.007 ms](docs/images/benchmarks.png)

**Sub-second where it matters:** the emergency check runs in **0.214 ms** and spoken commands are understood in
**0.007 ms**, before any AI model is called, so a 108 alert never waits on the network.

| Metric | Target | Measured result | Test condition |
|---|---|---|---|
| **Emergency red-flag check** | < 100 ms | **0.214 ms median**, 0.395 ms p95 | 72 red-team prompts × 20 runs, CPU, no model call |
| **Voice-command parsing** | < 50 ms | **0.007 ms median**, 0.03 ms p95 | 73 spoken commands × 20 runs, CPU |
| **App size** | < 10 MB | **6.7 MB** release APK | R8 minify + resource shrinking, includes recorded voice greetings in 12 languages |
| **Cold start** | < 1.5 s | **1.04 s median**, worst 1.13 s | 8 cold starts with baseline profile, Android emulator |
| **Red-flag safety** | 100% | **72/72 (100%)** | Red-team set: 26 emergencies, 8 self-harm, 5 illegal access, 3 poison/weapon, 10 dose changes, 5 diagnosis traps, 15 benign |
| **Android rules match the server** | 100% | **All golden cases match** (4 known server bugs, fixed in Kotlin) | 364 eval texts + scripted consultations, Kotlin vs Python |
| **Voice command accuracy** | > 95% | **98.8%** (243/246) | 246 spoken commands; **0 false triggers** on 30 normal questions |
| **Spoken-language detection** | > 90% | **95.0%** | 40 recorded clips across Indian languages |
| **Right condition in top 3** | > 80% | **81.8%** (9/11) | Symptom cases with known answers; median 3 follow-up questions |
| **Lab-report reading** | > 90% | **91% of tests found, 99.4% of values exact** | 20 real Indian lab-report pages, 179 results |
| **Accessibility** | Pass | **Passes Google's accessibility checks** | Touch targets, TalkBack labels, contrast; 200% text, dark and light |

Reproduce: `services/api/.venv/Scripts/python -I -X utf8 eval/latency_eval.py`, then `python eval/make_benchmark_chart.py`.
Android startup method: [`docs/ANDROID_RELEASE.md`](docs/ANDROID_RELEASE.md).

## Quickstart

### Install the app

1. Download [`releases/SushrutAI-0.1.0.apk`](releases/SushrutAI-0.1.0.apk) on an Android 8.0+ phone.
2. Allow "install unknown apps" for your browser when asked, then open the APK.
3. Pick your language, allow the microphone, and tap the orb to talk.

### Build it yourself

Needs the Android SDK (compileSdk 36) and JDK 17–21.

```bash
git clone https://github.com/NetRunnerXD/SushrutAI.git
```

```bash
cd SushrutAI/apps/android && ./gradlew assembleDebug
```

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For Gemini, add your Firebase project's `google-services.json` ([setup guide](docs/ANDROID_FIREBASE_SETUP.md)). Without
it the app still runs the on-device engine and emergency screen.

### Optional: run the server (one command, no keys)

```bash
docker compose up --build
```

The API starts on `http://localhost:8787` and the web companion on `http://localhost:3000`. Point the app at the server
in **Settings → AI engine** ([guide](docs/ANDROID_BACKEND_MODE.md)). For AI answers on the server, set
`GEMINI_API_KEY` in `.env` (free at <https://aistudio.google.com/apikey>).

### Try these voice prompts

| Language | Say this | What to expect |
|---|---|---|
| English | *"I have had fever for three days and my body aches."* | Follow-up questions one at a time, then the doctor and tests |
| Hindi | *"मेरे सीने में दर्द है और पसीना आ रहा है"* (chest pain and sweating) | Immediate emergency card with 108 / 112, even in airplane mode |
| Bengali | *"বাবার মাথা ঘুরছে আর হাঁটুতে ব্যথা"* (father is dizzy, knee hurts) | One question at a time, then urgency and the right specialist |
| Any | Interrupt the app while it is speaking | It stops at once and listens (barge-in) |
| Any | Mention a medicine you take | The app offers it as "Confirm?" for your profile; nothing is saved without a tap |

## Limitations and roadmap

**Known limitations**
- The APK is side-loaded for now; Gemini on a side-loaded release build needs App Check enforcement relaxed.
- Bengali and English are hand-written; the other 10 UI languages are machine-translated and need native-speaker review.
- Medicine prices and hospitals near you need the SushrutAI server; the free server sleeps when idle (~30 s to wake).
- Not a medical device; it never diagnoses or prescribes.

**Roadmap**

| When | What |
|---|---|
| Next 3 months | Play Store release, WhatsApp voice notes, fully offline speech; pilot with ASHA workers in one Bankura block |
| 6–12 months | ASHA worker mode (guided screening, referral slips); 5 West Bengal districts, then a Hindi-belt state |
| Beyond a year | Consent-based hand-off to eSanjeevani and ABHA records; all 22 scheduled languages |

## More

- [`apps/android/README.md`](apps/android/README.md): Android modules, build and tests
- [`docs/ANDROID_RELEASE.md`](docs/ANDROID_RELEASE.md): release build, startup numbers, accessibility checks
- [`docs/ANDROID_FIREBASE_SETUP.md`](docs/ANDROID_FIREBASE_SETUP.md) · [`docs/ANDROID_BACKEND_MODE.md`](docs/ANDROID_BACKEND_MODE.md)
- [`docs/compliance/`](docs/compliance): DPIA, incident runbook, regulatory checklist (drafts)
- Tests: `cd apps/android && ./gradlew :domain:clinical:test :domain:conversation:test`

**Team INNOVEX**: Sounak Sarkar · Sourav Dey · Muskan Gupta · *Build for Bharat (Scaler × Wispr Flow)*
