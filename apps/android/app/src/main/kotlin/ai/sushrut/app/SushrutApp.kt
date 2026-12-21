package ai.sushrut.app

import ai.sushrut.app.overlay.OverlayAppTracker
import ai.sushrut.data.SettingsRepository
import android.app.Application
import com.google.firebase.FirebaseApp
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class SushrutApp : Application() {
    @Inject lateinit var settingsRepo: SettingsRepository

    override fun onCreate() {
        super.onCreate()
        // With google-services.json, Firebase initialises itself; protect Gemini calls with App Check
        // (Play Integrity in release, a debug token on emulators — see docs/ANDROID_FIREBASE_SETUP.md).
        if (FirebaseApp.getApps(this).isNotEmpty()) installAppCheck(this)
        registerActivityLifecycleCallbacks(OverlayAppTracker(this, settingsRepo))
    }
}
