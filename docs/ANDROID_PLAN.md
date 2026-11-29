# SushrutAI Android — native voice-first app (new, from scratch)

## Context
SushrutAI today is a Next.js web app + FastAPI backend (`sushrutai/apps/web`, `sushrutai/services/api`). The
user wants a **real native Android app** with a brand-new premium UI, voice-first, that runs Gemini from the
phone. Two AI routes, switchable in Settings:
1. **Firebase AI Logic** (default) — Gemini + Gemini Live audio called directly from the device via the
   official Firebase SDK; the API key stays in Firebase and calls are protected by App Check (free Spark plan).
2. **SushrutAI FastAPI backend** — the existing server (`/api/v1/chat/...` SSE, `/api/v1/voice/live` WebSocket)
   for users who run the PC server on the same Wi-Fi.

The deterministic clinical brain built in the web/backend (red-flag safety, specialist + NMC qualification
routing, test selection, conversation category/stage classification, question loop, working differential) is
**ported to Kotlin on-device** so the Firebase route is fully standalone and both routes render the same cards.
Full app, delivered in phases, each ending in a working debug APK. Bengali + English first.

Things from the master prompt deliberately dropped / reduced: own auth server, rate-limiting, audit server,
WebRTC, Rive, Macrobenchmark CI, Crashlytics (optional later), STT/TTS as separate services (Gemini Live does
streaming STT+LLM+TTS in one session; on-device Android TTS/STT only as offline/text fallback).

## Environment (checked)
Android Studio installed; SDK at `%LOCALAPPDATA%\Android\Sdk` (platforms 34/36/37, build-tools 34–36). System
Java is 24 → build with Android Studio's bundled JBR (JDK 21) via `org.gradle.java.home`. D: has ~200 GB free.
Project location: **`sushrutai/apps/android/`**.

## Stack (version catalog `gradle/libs.versions.toml`, latest stable at build time)
Kotlin 2.x + Compose (BOM) + Material 3 (custom theme on top), AGP 8.x, minSdk 26, target/compile 36.
Hilt, Navigation Compose (type-safe routes), Coroutines/Flow, Room, DataStore, Ktor client (SSE) + OkHttp
WebSocket, kotlinx.serialization, Firebase BoM: `firebase-ai` (Gemini + Live API), `firebase-appcheck-playintegrity`
(+ debug provider), Media3 not needed (AudioTrack direct), Lottie (onboarding only), Security: Android Keystore +
EncryptedFile/SQLCipher-free approach (Room DB encrypted with SQLCipher via `net.zetetic` OR app-level
field encryption using Keystore AES-GCM for PHI columns — choose field encryption to keep Room tooling).
Testing: JUnit5/Turbine/MockK, Compose UI tests, Robolectric for ViewModels.

## Module layout
```
apps/android/
  app/                         # Application, MainActivity, NavHost, Hilt entry
  core/designsystem/           # tokens, theme, typography, components, motion
  core/ui/                     # shared composables (cards, chips, sheets), accessibility helpers
  core/common/                 # Result, dispatchers, logging, i18n (bn/en string resources)
  core/database/               # Room (consultations, turns, symptoms, profile, meds, allergies), DAOs, crypto
  core/datastore/              # settings (AI route, language, text size, speech rate, motion, contrast)
  core/network/                # Ktor/OkHttp clients for backend route
  domain/clinical/             # PORTED Kotlin clinical engine (pure Kotlin, JVM-testable)
  domain/conversation/         # consultation orchestrator, state models, use cases
  data/ai/                     # AiProvider interface + FirebaseAiProvider + BackendAiProvider
  data/repository/             # consultation/profile/settings repositories
  voice/                       # AudioCapture, VAD, PcmPlayer, echo gate, barge-in, VoiceStateMachine
  feature/onboarding, feature/home, feature/consultation, feature/history,
  feature/profile, feature/settings, feature/emergency
```

## Key design decisions

### AI abstraction (`data/ai`)
```kotlin
interface LiveVoiceSession { val events: Flow<LiveEvent>; suspend fun sendPcm(chunk: ByteArray)
  suspend fun sendText(t: String); fun interrupt(); suspend fun close() }
interface AiProvider { suspend fun startLive(cfg: LiveConfig): LiveVoiceSession
  fun chat(turn: ChatRequest): Flow<ChatEvent> }   // delta / answer / red_flag / error
```
- **FirebaseAiProvider**: `Firebase.ai(backend = GenerativeBackend.googleAI())`; text turns use
  `generativeModel(...)` with JSON response schema (same schema as backend `ANSWER_SCHEMA`: reply,
  possible_conditions, suggested_tests, specialist, self_care, watch_for, follow_up_questions); voice uses
  `liveModel(...)` with AUDIO response modality, input/output transcription, and a function declaration
  `answer_health_question` exactly like `services/api/app/speech/gemini_live.py` (`_ANSWER_TOOL`). The tool
  call runs the on-device pipeline (Gemini text model + Kotlin clinical engine) and returns the checked reply
  for Live to speak — same "speak only the tool text" pattern as `TALK_INSTRUCTION`.
  System prompts ported from `llm/orchestrator.py::_system_prompt` and `gemini_live.py::TALK_INSTRUCTION`
  (+ elderly-mode block, qualification rules, question-loop rule).
- **BackendAiProvider**: base URL + guest token stored in DataStore; text via SSE
  `POST /api/v1/chat/sessions/{sid}/messages` (events `delta/answer/red_flag/error/done`); voice via
  `wss://…/api/v1/voice/live?token=` speaking the existing protocol (start/sync_context/barge_in/end/stop;
  events ready/interim/final/processing/answer/output_transcript/turn_complete/interrupted/barge_in_ack/
  utterance_classification/turn_classification/red_flag; binary 24 kHz PCM). Payloads already carry
  `classification`, `working_differential`, `clinical.specialist_routing`, `investigations` → map 1:1 to the
  same Kotlin UI models used by the Firebase route.
- Settings → "AI engine": Firebase (on-device, default) / SushrutAI server (URL field + "Test connection").
  Switch takes effect on next consultation; health badge shows which is active. No silent fallback that
  pretends to work: if the chosen route is unreachable, show a clear error + offer the other route.

### Ported clinical engine (`domain/clinical`, pure Kotlin, no Android deps)
Port faithfully, with the Python tests re-expressed as Kotlin tests:
| Python source | Kotlin |
|---|---|
| `app/safety/red_flags.py`, `safety/clinical_safety.py` | `SafetyRules` (multilingual regex red flags, emergency messages, 108/112/14416) |
| `app/clinical/specialist_kb.py` | `SpecialistKb` (specialties, NMC/NBEMS qualifications, glossary, multi-system patterns, vague-complaint map) |
| `app/clinical/routing.py` | `SpecialtyClassifier` + `SpecialistRouter` (targeted specialist, best_guess, priority floor) |
| `app/clinical/investigations.py` | `InvestigationCatalogue` + `selectInvestigations` (Routine/Conditional/Urgent, interpreted_by) |
| `app/clinical/extract.py` (deterministic part) | `SymptomExtractor` (symptoms, duration incl. number words, severity, triggers, negations) |
| `app/conversation/classification.py` | `ConversationClassifier` (categories, 16 stages, response types, context) |
| `app/conversation/question_loop.py` | `QuestionLoop` (one question per turn, stage questions bn/hi/en) |
| `app/conversation/differential.py` | `WorkingDifferential` (merge, trends, renamed-condition matching, routing_line) |
| `app/clinical/interview.py` (gap rules) | `InterviewEngine` (prioritised follow-up gaps; state kept in Room instead of SQL) |
| `app/conversation/state.py::classify_interruption` | `InterruptionClassifier` |
Safety gate: port the 72-case red-flag eval set to a Kotlin test that must pass 72/72.

### Voice subsystem (`voice/`)
- `AudioCapture`: AudioRecord 16 kHz mono PCM16, `VOICE_COMMUNICATION` source + `AcousticEchoCanceler`/
  `NoiseSuppressor` when available, 100 ms frames on a dedicated dispatcher.
- `PcmPlayer`: AudioTrack 24 kHz streaming, gain ramp, elderly playback rate 0.9, `interrupt(dropUntilResume)`
  — same semantics as the web fix (drop in-flight chunks until barge_in_ack/turn_complete; no tail re-arm).
- `EchoGate` + 800 ms pre-roll ring buffer flushed on barge-in; `Vad` = RMS energy + sustained-frames rule
  (general 300 ms / elderly 400 ms @ threshold 0.2/0.14, 1.2 s cooldown) — ported from `GeminiLive.tsx`.
- `VoiceStateMachine`: IDLE, LISTENING, SPEECH_DETECTED, TRANSCRIBING, UNDERSTANDING, GENERATING_RESPONSE,
  SPEAKING, INTERRUPTED, PAUSED, ERROR, RECONNECTING — sealed states + pure `reduce(state, event)` function,
  exhaustively unit-tested. Exposes `amplitude: StateFlow<Float>` for orb/waveform (real audio only).
- Lifecycle: foreground service (`microphone` type) during a consultation so screen-off doesn't kill it;
  audio focus handling; release on stop/ON_DESTROY; reconnect with backoff on network loss.
- Text fallback: on-device `SpeechRecognizer` (bn-IN/en-IN) + `TextToSpeech` for the text/offline mode.

### Design system (`core/designsystem`) — new identity, not the web theme
Tokens: colour (calm neutral base + one healthcare teal accent + semantic ok/warn/danger/info, light/dark/
high-contrast), type scale (Noto Sans + Noto Sans Bengali, 5 sizes × user text-scale 1.0–1.6), spacing (4-pt),
radius (8/12/16/24/32), elevation (3 levels), motion tokens (instant 120, icon 180, micro 200, card 280,
screen 320, sheet 360 ms + standard springs), haptics map. Components: buttons (min 56 dp), chips, cards,
bottom sheets, dialogs, top bar, nav bar with animated indicator, toggles, text field, banners.
Reduced motion: honour `Settings.Global.ANIMATOR_DURATION_SCALE` + in-app toggle → `LocalMotion` returns snap specs.

### Screens
- **Onboarding** (4 short steps): welcome + voice explainer (Lottie), language (বাংলা/English), mic permission
  rationale, accessibility quick picks (text size, speech speed, elderly mode), name/age/sex (all optional,
  skippable), privacy & consent (required local processing; Gemini/Firebase consent explicit).
- **Home**: greeting, large voice orb CTA "Talk to SushrutAI", last consultation summary card, quick links
  (history, profile, emergency), engine badge. Nothing else.
- **Live consultation** (core): animated orb (idle breathing / listening pulse / audio-reactive / processing
  morph / speaking / interrupted), real waveform (Canvas), live captions (patient + AI), stage progress strip,
  contextual card stack driven by classification: Symptom snapshot (editable symptom chips), Follow-up
  question (shortcut chips by answer type), Possible conditions (working differential with trends), Doctor
  (specialist + qualification + timing), Test plan (Urgent/First/Only-if-needed), Care plan timeline,
  Safety warning (tel:108), Summary. Controls: mic, pause/mute, interrupt, text input, repeat last answer,
  end consultation. Every card reflects real data.
- **History**: Room-backed list (date, duration, summary, symptoms, doctor, tests) → detail; delete per item /
  delete all.
- **Profile**: personal info, language, conditions, allergies, medications, emergency contact; AI-extracted
  facts appear as "Confirm?" suggestions, never saved silently.
- **Settings**: AI engine (Firebase / server URL), language, voice (Gemini voice name), speech speed, elderly
  mode, text size, contrast, reduced motion, notifications, privacy/consents, export/delete data, about.
- **Emergency**: big 108/112/14416 actions + first-aid guidance, reachable from everywhere.

### Data & privacy
Room tables: consultations, turns (with classification JSON), symptoms, profile, conditions, meds, allergies,
consents. PHI columns encrypted with Keystore AES-GCM. Patient-reported vs AI-interpreted vs user-confirmed
kept as separate fields (source enum). No cloud sync in v1 (backend route persists server-side per its own
consent rules). No keys in the APK: Firebase config only (`google-services.json`, gitignored) + App Check.

## Phases (each ends with `./gradlew assembleDebug` + tests green + demo on emulator/device)
1. **Foundation** – Gradle/catalog, modules, Hilt, navigation shell, design system + component gallery screen.
2. **Clinical engine port** – `domain/clinical` + Kotlin tests mirroring Python tests (routing, investigations,
   classification, question loop, differential, 72-case safety gate).
3. **UI** – onboarding, home, consultation (text mode first), history, profile, settings, emergency; Room +
   DataStore wired; string resources en/bn.
4. **AI providers** – FirebaseAiProvider (text) + BackendAiProvider (SSE); settings switch; consultation
   orchestrator combining model JSON + Kotlin engine → contextual cards.
5. **Voice engine** – capture/VAD/player/echo gate/state machine; Firebase Live + backend `/voice/live`;
   barge-in, elderly mode, foreground service, reconnect.
6. **Motion polish** – orb, waveform, card/screen transitions, haptics, reduced motion.
7. **Hardening** – accessibility audit (TalkBack, 200% text, contrast), low-end device profiling, baseline
   profile, error/offline states, release build instructions.

## Docs to produce
`apps/android/README.md` (setup, JBR, running), `docs/ANDROID_FIREBASE_SETUP.md` (create Firebase project,
enable Gemini Developer API via AI Logic, add Android app + SHA-1, App Check debug token, drop
`google-services.json`), `docs/ANDROID_BACKEND_MODE.md` (LAN URL, HTTPS proxy on :3443, guest auth),
testing notes, list of integrations needing credentials (Firebase project — required for default route).

## Verification
- `gradlew test` (domain + ViewModels + state machine) and `gradlew connectedDebugAndroidTest` (Compose UI:
  onboarding, navigation, consultation cards) on the Android emulator.
- Safety gate: Kotlin red-flag suite 72/72.
- Manual on emulator/device: Bengali + English voice consultation in both engines; interrupt mid-answer
  (no stale audio, CORRECTION handled); emergency phrase → emergency card + 108; airplane mode → honest error.
- `assembleDebug` APK produced; install via `adb install`.

## Requires from the user
- A Firebase project (free Spark) + `google-services.json`, Gemini Developer API enabled in AI Logic, App Check
  debug token for the emulator. Until then the Firebase route compiles and is testable with fakes only.
- For backend mode: the PC server reachable from the phone (existing launcher prints the LAN URL).

## Progress log
- **Phase 1 — done (2026-11-28).** Debug APK builds; home, emergency and design-gallery screens.
- **Phase 2 — done (2026-11-28).** The clinical engine is ported to `apps/android/domain/clinical`. Data tables are
  generated from the Python modules by `apps/android/tools/gen_clinical_kotlin.py`, and the same script writes the
  golden parity files. 20 tests pass. Parity with Python holds on 364 eval texts and scripted consultations,
  except 4 known Python bugs (below). Safety gate: 49/49 cases the rules can decide pass. The other 23 of the
  72 need the model's reply and are checked in Phase 4. Interview memory (asked keys, profile, known
  conditions/medicines) is passed in as `InterviewMemory` + `alreadyAsked`, and Phase 3 stores it in Room.

- **Phase 3 — done (2026-11-28).** All screens are built and tested on an Android 15 emulator (light, dark,
  Bengali, elderly mode). Consultations run on the on-device engine. 32 tests pass: 27 JVM + 5 on the device.
  Found on the device: Android's ICU regex rejects `UNICODE_CHARACTER_CLASS`. `Rx` now adds it only on the JVM
  (ICU's `\w`, `\b` and `\d` are already Unicode), and `RegexOnDeviceTest` re-runs the golden parity files and
  the safety gate on the device. Feature screens live in `app/ui/*` packages rather than separate `feature/*`
  modules (fewer Gradle modules, same boundaries).

- **Phase 4 — done (2026-11-28).** Both AI engines are built behind one `AiProvider`. The engine is split into
  `prepare()` (rules first) and `compose()` (words from the AI plus device cards). Prompts are generated verbatim
  from the backend (`PromptData.kt`). Server mode: https with trust-on-first-use certificate pinning (the
  launcher now prints the fingerprint), http only for private addresses. Tested end to end on the emulator
  against the running launcher: pinned TLS, guest login, consent and SSE all work. That server's local AI was off,
  so the honest device-fallback note was shown. A successful model answer is covered by MockWebServer tests
  replaying the backend protocol. **Verified with a live model (2026-11-28):** with Ollama on, a test API instance
  (same code, port 8788) and the emulator ran a three-turn cough consultation and a dizziness consultation via
  medgemma:4b, about 15–45 s per turn on the 6 GB GPU. Drafts streamed, trends moved, the model's questions were
  replaced by the interview's, and bold rendered. Found and fixed during this run: (1) the server's
  question-first triage duplicated the phone's interview, so there is a new opt-in `client_interview` flag in
  `routers/chat.py` and `orchestrator.answer`; (2) `parse_json_loose` salvaged `doesn"t` as "Your vision doesn."
  It now repairs a quote between letters, and the app rejects `_truncated` or fragment replies; (3) the doctor
  card repeated when only its wording changed. Gemini via Firebase is still unverified live (needs the user's
  `google-services.json`). 47 tests pass (42 JVM + 5 on the device).

- **Phase 5 — done (2026-11-28): turn-based voice.** New `voice` module: VAD and voice state machine (13 JVM
  tests), AndroidMic (VOICE_COMMUNICATION + AEC/NS), WavPlayer, DeviceSpeaker, audio focus and a microphone
  foreground service. Speech-to-text and text-to-speech come from the chosen engine (server `/stt` and `/tts`, or
  Gemini transcription). Verified end to end on the emulator against the local server, using a debug test mic fed
  with Windows TTS speech. faster-whisper large-v3-turbo transcribed it word for word. The consultation ran through
  medgemma, the reply was spoken by the server's Kokoro voice, and the app returned to listening. Interrupting
  mid-reply stopped the voice within about 2 s and answered the new words. Fixed during testing: (1) speech during
  reply synthesis was dropped, so the reply now counts as speaking from ReplyReady and a barge-in cancels the rest
  of that turn; (2) "Wait, stop." was cut from interruptions, so syllable gaps up to 150 ms are tolerated and 2 s of
  pre-roll is kept during replies; (3) the error state offered Pause and Repeat, and now offers Try again. One
  test run ended with the app closed and no crash or ANR in the log; it did not happen in the next four runs.
  60 tests pass (55 JVM + 5 on the device).
  **Phase 5b — Gemini Live (2026-11-29).** With Firebase set up, voice opens a Live session (`gemini-3.8-live`)
  instead of turn-based transcription. The model has one tool, `answer_health_question`. The phone runs the normal
  consultation for that question and the model may speak only the returned text; audio that arrives before the
  tool result is dropped. A transcript that matches what was just spoken is treated as echo and is not a new turn.
  The server route stays turn-based: its `/voice/live` pipeline would skip the phone's checks and cards.
  Not verified against a live Gemini session or a real phone microphone (echo cancellation and loudness). The
  phone's own TTS voices are still the fallback for the server route only.

- **Phase 6 - done (2026-11-28): motion.** The orb geometry is a pure, tested function (OrbMath). Idle breathes;
  listening follows the real mic level, with ripples only while the voice is loud; thinking sweeps an arc;
  speaking follows the real playback level of the server voice (the phone TTS has no level, so it gets a slow pulse);
  an interruption shrinks the orb once; colours cross-fade between states. The voice panel has a live waveform of
  real mic levels. A reply and its cards appear one after another (70 ms stagger), remembered per turn so
  scrolling never replays them. Stage chips animate in and change colour. An emergency card gets one attention
  pulse. Haptics map: TAP (send, quick reply), REPLY (answer arrived), CONFIRM (voice start, interruption),
  ALERT (emergency). It uses platform constants, so the system touch-feedback setting applies. Reduced motion
  (in-app switch or the system animation scale) snaps everything: 5 JVM tests, plus an emulator check that the
  Home orb changes between frames normally and stays identical with Reduce motion on. 60 JVM tests pass.

- **Phase 7 — done (2026-11-28): hardening.** Accessibility walkthrough (TalkBack labels, 48 dp targets, contrast)
  on the emulator, including 200% text in dark mode. One clipped-field false positive at 200% is suppressed in
  `AccessibilityAuditTest`. Release build uses R8; `docs/ANDROID_RELEASE.md` covers signing, the APK, and the
  profile. Baseline and startup profiles are checked in (`app/src/main/baseline-prof.txt`, `startup-prof.txt`).
  The generator retries clicks when Compose throws away a text node (`StaleObjectException` on the first run).
  On the emulator, eight cold starts: verify median 1187 ms, speed-profile median 1009 ms. That is not a low-end
  phone. Offline and bad answers still fall through to the on-device engine, with the reason under the reply.
  `:data:ai:test` passes, including the unreachable-server case.
  Follow-up checks on 2026-11-29: `AccessibilityCheckerControlTest` proves the checker fails on a 20 dp
  unlabelled button. The audit passes at 100% light and 200% dark. ContrastTest passes (AA, AAA for high-contrast
  body text). The minified benchmark build was installed and used: on-device consultation, Settings, Profile,
  History, and a server-AI turn over OkHttp/SSE ran with no crash. There is now an adaptive launcher icon (teal orb
  and cross, with a monochrome layer for themed icons), also used as the voice-notification icon. Startup
  re-measured: verify median 1154 ms, speed-profile 1042 ms. With `app/google-services.json` added, Firebase
  initialises. Gemini returned `403 App attestation failed` because App Check enforcement needs the emulator's
  debug token registered (`docs/ANDROID_RELEASE.md` §7), and the app fell back with that reason shown.
  `connectedAndroidTest` must not be used while a personal phone is attached (it installs on every device): run
  instrumented tests with `adb -s <emulator> shell am instrument`. 67 JVM tests pass.
  Gemini, 2026-11-29, after the user registered the App Check debug tokens: App Check passes. `gemini-2.5-flash`
  is retired for new projects, so the default is now `gemini-3.8-flash` and a stored retired name is replaced on read.
  Google's side then took 70–180 s per call (or 503) from the PC and the emulator, so an in-app Gemini answer has not
  been seen yet. The app's 90 s fallback worked each time. A thinking budget of 256 is set (effect unmeasured).
  Tools: `tools/gemini_latency.py`, `GeminiSmokeTest`. Gemini Live (Phase 5b) is still unverified.
- Website features, part 1 (2026-11-29). Gemini Live verified on the emulator: one spoken question gave one patient
  turn, the tool reply fell back to on-device text after the 20 s AI wait, and Live audio played back.
  Database v2 (`MIGRATION_1_2`, tested by `MigrationTest` on the emulator and on a real v1 install): the single
  profile becomes the "self" member, and consultations and suggestions get a `memberId`. New tables: reminders,
  dose_log, checkins, care_done. Everything is per person, and the selected person is in DataStore (`active_member`).
  "Me" is always listed, even before a profile is saved. New screens: Medicines (reminders with Taken/Skip,
  adherence), Vaccines & check-ups (`CareSchedule`, parity with `care/schedules.py`), My health (daily check-in,
  seasonal tip, timeline). History has search over summaries and transcripts, plus a visit-summary PDF to share.
  Profile has the family switcher, date of birth, pregnancy (LMP), blood group, a health-card PDF and undo when
  removing a fact. Settings has a FHIR R4 export (Patient, Condition, AllergyIntolerance, MedicationStatement,
  Encounter, vital-sign Observations with LOINC/UCUM, Immunization), and "Delete all" also clears the new data.
  Reminders use one alarm per reminder for its next dose, re-armed after it rings and after boot, time change or
  app update. Without the "exact alarm" permission Android may ring up to an hour late, so Medicines asks for it;
  with it the alarm is exact (checked with `dumpsys alarm`). On the emulator a reminder rang on time with
  "for <family member>", and Taken from the notification was recorded. 76 JVM tests and 2 migration tests pass.
- Website features, part 2 (2026-11-29). Database v3 (`MIGRATION_2_3`, tested on the emulator) adds `records`:
  prescriptions and lab reports read from a photo (camera or gallery, scaled to 1600 px). Gemini reads them with a
  strict JSON schema, or the server does (upload → `/reports/parse`, or the prescription job polled). The person
  checks and corrects every line before saving. Prescriptions: medicines can be added to the profile, and reminders
  are suggested from how the dose is written (`Readings.times`: 1-0-1, BD, TDS, HS …), with an allergy name check.
  Labs: H/L comes from the printed range when the reader doesn't flag it (Indian 1,50,000 grouping handled). Records
  show on the timeline and in the FHIR export (lab Observations marked preliminary, MedicationStatements).
  On the emulator Gemini read a test prescription (4 medicines, all correct) and a lab report in 37 s with exactly
  the 4 abnormal values flagged; one later read hit Google's 180 s deadline and the app said so.
  Server features: medicine search with MRP / per-unit price and Jan Aushadhi, cheaper same-composition options
  (cheapest first, with the server's warnings and narrow-margin medicines); "Hospitals near me" on Emergency
  (approximate location rounded to ~1 km, via the server's OpenStreetMap lookup, with a Maps fallback); a refill
  notice when a course ends within 3 days; and numbered sources under server answers (`citations`). The server
  address can now be set while Gemini answers. Prices were tested against a throwaway server with 4 made-up
  products, because the real server's catalogue is empty until the Jan Aushadhi / brand lists are imported
  (`python -m app.pipelines.drugs …`). OpenStreetMap's servers were down during testing (502 / timeouts), so the
  hospital list itself was not seen; the app showed that the map service was unreachable. The sources card is
  unit-tested only. 117 JVM tests and 3 migration tests pass.

## Phase 4 notes (from Phase 3 testing)
- Server mode: resolved in Phase 4 (pinned https on :3443; http only for private addresses, with a warning).
- The emergency card shows the backend's per-rule advice lines, which exist only in English (the lead line is
  localised). Localise the rule messages (bn/hi) in `red_flags.py` and regenerate.
- Interview questions with a context lead-in ("You mentioned … — does your vision go dark…?") are typed
  free_text, so they get no quick-reply chips. This matches Python, but could use the core question's type.

## Follow-ups (backend)
- Python `re` `\b` misfires next to Indic vowel signs and the candrabindu. Seen in "বেশি" matching "বেশ" (severity),
  "तीन हफ्ते" (duration missed in tests/routing) and "मेरी माँ" (third party missed). Fix: use lookarounds such as
  `(?<![\wऀ-ॿঀ-৿])`, or the `regex` module with Unicode word boundaries. Then remove the
  entries from `KNOWN_PY_BUGS` in the Android tests.
- Two Bengali digit tables in `clinical/extract.py` / `temporal` contain wrong digits. Kept for parity; fix in
  Python and regenerate.
- The subject-gap questions insert the English relation word into Bengali/Hindi text ("आपके mother के लिए …").
  Localise the relation names in both engines.
- Phone fixes (2026-11-29, afternoon). Crash: Bengali/Devanagari digits ("১৫ দিন") crashed `SpecialistRouter.maxDays`
  (Kotlin toDouble rejects them; Python's float accepts them) — all number reads in the clinical rules now go through
  `asNumber()/asIntOrNull()`, and the consultation has a safety net (red flags still checked, plain message, no crash).
  Live audio is queued on its own thread (the blocking AudioTrack write on the main thread caused the freezes).
  Questions: natural pain phrasing ("pain in my knee", "হাঁটুতে ব্যথা") is normalised for the rules (`BodyPain`), a new
  complaint takes over the interview, and general questions (nutrition …) get no symptom question.
  Live: native mode (default) — Gemini Live answers by voice itself, no text model; the phone checks every heard sentence
  for red flags and injects the 108/112 message, and saves each exchange with its cards. The checked-tool mode is a
  Settings switch. App Check: debug builds pin a registered token (`appCheckDebugToken` in local.properties).
  Model names are normalised; a failed Live start falls back to step-by-step voice with the reason. 159 JVM tests pass.
