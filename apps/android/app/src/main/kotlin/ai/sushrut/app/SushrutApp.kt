package ai.sushrut.app

import android.app.Application
import com.google.firebase.FirebaseApp
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class SushrutApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // With google-services.json, Firebase initialises itself; protect Gemini calls with App Check
        // (Play Integrity in release, a debug token on emulators — see docs/ANDROID_FIREBASE_SETUP.md).
        if (FirebaseApp.getApps(this).isNotEmpty()) installAppCheck(this)
    }
}
