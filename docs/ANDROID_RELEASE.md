# Android app — release build

Package `ai.sushrut.app`, version `0.1.0`. The release build turns on R8 (minify and resource shrinking).
The rules in `apps/android/app/proguard-rules.pro` keep the kotlinx.serialization classes navigation needs.

## 1. Signing key

`assembleRelease` is unsigned until `apps/android/keystore.properties` exists. That file is git-ignored.

```properties
storeFile=release.keystore
storePassword=...
keyAlias=sushrut
keyPassword=...
```

`storeFile` is relative to `apps/android`. Keep the `.keystore` next to it (also git-ignored). Create the key
once with `keytool` and add its SHA-1 in Firebase beside the debug SHA-1 (`docs/ANDROID_FIREBASE_SETUP.md`).

## 2. Build

JDK 17–21. JDK 24 cannot run AGP 8.12.

```powershell
cd sushrutai\apps\android
$env:JAVA_HOME = "C:\Users\<you>\.jdks\jbr-21.0.11"
.\gradlew.bat assembleRelease
```

The APK is `app\build\outputs\apk\release\app-release.apk`.

`assembleBenchmark` is the same release code, signed with the debug key and marked profileable, so it can be
installed on an emulator and measured. It is not a build to ship. Pass `-Psushrut.collectProfile=true` only when
refreshing the profile below. That flag turns R8 off so the collected rules still use real method names.

## 3. Baseline profile

`app/src/main/baseline-prof.txt` is the consultation, Settings and History journey.
`app/src/main/startup-prof.txt` is the opening screen only. A startup profile that includes the whole app makes
cold start slower, so the two files stay separate. ProfileInstaller puts them in the APK for phones that do not
receive a profile from Play. R8 rewrites the rules to match the shrunk release code.

Refresh them on an emulator (API 33+). Do not point `adb` at a personal phone. The generator walks onboarding
with the default taps, then Home, a consultation field, Settings and History.

```powershell
cd sushrutai\apps\android
$env:JAVA_HOME = "C:\Users\<you>\.jdks\jbr-21.0.11"
.\gradlew.bat :app:assembleBenchmark :baselineprofile:assembleBenchmark -Psushrut.collectProfile=true
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -s emulator-5554 install -r app\build\outputs\apk\benchmark\app-benchmark.apk
& $adb -s emulator-5554 install -r baselineprofile\build\outputs\apk\benchmark\baselineprofile-benchmark.apk
& $adb -s emulator-5554 shell pm clear ai.sushrut.app
& $adb -s emulator-5554 shell am instrument -w -e androidx.benchmark.enabledRules BaselineProfile -e class ai.sushrut.baselineprofile.BaselineProfileGenerator ai.sushrut.baselineprofile/androidx.test.runner.AndroidJUnitRunner
& $adb -s emulator-5554 pull /storage/emulated/0/Android/media/ai.sushrut.baselineprofile/BaselineProfileGenerator_startup-startup-prof.txt app\src\main\startup-prof.txt
& $adb -s emulator-5554 pull /storage/emulated/0/Android/media/ai.sushrut.baselineprofile/BaselineProfileGenerator_journey-baseline-prof.txt app\src\main\baseline-prof.txt
```

Compose replaces text nodes between a lookup and a click. The generator looks the label up again when that happens.

Then build once more without `-Psushrut.collectProfile` so R8 rewrites the new files into the APK.

## 4. Startup, measured on the emulator

The emulator is not a low-end phone. Numbers move around by a few hundred milliseconds between runs.
On 2026-11-28, after the profile was installed, eight cold starts (`am start -W`, TotalTime) gave:

| Compilation | Times (ms) | Median |
|---|---|---|
| verify (no ahead-of-time) | 1188, 593, 1185, 1455, 1178, 1119, 1234, 1215 | 1187 |
| speed-profile (the checked-in profile) | 411, 1124, 1140, 1019, 905, 999, 582, 1126 | 1009 |

Re-measured on 2026-11-29 with the current benchmark build (same method, script `startup.py` style):

| Compilation | Times (ms) | Median |
|---|---|---|
| verify | 1238, 988, 1594, 1139, 1158, 1149, 1316, 1078 | 1154 |
| speed-profile | 1065, 907, 1087, 1131, 1005, 1058, 917, 1026 | 1042 |

About 10 % faster with the profile, and much steadier (worst run 1131 ms vs 1594 ms). Earlier the same day, with
less load on the PC, a no-profile run measured 874 ms — compare only runs made back to back.

## 5. When the network is down

The on-device clinical engine still answers. The reply says why the chosen AI engine did not write it:

- Cloud AI is off, or Firebase / the server URL is not set up.
- The server cannot be reached, or its certificate is not the one you trusted.
- The server or Gemini returns an error, or the answer is empty or cut off.
- No answer arrives within 90 seconds.

Voice shows an error state with Try again. Emergency numbers open the dialer with no network. The unreachable-server
path is `ServerAiProviderTest` (`unreachable server is reported as offline`).

## 6. Accessibility

The Phase 7 audit walks onboarding, Home, one consultation turn, Settings, Profile, History and Emergency with
Google's accessibility checks (touch targets, TalkBack labels, contrast, duplicate clickables). One false positive
is suppressed: an edit field clipped by the bottom edge at 200% text, whose label TalkBack still reads.
Checked on the emulator at 200% text in dark mode, and at normal size in light mode. High-contrast theme is a
Settings choice. `core/designsystem` ContrastTest checks the token pairs (WCAG AA in light and dark, AAA for
body text in high contrast). `AccessibilityCheckerControlTest` proves the checker fails on a 20 dp unlabelled
button, so a clean audit means something. Run instrumented tests with `adb -s emulator-5554 shell am instrument`
(below) rather than `connectedAndroidTest`, which installs on every connected device, including a personal phone.

```powershell
& $adb -s emulator-5554 install -r app\build\outputs\apk\debug\app-debug.apk
& $adb -s emulator-5554 install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
& $adb -s emulator-5554 shell am instrument -w ai.sushrut.app.test/androidx.test.runner.AndroidJUnitRunner
```

## 7. Firebase App Check (needed for Gemini)

The project enforces App Check, so Gemini answers only attested apps. On 2026-11-29 the debug build on the
emulator got `403 App attestation failed` until its token is registered. The app showed the reason and answered
with the on-device engine.

- **Debug builds** (emulator or a test phone) use the debug provider. On first launch it logs
  `Firebase App Check debug token: <uuid>` (`adb logcat | findstr DebugAppCheckProvider`). Add that token in the
  Firebase console → App Check → Apps → ⋮ → Manage debug tokens. Every device or emulator install has its own token.
- **Release builds** use Play Integrity. Add the release key's **SHA-256** in Project settings → Your apps, link the
  Google Cloud project in App Check → Play Integrity, and install from Play (internal testing is fine). A sideloaded
  release APK cannot pass Play Integrity, so its Gemini route fails while enforcement is on. The server route and
  the on-device engine still work.
