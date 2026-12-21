package ai.sushrut.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class AiEngine { FIREBASE, SERVER }
enum class ThemeChoice { SYSTEM, LIGHT, DARK, HIGH_CONTRAST }
/** App palette (Settings > Appearance): Sushrut Healing (default), Midnight Clinic, Ocean Mist, Soft Wellness. */
enum class PaletteChoice { ORIGINAL, MIDNIGHT, OCEAN, WELLNESS }
/** The orb's look: Neural seed (default) or the classic living orb. */
enum class OrbChoice { NEURAL, CLASSIC }

/** Device settings (no health data — that lives encrypted in Room). */
data class AppSettings(
    val onboarded: Boolean = false,
    val language: String = "en",          // en | bn
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val textScale: Float = 1f,            // 1.0–1.6
    val speechRate: Float = 1f,           // 0.8–1.2 (used by voice in Phase 5)
    val elderlyMode: Boolean = false,
    val reducedMotion: Boolean = false,
    val engine: AiEngine = AiEngine.FIREBASE,
    val serverUrl: String = "",
    val voiceName: String = "Aoede",
    val cloudAiConsent: Boolean = false,  // explicit consent to send consultation text/audio to Gemini or the server
    val notifications: Boolean = true,
    /** SHA-256 of the server's TLS certificate the user confirmed (self-signed LAN certificate), "" = none yet. */
    val serverCertPin: String = "",
    val geminiModel: String = DEFAULT_GEMINI_MODEL,
    /** The speech-to-text transcription model. */
    val transcribeModel: String = DEFAULT_TRANSCRIBE_MODEL,
    /** The voice model (Gemini Live); it only works over a live audio connection, never for text. */
    val liveModel: String = DEFAULT_LIVE_MODEL,
    /** Gemini Live answers by voice itself (true), or only reads the phone's checked text-model answer (false). */
    val liveNative: Boolean = true,
    /**
     * How answers are made. guided: the text model first restates what the person said in plain clinical words, the
     * phone's engine decides, and the voice reads the checked reply word for word. checked: the voice reads the text
     * model's checked answer. native: Gemini Live answers by voice itself.
     */
    val voiceMode: String = "native",
    /** The language the consultation is held in (en | bn | hi); "" = the app's language. */
    val speechLanguage: String = "",
    /** Keep every reply, spoken or written, in [speechLanguage] even when other languages are heard. */
    val languageLock: Boolean = true,
    /** direct: a short doctor-like reply; detailed: fuller explanation of causes and care. */
    val responseStyle: String = "direct",
    /** Diagnose depth: "short" (5 questions), "medium" (10) or "long" (15) before the conclusion. */
    val diagnoseDepth: String = "medium",
    val palette: PaletteChoice = PaletteChoice.ORIGINAL,
    val orb: OrbChoice = OrbChoice.NEURAL,
    /** Debug builds: write every chat turn and engine state to logcat and files/debug (see DebugLog). */
    val debugLog: Boolean = false,
    /** Show an interactive floating assistant bubble over other apps when Sushrut AI is minimized. */
    val floatingAssistant: Boolean = false,
    /** User dismissed the one-time in-app prompt to enable the floating assistant. */
    val floatingAssistantPromptDismissed: Boolean = false,
) {
    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_TRANSCRIBE_MODEL = "gemini-3.5-transcribe"
        const val GEMINI_4_LIVE_MODEL = "gemini-4-live"
        const val GEMINI_4_LIVE_TRANSLATE_MODEL = "gemini-4-live-translate"
        const val LEGACY_LIVE_MODEL = "gemini-3.8-live"
        const val DEFAULT_LIVE_MODEL = GEMINI_4_LIVE_MODEL
        /** Gemini 3 Flash Live. Google's id for that voice model. */
        const val FLASH_LIVE_MODEL = "gemini-3.1-flash-live-preview"
        /** Written answers and photo reads. Anything else stored earlier falls back to the default. */
        val TEXT_MODELS = listOf(DEFAULT_GEMINI_MODEL)
        /** Speech-to-text models. */
        val TRANSCRIBE_MODELS = listOf(DEFAULT_TRANSCRIBE_MODEL, DEFAULT_GEMINI_MODEL)
        /** Voice. Order is the Settings dropdown order; the first is the default. */
        val LIVE_MODELS = listOf(GEMINI_4_LIVE_MODEL, GEMINI_4_LIVE_TRANSLATE_MODEL, LEGACY_LIVE_MODEL, FLASH_LIVE_MODEL)
        /** Live / native-audio models answer only over a streaming voice connection. */
        fun isLiveModel(name: String): Boolean = name.trim().lowercase().let { "live" in it || "native-audio" in it }

        /**
         * Model ids are lower case with dashes ("gemini-3.8-live"). Typed forms such as "Gemini 3.8-live",
         * "models/gemini-3.8-live" or a trailing space are tidied; anything else is not a model id (Google closes
         * a Live connection at setup with "unexpected model name format").
         */
        fun normaliseModel(raw: String?): String? {
            val s = raw?.trim()?.lowercase()?.removePrefix("models/")?.replace(Regex("\\s+"), "-") ?: return null
            return s.takeIf { Regex("^[a-z0-9][a-z0-9.\\-]*[a-z0-9]$").matches(it) }
        }

        /** The text model to use: only a model offered in Settings. */
        fun usableModel(stored: String?): String =
            normaliseModel(stored)?.takeIf { it in TEXT_MODELS } ?: DEFAULT_GEMINI_MODEL

        /** The transcribe/STT model to use: only a model offered in Settings. */
        fun usableTranscribeModel(stored: String?): String =
            normaliseModel(stored)?.takeIf { it in TRANSCRIBE_MODELS } ?: DEFAULT_TRANSCRIBE_MODEL

        /** The voice model to use: only a Live model offered in Settings. A Live name saved in the text field is moved here. */
        fun usableLiveModel(stored: String?, textStored: String? = null): String =
            normaliseModel(stored)?.takeIf { it in LIVE_MODELS }
                ?: normaliseModel(textStored)?.takeIf { it in LIVE_MODELS } ?: DEFAULT_LIVE_MODEL
    }

    /** Elderly mode never shows text smaller than 1.3×. */
    val effectiveTextScale: Float get() = if (elderlyMode) maxOf(textScale, 1.3f) else textScale
}

private val Context.store: DataStore<Preferences> by preferencesDataStore("settings")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val ctx: Context) {
    private object K {
        val onboarded = booleanPreferencesKey("onboarded")
        val language = stringPreferencesKey("language")
        val theme = stringPreferencesKey("theme")
        val textScale = floatPreferencesKey("text_scale")
        val speechRate = floatPreferencesKey("speech_rate")
        val elderly = booleanPreferencesKey("elderly")
        val reducedMotion = booleanPreferencesKey("reduced_motion")
        val engine = stringPreferencesKey("engine")
        val serverUrl = stringPreferencesKey("server_url")
        val voice = stringPreferencesKey("voice")
        val cloudConsent = booleanPreferencesKey("cloud_consent")
        val notifications = booleanPreferencesKey("notifications")
        val certPin = stringPreferencesKey("server_cert_pin")
        val geminiModel = stringPreferencesKey("gemini_model")
        val transcribeModel = stringPreferencesKey("transcribe_model")
        val liveModel = stringPreferencesKey("live_model")
        val liveNative = booleanPreferencesKey("live_native")
        val voiceMode = stringPreferencesKey("voice_mode")
        val speechLanguage = stringPreferencesKey("speech_language")
        val languageLock = booleanPreferencesKey("language_lock")
        val responseStyle = stringPreferencesKey("response_style")
        val diagnoseDepth = stringPreferencesKey("diagnose_depth")
        val tokens = stringPreferencesKey("server_tokens_enc")
        val activeMember = stringPreferencesKey("active_member")
        val palette = stringPreferencesKey("palette")
        val orb = stringPreferencesKey("orb_style")
        val debugLog = booleanPreferencesKey("debug_log")
        val floatingAssistant = booleanPreferencesKey("floating_assistant")
        val floatingPromptDismissed = booleanPreferencesKey("floating_prompt_dismissed")
    }

    val settings: Flow<AppSettings> = ctx.store.data.map { p ->
        val d = AppSettings()
        AppSettings(
            onboarded = p[K.onboarded] ?: d.onboarded,
            language = p[K.language] ?: d.language,
            theme = p[K.theme]?.let { runCatching { ThemeChoice.valueOf(it) }.getOrNull() } ?: d.theme,
            textScale = p[K.textScale] ?: d.textScale,
            speechRate = p[K.speechRate] ?: d.speechRate,
            elderlyMode = p[K.elderly] ?: d.elderlyMode,
            reducedMotion = p[K.reducedMotion] ?: d.reducedMotion,
            engine = p[K.engine]?.let { runCatching { AiEngine.valueOf(it) }.getOrNull() } ?: d.engine,
            serverUrl = p[K.serverUrl] ?: d.serverUrl,
            voiceName = p[K.voice] ?: d.voiceName,
            cloudAiConsent = p[K.cloudConsent] ?: d.cloudAiConsent,
            notifications = p[K.notifications] ?: d.notifications,
            serverCertPin = p[K.certPin] ?: d.serverCertPin,
            geminiModel = AppSettings.usableModel(p[K.geminiModel]),
            transcribeModel = AppSettings.usableTranscribeModel(p[K.transcribeModel]),
            liveModel = AppSettings.usableLiveModel(p[K.liveModel], p[K.geminiModel]),
            liveNative = p[K.liveNative] ?: true, voiceMode = p[K.voiceMode]?.takeIf { it in VOICE_MODES } ?: if (p[K.liveNative] == false) "checked" else "native",
            speechLanguage = p[K.speechLanguage] ?: "", languageLock = p[K.languageLock] ?: true,
            responseStyle = p[K.responseStyle] ?: "direct",
                diagnoseDepth = p[K.diagnoseDepth] ?: "medium",
            palette = p[K.palette]?.let { runCatching { PaletteChoice.valueOf(it) }.getOrNull() } ?: d.palette,
            orb = p[K.orb]?.let { runCatching { OrbChoice.valueOf(it) }.getOrNull() } ?: d.orb,
            debugLog = p[K.debugLog] ?: false,
        )
    }

    suspend fun update(f: (AppSettings) -> AppSettings) {
        ctx.store.edit { p ->
            val cur = AppSettings(
                onboarded = p[K.onboarded] ?: false, language = p[K.language] ?: "en",
                theme = p[K.theme]?.let { runCatching { ThemeChoice.valueOf(it) }.getOrNull() } ?: ThemeChoice.SYSTEM,
                textScale = p[K.textScale] ?: 1f, speechRate = p[K.speechRate] ?: 1f, elderlyMode = p[K.elderly] ?: false,
                reducedMotion = p[K.reducedMotion] ?: false,
                engine = p[K.engine]?.let { runCatching { AiEngine.valueOf(it) }.getOrNull() } ?: AiEngine.FIREBASE,
                serverUrl = p[K.serverUrl] ?: "", voiceName = p[K.voice] ?: "Aoede",
                cloudAiConsent = p[K.cloudConsent] ?: false, notifications = p[K.notifications] ?: true,
                serverCertPin = p[K.certPin] ?: "", geminiModel = AppSettings.usableModel(p[K.geminiModel]),
                transcribeModel = AppSettings.usableTranscribeModel(p[K.transcribeModel]),
                liveModel = AppSettings.usableLiveModel(p[K.liveModel], p[K.geminiModel]),
                liveNative = p[K.liveNative] ?: true, voiceMode = p[K.voiceMode]?.takeIf { it in VOICE_MODES } ?: if (p[K.liveNative] == false) "checked" else "native",
                speechLanguage = p[K.speechLanguage] ?: "", languageLock = p[K.languageLock] ?: true,
                responseStyle = p[K.responseStyle] ?: "direct",
                diagnoseDepth = p[K.diagnoseDepth] ?: "medium",
                palette = p[K.palette]?.let { runCatching { PaletteChoice.valueOf(it) }.getOrNull() } ?: PaletteChoice.ORIGINAL,
                orb = p[K.orb]?.let { runCatching { OrbChoice.valueOf(it) }.getOrNull() } ?: OrbChoice.NEURAL,
                debugLog = p[K.debugLog] ?: false,
            )
            val n = f(cur)
            p[K.onboarded] = n.onboarded; p[K.language] = n.language; p[K.theme] = n.theme.name
            p[K.textScale] = n.textScale.coerceIn(1f, 1.6f); p[K.speechRate] = n.speechRate.coerceIn(0.8f, 1.2f)
            p[K.elderly] = n.elderlyMode; p[K.reducedMotion] = n.reducedMotion; p[K.engine] = n.engine.name
            p[K.serverUrl] = n.serverUrl.trim(); p[K.voice] = n.voiceName; p[K.cloudConsent] = n.cloudAiConsent
            p[K.notifications] = n.notifications
            // A new server address means a new certificate to confirm and a new login there
            if (n.serverUrl.trim() != cur.serverUrl) { p.remove(K.certPin); p.remove(K.tokens) } else p[K.certPin] = n.serverCertPin
            p[K.liveModel] = AppSettings.usableLiveModel(n.liveModel, n.geminiModel)
            p[K.liveNative] = n.liveNative
            p[K.voiceMode] = n.voiceMode.takeIf { it in VOICE_MODES } ?: "native"
            p[K.speechLanguage] = n.speechLanguage.takeIf { it in setOf("en", "bn", "hi") }.orEmpty()
            p[K.languageLock] = n.languageLock
            p[K.responseStyle] = if (n.responseStyle == "detailed") "detailed" else "direct"
            p[K.diagnoseDepth] = if (n.diagnoseDepth in setOf("short", "medium", "long")) n.diagnoseDepth else "medium"
            p[K.geminiModel] = AppSettings.usableModel(n.geminiModel)
            p[K.transcribeModel] = AppSettings.usableTranscribeModel(n.transcribeModel)
            p[K.palette] = n.palette.name; p[K.orb] = n.orb.name
            p[K.debugLog] = n.debugLog
            p[K.floatingAssistant] = n.floatingAssistant
            p[K.floatingPromptDismissed] = n.floatingAssistantPromptDismissed
            if (cur.debugLog && !n.debugLog) DebugLog.clear(ctx)
        }
    }

    /** Whose health the app is showing: "self" or a family member's id. */
    val activeMember: Flow<String> = ctx.store.data.map { it[K.activeMember] ?: SELF }
    suspend fun setActiveMember(id: String) { ctx.store.edit { it[K.activeMember] = id } }

    /** Server login tokens (guest account on the user's own SushrutAI server), stored encrypted. */
    suspend fun serverTokens(): String? = ctx.store.data.first()[K.tokens]
    suspend fun setServerTokens(enc: String?) { ctx.store.edit { if (enc == null) it.remove(K.tokens) else it[K.tokens] = enc } }

    suspend fun clear() { ctx.store.edit { it.clear() } }
}

/** guided (understand, decide, read out), checked (read the text model's answer), native (Gemini Live answers itself). */
val VOICE_MODES = listOf("guided", "checked", "native")
