package ai.sushrut.ai

import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiFailure
import ai.sushrut.conversation.AiProvider
import ai.sushrut.data.AiEngine
import ai.sushrut.data.AppSettings
import ai.sushrut.data.SettingsRepository
import ai.sushrut.data.TextCipher
import ai.sushrut.voice.Synthesizer
import ai.sushrut.voice.Transcriber
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/** Picks the AI route chosen in Settings — or none, with the honest reason (consent off, no server address …). */
@Singleton
class AiRouter @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val settings: SettingsRepository,
    private val cipher: TextCipher,
) {
    sealed interface Route {
        data class Use(val provider: AiProvider) : Route
        data class None(val reason: AiFailure, val detail: String) : Route
    }

    private var cached: Pair<String, AiProvider>? = null

    private val tokenStore = object : TokenStore {
        override suspend fun load(): ServerTokens? = settings.serverTokens()?.let { enc ->
            runCatching { cipher.dec(enc).split('\n').let { ServerTokens(it[0], it[1]) } }.getOrNull()
        }
        override suspend fun save(t: ServerTokens?) = settings.setServerTokens(t?.let { cipher.enc("${it.access}\n${it.refresh}") })
    }

    suspend fun route(): Route {
        val s = settings.settings.first()
        if (!s.cloudAiConsent) return Route.None(AiFailure.NO_CONSENT, "cloud AI is turned off in Settings")
        val key = "${s.engine}|${s.serverUrl}|${s.serverCertPin}|${s.geminiModel}|${s.transcribeModel}"
        cached?.takeIf { it.first == key }?.let { return Route.Use(it.second) }
        val provider: AiProvider = when (s.engine) {
            AiEngine.FIREBASE -> FirebaseAiProvider(ctx, s.geminiModel, s.transcribeModel)
            AiEngine.SERVER -> when (val c = ServerConnection.parse(s.serverUrl)) {
                is ServerConnection.Check.Invalid -> return Route.None(AiFailure.NOT_CONFIGURED,
                    if (s.serverUrl.isBlank()) "no server address in Settings" else c.why)
                is ServerConnection.Check.Ok -> ServerAiProvider(c.url, ServerConnection.client(s.serverCertPin, host = c.url.host), tokenStore)
            }
        }
        cached = key to provider
        return Route.Use(provider)
    }

/**
     * Speech for voice consultations. The server route is turn-based (its `/voice/live` socket would skip the
     * phone's checks). Firebase, when it is set up, is Gemini Live: the model speaks only the checked reply.
     */
    sealed interface SpeechRoute {
        data class Use(val transcriber: Transcriber, val synthesizer: Synthesizer?) : SpeechRoute
        /** [fallback]: turn-by-turn voice (Gemini transcribes, the phone reads the reply) if Live can't start. */
        data class Live(val open: suspend (LiveTalkConfig, kotlinx.coroutines.CoroutineScope) -> LiveTalkSession, val fallback: Use? = null) : SpeechRoute
        data class None(val reason: AiFailure, val detail: String) : SpeechRoute
    }

    suspend fun speech(): SpeechRoute = when (val r = route()) {
        is Route.None -> SpeechRoute.None(r.reason, r.detail)
        is Route.Use -> when (val p = r.provider) {
            is ServerAiProvider -> SpeechRoute.Use(p.transcriber, p.synthesizer)
            is FirebaseAiProvider -> if (p.configured) SpeechRoute.Live(p::openLive, SpeechRoute.Use(p.transcriber, null))
                else SpeechRoute.None(AiFailure.NOT_CONFIGURED, "Firebase is not set up in this build")
            else -> SpeechRoute.None(AiFailure.NOT_CONFIGURED, "this engine has no speech")
        }
    }

    /**
     * The SushrutAI server for its catalogue and maps, when an address is set — also while Gemini answers the
     * chat. Null (with why) when there is no usable address.
     */
    suspend fun server(): Pair<ServerAiProvider?, String?> {
        val s = settings.settings.first()
        (route() as? Route.Use)?.provider?.let { if (it is ServerAiProvider) return it to null }
        return when (val c = ServerConnection.parse(s.serverUrl)) {
            is ServerConnection.Check.Invalid -> null to (if (s.serverUrl.isBlank()) "no server address in Settings" else c.why)
            is ServerConnection.Check.Ok -> ServerAiProvider(c.url, ServerConnection.client(s.serverCertPin, host = c.url.host), tokenStore) to null
        }
    }

    /** Email sign-in on the SushrutAI server at the address in Settings; null (with why) when there is none. */
    suspend fun account(): Pair<ServerAccount?, String?> {
        val s = settings.settings.first()
        return when (val c = ServerConnection.parse(s.serverUrl)) {
            is ServerConnection.Check.Invalid -> null to (if (s.serverUrl.isBlank()) "no server address in Settings" else c.why)
            is ServerConnection.Check.Ok -> ServerAccount(c.url, ServerConnection.client(s.serverCertPin, 30, c.url.host), tokenStore) to null
        }
    }

    /** After signing in or out: the next request opens a new chat session under the new login. */
    fun forgetSession() { cached = null }

    /** Reading prescription / lab-report photos with the engine chosen in Settings. */
    suspend fun reader(): Pair<DocumentReader?, ReadOutcome.Failed?> = when (val r = route()) {
        is Route.None -> null to ReadOutcome.Failed(r.reason, r.detail)
        is Route.Use -> when (val p = r.provider) {
            is ServerAiProvider -> p to null
            is FirebaseAiProvider -> FirebaseDocumentReader(ctx, settings.settings.first().geminiModel) {
                MedicineCatalogue.index(ctx) { server().first?.medicineIndex() }
            } to null
            else -> null to ReadOutcome.Failed(AiFailure.NOT_CONFIGURED, "this engine can't read photos")
        }
    }

    /** Settings → Test connection: GET /healthz. A self-signed certificate comes back with its fingerprint. */
    sealed interface Probe {
        data class Ok(val encrypted: Boolean) : Probe
        data class NeedsTrust(val fingerprint: String) : Probe
        data class Fail(val why: String) : Probe
    }

    suspend fun probe(s: AppSettings): Probe = withContext(Dispatchers.IO) {
        when (val c = ServerConnection.parse(s.serverUrl)) {
            is ServerConnection.Check.Invalid -> Probe.Fail(c.why)
            is ServerConnection.Check.Ok -> runCatching {
                ServerConnection.client(s.serverCertPin, 20, c.url.host).newCall(Request.Builder().url(c.url.newBuilder().encodedPath("/healthz").build()).build())
                    .execute().use { r -> if (r.isSuccessful) Probe.Ok(c.encrypted) else Probe.Fail("HTTP ${r.code}") }
            }.getOrElse { e ->
                ServerConnection.unconfirmedFingerprint(e)?.let { Probe.NeedsTrust(it) } ?: Probe.Fail(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun isFailure(e: AiEvent) = e is AiEvent.Failed

    /** True when this build carries a Firebase configuration (google-services.json). */
    fun firebaseConfigured(): Boolean = com.google.firebase.FirebaseApp.getApps(ctx).isNotEmpty()
}
