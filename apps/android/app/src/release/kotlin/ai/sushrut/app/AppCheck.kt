package ai.sushrut.app

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.appcheck.appCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory

/** Release builds: Play Integrity attests that Gemini requests come from this genuine app. */
@Suppress("UNUSED_PARAMETER")
internal fun installAppCheck(context: Context) = Firebase.appCheck.installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance())
