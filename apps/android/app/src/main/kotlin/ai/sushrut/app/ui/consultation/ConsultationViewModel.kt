package ai.sushrut.app.ui.consultation

import ai.sushrut.conversation.TurnCards
import ai.sushrut.conversation.EmergencyCard
import ai.sushrut.clinical.RedFlags
import ai.sushrut.ai.AiRouter
import ai.sushrut.app.R
import ai.sushrut.app.voice.VoiceController
import ai.sushrut.app.voice.micSource
import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiFailure
import ai.sushrut.conversation.ChatTurn
import ai.sushrut.conversation.ModelAnswer
import ai.sushrut.conversation.Prompts
import android.content.Context
import android.content.res.Configuration
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import ai.sushrut.conversation.ConsultationEngine
import ai.sushrut.conversation.ConsultationSummary
import ai.sushrut.conversation.EngineState
import ai.sushrut.conversation.TurnInput
import ai.sushrut.data.AppSettings
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

data class ConsultationUi(
    val loading: Boolean = true,
    val consultationId: String? = null,
    val turns: List<ChatTurn> = emptyList(),
    val busy: Boolean = false,
    val summary: ConsultationSummary? = null,
    val language: String = "en",
    /** The AI's reply written so far while it streams (replaced by the checked answer). */
    val draft: String? = null,
)

/**
 * One consultation turn: the on-device engine decides safety, doctor, tests and the next question first
 * ([ConsultationEngine.prepare]); the chosen AI route then writes the words (streamed as a draft); the device
 * composes the final reply and cards. Emergencies never wait for the AI. If the AI can't be used, the device
 * answers and says why under the reply — never a silent fallback.
 */
@HiltViewModel
class ConsultationViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val repo: ConsultationRepository,
    private val profiles: ProfileRepository,
    settingsRepo: SettingsRepository,
    private val ai: AiRouter,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {
    private val existingId: String? = savedState["id"]
    private val _ui = MutableStateFlow(ConsultationUi())
    val ui: StateFlow<ConsultationUi> = _ui.asStateFlow()
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    private var engineState = EngineState()

    init {
        viewModelScope.launch {
            val lang = settingsRepo.settings.first().language
            val rec = existingId?.let { repo.load(it) }
            if (rec != null) {
                engineState = rec.state
                _ui.value = ConsultationUi(false, rec.item.id, rec.turns,
                    summary = rec.item.summary.takeIf { rec.item.endedAt != null }, language = rec.language)
            } else _ui.value = ConsultationUi(loading = false, language = lang)
        }
    }

    /** Voice consultation. Server: turn by turn. Firebase: Gemini Live, speaking only what [runTurn] returns. */
    val voice = VoiceController(
        context = appContext, scope = viewModelScope, ai = ai, mic = { micSource(appContext) },
        ask = { text, aiWaitMs -> runTurn(text, aiWaitMs) },
        settings = { settingsRepo.settings.first().let { s -> Triple(_ui.value.language, s.speechRate, s.elderlyMode) } },
        liveModel = { settingsRepo.settings.first().liveModel },
        liveFallbackNote = { why -> localized(_ui.value.language).getString(R.string.voice_live_fallback, why) },
        liveNative = { settingsRepo.settings.first().let { s -> s.liveNative to s.voiceName } },
        recordLive = { user, spoken -> recordLiveTurn(user, spoken) },
        emergencyFor = { text, lang ->
            RedFlags.check(text, lang, null).takeIf { it.triggered }?.messages?.joinToString(" ")?.ifBlank { null }
        },
        unavailable = { detail -> localized(_ui.value.language).getString(R.string.voice_unavailable, detail) },
        contextSummary = {
            _ui.value.turns.takeLast(6).joinToString("\n") { t ->
                val who = if (t.role == "user") "Patient" else "SushrutAI"
                "$who: ${t.text.take(300)}"
            }
        },
    )

    override fun onCleared() { voice.release() }

    fun send(raw: String) { viewModelScope.launch { runTurn(raw) } }

    /** One turn; returns the assistant's turn, or null when it wasn't sent (empty, busy, still loading). */
    /**
     * One turn; returns the assistant's turn, or null when it wasn't sent (empty, busy, still loading).
     * [aiWaitMs]: how long the AI engine may take before the phone answers on its own (Gemini Live passes a
     * short wait, because the live voice is waiting on this reply).
     */
    suspend fun runTurn(raw: String, aiWaitMs: Long = 90_000): ChatTurn? {
        val text = raw.trim()
        val cur = _ui.value
        if (text.isEmpty() || cur.busy || cur.loading) return null
        val userTurn = ChatTurn(UUID.randomUUID().toString(), "user", text, System.currentTimeMillis())
        _ui.update { it.copy(turns = it.turns + userTurn, busy = true, summary = null) }
        run {
            // A consultation row is created with the first message, so History never fills with empty visits
            val id = cur.consultationId ?: repo.start(cur.language, "device").also { nid -> _ui.update { it.copy(consultationId = nid) } }
            val profile = profiles.current()
            val prepared = try {
                withContext(Dispatchers.Default) {
                    ConsultationEngine.prepare(TurnInput(text, cur.language, cur.turns, engineState, profile.facts()))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return engineFailed(id, userTurn, text, cur.language, profile.ageYears, e)
            }
            var model: ModelAnswer? = null
            var note: String? = null
            if (prepared.wantsAi) {
                when (val route = ai.route()) {
                    is AiRouter.Route.None -> note = failureNote(route.reason, route.detail, cur.language)
                    is AiRouter.Route.Use -> {
                        val result = withTimeoutOrNull(aiWaitMs) {
                            var last: AiEvent? = null
                            route.provider.answer(prepared.aiRequest()).collect { ev ->
                                if (ev is AiEvent.Draft) _ui.update { it.copy(draft = Prompts.guard(ev.text).first) } else last = ev
                            }
                            last
                        }
                        when (result) {
                            is AiEvent.Answer -> model = result.answer
                            is AiEvent.Failed -> note = failureNote(result.reason, result.detail, cur.language)
                            else -> note = failureNote(AiFailure.OFFLINE, "no answer in ${aiWaitMs / 1000} s", cur.language)
                        }
                    }
                }
            }
            val out = try {
                withContext(Dispatchers.Default) { ConsultationEngine.compose(prepared, model, note) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return engineFailed(id, userTurn, text, cur.language, profile.ageYears, e)
            }
            val u = userTurn.copy(classification = out.patientClassification)
            val a = ChatTurn(UUID.randomUUID().toString(), "assistant", out.reply, System.currentTimeMillis(), out.cards, out.assistantClassification)
            engineState = out.state
            repo.appendTurn(id, u)
            repo.appendTurn(id, a)
            repo.saveState(id, out.state, out.emergency)
            profiles.offer(out.suggestions, id)
            val turns = _ui.value.turns.dropLast(1) + u + a
            repo.updateSummary(id, ConsultationEngine.summarize(turns, cur.language))
            _ui.update { it.copy(turns = turns, busy = false, draft = null) }
            return a
        }
    }

    /**
     * Safety net: if the rules engine throws on a message (a bug like Bengali digits once did), the consultation
     * goes on instead of the app closing. Red flags are still checked on the message, and the person is told plainly.
     */
    private suspend fun engineFailed(id: String, userTurn: ChatTurn, text: String, lang: String, age: Int?, e: Exception): ChatTurn {
        android.util.Log.e("SushrutEngine", "consultation engine failed on a message", e)
        val flags = runCatching { RedFlags.check(text, lang, age?.toDouble()) }.getOrNull()
        val res = localized(lang)
        val emergency = flags?.takeIf { it.triggered }?.let {
            EmergencyCard(it.kind ?: "emergency", it.messages, it.callNumbers.ifEmpty { listOf("108", "112") })
        }
        val reply = (emergency?.messages.orEmpty() + res.getString(R.string.engine_failed)).joinToString("\n\n")
        val a = ChatTurn(UUID.randomUUID().toString(), "assistant", reply, System.currentTimeMillis(),
            TurnCards(emergency = emergency))
        runCatching { repo.appendTurn(id, userTurn); repo.appendTurn(id, a) }
        _ui.update { it.copy(turns = it.turns + a, busy = false, draft = null) }
        return a
    }

    /**
     * Native Live: Gemini answered by voice. Save the exchange exactly as spoken, with the phone's own cards
     * (symptoms, doctor, tests, red flags) worked out from what the person said.
     */
    private suspend fun recordLiveTurn(userText: String, spoken: String) {
        val cur = _ui.value
        val id = cur.consultationId ?: repo.start(cur.language, "live").also { nid -> _ui.update { it.copy(consultationId = nid) } }
        val userTurn = ChatTurn(UUID.randomUUID().toString(), "user", userText, System.currentTimeMillis())
        val out = runCatching {
            withContext(Dispatchers.Default) {
                val p = ConsultationEngine.prepare(TurnInput(userText, cur.language, cur.turns, engineState, profiles.current().facts()))
                ConsultationEngine.compose(p, ModelAnswer(spoken, provider = "live"))
            }
        }.getOrNull()
        val u = userTurn.copy(classification = out?.patientClassification)
        // The card for the next question is dropped: Gemini asked its own question aloud
        val a = ChatTurn(UUID.randomUUID().toString(), "assistant", spoken, System.currentTimeMillis(),
            out?.cards?.copy(question = null, answeredBy = "live"), out?.assistantClassification)
        out?.let { engineState = it.state }
        repo.appendTurn(id, u); repo.appendTurn(id, a)
        out?.let { repo.saveState(id, it.state, it.emergency); profiles.offer(it.suggestions, id) }
        val turns = _ui.value.turns + u + a
        repo.updateSummary(id, ConsultationEngine.summarize(turns, cur.language))
        _ui.update { it.copy(turns = turns) }
    }

    private fun localized(lang: String) = appContext.createConfigurationContext(Configuration(appContext.resources.configuration)
        .apply { setLocale(Locale.forLanguageTag(lang)) }).resources

    private fun failureNote(reason: AiFailure, detail: String, lang: String): String {
        val res = localized(lang)
        val id = when (reason) {
            AiFailure.NO_CONSENT -> R.string.ai_note_no_consent
            AiFailure.NOT_CONFIGURED -> R.string.ai_note_not_configured
            AiFailure.OFFLINE -> R.string.ai_note_offline
            AiFailure.UNTRUSTED_CERTIFICATE -> R.string.ai_note_untrusted
            AiFailure.SERVER_ERROR, AiFailure.BAD_RESPONSE -> R.string.ai_note_error
        }
        return res.getString(id, detail)
    }

    fun end() {
        voice.stop()
        val cur = _ui.value
        val id = cur.consultationId ?: return
        viewModelScope.launch {
            val s = ConsultationEngine.summarize(cur.turns, cur.language)
            repo.finish(id, s)
            _ui.update { it.copy(summary = s) }
        }
    }
}
