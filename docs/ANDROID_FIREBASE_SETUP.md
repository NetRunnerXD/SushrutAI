# Android app — set up Gemini via Firebase

The Android app's default AI engine calls Google Gemini **from the phone** through Firebase AI Logic. No Gemini API
key is put in the app: Firebase holds it, and App Check makes sure requests come from the genuine app. Without this
setup the app still works. It answers with its on-device clinical engine, and Home says "Gemini isn't set up in this
build".

## 1. Create the Firebase project (free Spark plan)
1. Open <https://console.firebase.google.com> → **Add project** (Google Analytics is not needed).
2. **Build → AI Logic → Get started** → choose **Gemini Developer API** (free tier). This creates and stores the
   API key inside Firebase.

## 2. Register the Android app
1. Project overview → **Add app → Android**.
2. Package name: `ai.sushrut.app` (must match exactly).
3. Add your debug SHA-1. In `sushrutai/apps/android`:
   ```powershell
   $env:JAVA_HOME = "C:\Users\<you>\.jdks\jbr-21.0.11"
   .\gradlew.bat signingReport
   ```
   Copy the `SHA1` of the `debug` variant. Add your release key's SHA-1 too when you have one.
4. Download **`google-services.json`** and put it at `sushrutai/apps/android/app/google-services.json`.
   It is git-ignored. The build applies the Google Services plugin only when the file exists.

## 3. App Check
1. Firebase console → **App Check** → register the Android app with **Play Integrity** (used by release builds).
2. Debug builds and emulators use the **debug provider**: run the debug app once, find the line
   `DebugAppCheckProvider: Enter this debug secret into the allow list …` in logcat, then add that token under
   App Check → Apps → ⋮ → **Manage debug tokens**.
3. When it works, turn on **enforcement** for AI Logic in App Check.

## 4. Build and use
```powershell
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
In the app: **Settings → AI engine → Gemini via Firebase**, and make sure **Allow cloud AI** is on (asked during
onboarding). The model defaults to `gemini-3.8-flash` (Google retired `gemini-2.5-flash` for new projects; an old stored name is replaced automatically). You can change it in Settings → Gemini model when Google
releases newer ones.

## What is sent to Gemini
Only when "Allow cloud AI" is on: the current message, the last 12 messages of this consultation, and a short
context block (age, sex, known conditions, medicines and allergies from the profile, plus the symptoms, doctor and
tests the app's rules found). Nothing is sent for emergencies: those are answered instantly on the phone.

## Checking Gemini from the PC
`apps/android/tools/gemini_latency.py <google-services.json> <registered debug token> [model]` exchanges the
debug token for an App Check token, then times two `generateContent` calls. It uses the same endpoints as the app,
so it shows whether slowness is on Google's side or in the app. Nothing secret is printed. Instrumented equivalent:
`GeminiSmokeTest` (run it by class name with `adb -s <emulator> shell am instrument -e class ai.sushrut.app.GeminiSmokeTest …`).

On 2026-11-29 (this project, free tier): the App Check exchange took 1.1 s, but `gemini-3.8-flash` and
`gemini-3.5-flash` took 70–180 s per call, or failed with `503 Deadline expired`, from the PC and the emulator
alike. The app waits 90 s and then answers with the on-device engine, saying why. Check the project's quota and
usage tier (Google AI Studio / Firebase console) if this continues.

