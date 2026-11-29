package ai.sushrut.app

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.appCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

/**
 * Debug builds: the App Check debug provider. Its secret must be registered in the Firebase console. The provider
 * makes a new random secret whenever its stored one is lost (cleared data, some reinstalls), and Firebase then
 * refuses every Gemini call with "App attestation failed". When local.properties has `appCheckDebugToken`, that
 * already-registered secret is stored first, so the provider always uses it.
 */
internal fun installAppCheck(context: Context) {
    val token = BuildConfig.APP_CHECK_DEBUG_TOKEN
    if (token.isNotBlank()) {
        // Same storage the Firebase debug provider reads (StorageHelper in firebase-appcheck-debug)
        val prefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store." + FirebaseApp.getInstance().persistenceKey, Context.MODE_PRIVATE)
        val key = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
        if (prefs.getString(key, null) != token) prefs.edit().putString(key, token).commit()
    }
    Firebase.appCheck.installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance())
}
