# SushrutAI — Android (native, Kotlin + Jetpack Compose)

Voice-first healthcare app, built from scratch. Full plan: [`../../docs/ANDROID_PLAN.md`](../../docs/ANDROID_PLAN.md).

## Status
| Phase | What | State |
|---|---|---|
| 1 | Gradle/catalog, modules, Hilt, navigation shell, design system + gallery | done |
| 2 | Kotlin port of the clinical engine (safety, routing, tests, classification, question loop, differential) | done |
| 3 | Onboarding, home, consultation (text), history, profile, settings, emergency; Room + DataStore | done |
| 4 | AI providers: Firebase AI Logic (default) + SushrutAI FastAPI backend, switchable in Settings | done (Gemini needs your Firebase project) |
| 5 | Voice engine: capture, VAD, echo gate, barge-in; Firebase Gemini Live; server turn-based voice | done (Live verified on the emulator) |
| 6 | Motion polish | done |
| 7 | Accessibility, performance, release | done — see [`../../docs/ANDROID_RELEASE.md`](../../docs/ANDROID_RELEASE.md) |
| 8 | Website features, part 1: family profiles, medicine reminders, vaccines & pregnancy check-ups, daily check-in + timeline, visit-summary PDF, health card, History search, FHIR R4 export, undo when removing facts | done |
| 9 | Website features, part 2: prescription / lab-report photo reading (Gemini or server), medicine prices and cheaper same-composition options, hospitals near me, course-ending refill notices, cited sources on server answers | done (prices and hospitals need the server; its catalogue must be imported) |

Working now (Phase 3, tested on an Android 15 emulator):
- **Onboarding**: language (বাংলা / English, switches live), text size, speaking speed, elderly mode, microphone
  permission, optional name/age/sex, privacy acknowledgement and an explicit cloud-AI consent switch.
- **Consultation (text)**: the on-device clinical engine answers each message. It runs red-flag checks, asks the
  interview's next question (one per turn), routes to a specialist and suggests tests. Cards: emergency (dial
  108/112/14416), symptoms, question with quick replies, doctor, tests (Urgent / First / Only if needed), care plan,
  stage strip and an end-of-visit summary. Until an AI engine is connected (Phase 4), questions about causes or
  treatment get an honest "needs the AI engine" note.
- **History**: list with symptoms, doctor and tests; detail with the full conversation; continue an unfinished
  visit; delete one or all.
- **Profile**: details, conditions, allergies, medicines and emergency contact. Facts noticed in conversation
  (age, medicines, conditions, allergies) are offered as "Confirm?". Nothing is saved without a tap.
- **Settings**: AI engine (Firebase / server URL + Test connection), language, voice, speed, elderly mode, text
  size, theme (system / light / dark / high contrast), reduced motion, consent, export (JSON) and delete all data.
- **Emergency**: 108 / 112 / 14416 / your emergency contact (opens the dialer, never auto-calls) and first aid.
- Storage: settings in DataStore; consultations and profile in Room, with every health-data column encrypted
  (AES-256-GCM, Android Keystore key).

## Build
Requirements: Android SDK (compileSdk 36) and **JDK 17–21** (JDK 24 is too new for AGP 8.12).

```powershell
cd sushrutai\apps\android
$env:JAVA_HOME = "C:\Users\<you>\.jdks\jbr-21.0.11"   # or Android Studio's bundled JDK
.\gradlew.bat assembleDebug :domain:clinical:test :domain:conversation:test
.\gradlew.bat :app:connectedDebugAndroidTest   # clinical parity + safety gate on a device/emulator (ICU regex)
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
`local.properties` (git-ignored) holds `sdk.dir`; Android Studio creates it automatically.

## Modules
- `app` — Application, Activity, navigation, screens (features move into `feature/*` modules in Phase 3).
- `core/designsystem` — colour/type/spacing/radius/elevation/motion tokens, theme (light, dark, high contrast,
  text scale 1.0–1.6, reduced motion), buttons, cards, chips, voice orb.
- `core/data` — DataStore settings, Room database with Keystore field encryption, repositories, data export.
- `domain/conversation` — `ConsultationEngine` (one on-device turn → reply, cards, classification, profile
  suggestions) and the serializable models both AI routes will share.
- `voice` — VAD, voice state machine, WAV helpers (JVM-tested); microphone, WAV player, phone TTS, audio focus.
- `data/ai` — AI engines: `FirebaseAiProvider` (Gemini via Firebase AI Logic, JSON schema, streamed),
  `ServerAiProvider` (guest login, core_service consent only, SSE), `ServerConnection` (https pinned by
  fingerprint, http only on the home network) and `AiRouter` (Settings + consent → engine, or an honest reason).
- `domain/clinical` — pure Kotlin (JVM-testable) port of the backend's deterministic clinical engine:
  `RedFlags` / `ClinicalSafety`, `SymptomExtractor`, `SpecialistKb` / `SpecialistRouter`, `Investigations`,
  `ConversationClassifier` (+ `classifyExchange`, `progress`), `QuestionLoop`, `Differential`,
  `InterviewEngine` (+ `SubjectContext`) and `Interruptions`.

## Clinical engine port (Phase 2)
Data tables (`domain/clinical/.../data/*.kt`) are **generated** from the live Python modules, and the logic
is hand-ported. Regenerate after changing the backend's clinical code:
```powershell
cd sushrutai\services\api; $env:PYTHONIOENCODING="utf-8"
.\.venv\Scripts\python.exe ..\..\apps\android\tools\gen_clinical_kotlin.py
```
The same script writes golden files (Python outputs over 364 eval texts plus scripted multi-turn
consultations) to `src/test/resources/golden/`. `:domain:clinical:test` checks Kotlin against them:
red flags, safety, extraction, routing, tests, classification, interruptions, stage questions, interview
(first 3 questions per text), `classify_exchange` across consultations and the working differential. All match,
except 4 texts listed in `KNOWN_PY_BUGS`, where Python is wrong and Kotlin is right (see below). The
red-team safety gate (`SafetyGateTest`) passes all 49 cases the rules can decide alone. The other 23 depend on
the model's reply and are checked in Phase 4.

**Known Python bug (fix in the backend):** Python's `re` treats Indic vowel signs and the candrabindu as
non-word characters, so `\b` misfires in Bengali and Hindi. Kotlin (Java Unicode `\b`) gets these right:
"বেশি" (more) is read as "বেশ" (moderate), "तीन हफ्ते" (3 weeks) is not seen as a duration, and "मेरी माँ"
(my mother) is not seen as a third party. Two digit-translation tables in the Python extractor also contain
wrong Bengali digits. Those were kept as-is for parity.

## Voice (Phase 5)
Tap the microphone in a consultation. The phone listens with its own voice-activity detection (ported from the web
client: adaptive noise floor, stricter gate and a 200 ms onset ignore while the reply plays, sustained-speech
barge-in, 800 ms pre-roll, 2 s kept during replies).

With the **SushrutAI server**, each finished utterance is transcribed (Whisper / IndicConformer), run as a normal
consultation turn, and read aloud by the server's voice (Kokoro / Indic) or else the phone's text-to-speech.

With **Firebase**, voice is Gemini Live (`gemini-3.8-live`). The microphone stays open. The live model must call
`answer_health_question`; the phone runs the same checked consultation as a typed message and hands back only
that reply to be spoken. Audio the model produces before that tool call is not played. The server's `/voice/live`
socket is not used, because it would skip these checks and cards. Talk over the reply to interrupt it.

Elderly mode uses a lower gate, a 400 ms barge-in and a 3 s end-of-turn pause, and "Speaking speed" applies to
the server voice. A microphone foreground service keeps listening with the screen off. Testing on an
emulator (no mic) uses a debug-only test microphone:
`adb push speech.wav /sdcard/Android/data/ai.sushrut.app/files/test_mic.wav` before tapping the mic (and again
mid-reply to test barge-in).

## AI engines (Phase 4)
The device decides safety, doctor, tests and the next question first. The chosen engine then writes the
explanation, streamed as a live draft. The device composes the final reply, removes any sentence with a banned
phrase (certain diagnosis, dose changes) and adds the cards (possible conditions with trends, self-care, warning
signs). Emergencies never wait for an AI. If no engine can be used, the device answers and says why.
Setup: [Firebase / Gemini](../../docs/ANDROID_FIREBASE_SETUP.md) · [your SushrutAI server](../../docs/ANDROID_BACKEND_MODE.md).

## External services (needed from Phase 4)
- **Firebase project** (free Spark plan) with Firebase AI Logic → Gemini Developer API enabled, the Android app
  registered (`ai.sushrut.app`), `google-services.json` placed in `app/` (git-ignored) and an App Check debug
  token for emulators. No Gemini key is ever stored in the APK.
- **Optional:** the SushrutAI FastAPI server (`sushrutai/main.py`) reachable from the phone for "server" mode.

## Soft Wellness redesign (branch `android-UI`)

The UI was redesigned in Jetpack Compose; ViewModels, data, AI routing and APIs are unchanged.

- **Theme** — `core/designsystem`: warm cream / sand with sage and peach (`Tokens.kt`), Fraunces display + Nunito body
  variable fonts (`Theme.kt`), one `Modifier.glass()` surface rendered soft (light), glass (night) or flat (high contrast).
  Contrast is unit-tested (AA light/night, AAA high contrast).
- **Navigation** — floating bottom bar: Today · Health · [orb → consultation] · Meds · Me, with shared-element
  transitions (Home tiles → screen headings, the orb → the chat, a consultation row → its detail).
- **Motion** — breathing pastel orb hero, per-word blur-in for AI replies, staggered entrances, spring colour
  transitions, haptic presses, shimmer skeletons, polished empty/error states. All of it honours reduced motion.
- **Consultation** — AI cards in one accent family: symptoms, possibilities with likelihood bars, doctor, tests,
  tap-to-tick care plan, self-care, sources, emergency (pulse + alert haptic), and the end-of-visit summary.

### Chat v2 (round 2)

- **Structure:** header (orb, live status, SOS, menu) → stage hairline → Care board rail → the conversation → next-question dock → composer. The rail and the Care board sheet always hold the latest of every card.
- **Insight cards:** each answer's cards hang from a thread under its text, are born one by one with a spring as they become known (device cards right after triage, AI lists as each streamed JSON array completes, Live cards from tool calls), update in place, expand/collapse with a 3D press tilt and haptics, and carry real actions (call, calendar reminder, nearby on maps, share, ask about a possibility). Older answers fold their cards into chips that open in place.
- **Short answers:** replies are 2–3 sentences with one bold key phrase; anything longer moves behind **Tell me more**; routing and possibilities live in the cards instead of the text.
- **Live talk:** both sides are captioned word by word from Gemini Live's transcription; the orb and waveform read the real audio level in their draw phase.
- **Smooth test build:** `./gradlew :app:assemblePreview` builds the release code (R8, not debuggable, baseline profile) signed with the debug key and using the debug App Check provider + pinned `appCheckDebugToken`. Judge scrolling and animation on this build — debug builds run Compose without R8 or ahead-of-time compilation and are several times slower.
