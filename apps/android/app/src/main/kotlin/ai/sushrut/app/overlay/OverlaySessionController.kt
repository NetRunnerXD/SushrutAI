package ai.sushrut.app.overlay

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.LiveTalk
import ai.sushrut.app.R
import ai.sushrut.app.voice.LiveCards
import ai.sushrut.app.voice.LiveFacts
import ai.sushrut.app.voice.LiveOptions
import ai.sushrut.app.voice.VoiceController
import ai.sushrut.app.voice.VoiceUi
import ai.sushrut.app.voice.micSource
import ai.sushrut.clinical.DiagnoseDepth
import ai.sushrut.clinical.RedFlags
import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiFailure
import ai.sushrut.conversation.ChatTurn
import ai.sushrut.conversation.ConsultationEngine
import ai.sushrut.conversation.ConsultationPhase
import ai.sushrut.conversation.EmergencyCard
import ai.sushrut.conversation.EngineState
import ai.sushrut.conversation.Languages
import ai.sushrut.conversation.LiveTriage
import ai.sushrut.conversation.ModelAnswer
import ai.sushrut.conversation.Persona
import ai.sushrut.conversation.Prompts
import ai.sushrut.conversation.TurnCards
import ai.sushrut.conversation.TurnInput
import ai.sushrut.data.AppSettings
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import ai.sushrut.designsystem.OrbState
import ai.sushrut.voice.VoiceState
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

data class OverlaySessionUi(
    val consultationId: String? = null,
    val lastQuestion: String? = null,
    val lastReply: String? = null,
    val draft: String? = null,
    val emergency: EmergencyCard? = null,
    val busy: Boolean = false,
    val micPermissionNeeded: Boolean = false,
    val turns: List<ChatTurn> = emptyList(),
)

/**
 * Runs quick text questions and live/step-by-step voice consultations inside the floating overlay,
 * reusing the exact same [ConsultationEngine], [AiRouter], [ConsultationRepository], and [VoiceController]
 * as [ai.sushrut.app.ui.consultation.ConsultationViewModel].
 *
 * Every exchange is persisted to [ConsultationRepository], so tapping "Open Sushrut AI" deep-links
 * directly into the live consultation with full history preserved.
 */
internal class OverlaySessionController(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val repo: ConsultationRepository,
    private val profiles: ProfileRepository,
    private val settingsRepo: SettingsRepository,
    private val ai: AiRouter,
    private val onPromoteMicrophoneFgs: () -> Unit,
) {
    private val _ui = MutableStateFlow(OverlaySessionUi())
    val ui: StateFlow<OverlaySessionUi> = _ui.asStateFlow()

    val settings: StateFlow<AppSettings> = settingsRepo.settings.stateIn(
        scope, SharingStarted.Eagerly, AppSettings()
    )

    private var engineState = EngineState()
    private var sendJob: Job? = null

    val voice = VoiceController(
        context = appContext,
        scope = scope,
        ai = ai,
        mic = { micSource(appContext) },
        ask = { text, waitMs -> runTurn(text, waitMs) },
        settings = {
            val s = settingsRepo.settings.first()
            Triple(s.language, s.speechRate, s.elderlyMode)
        },
        liveModel = { settingsRepo.settings.first().liveModel },
        liveFallbackNote = { why -> localized(settings.value.language).getString(R.string.voice_live_fallback, why) },
        liveNative = {
            val s = settingsRepo.settings.first()
            LiveOptions(s.voiceMode == "native", s.voiceName, true, s.responseStyle)
        },
        recordLive = { user, spoken, cards, id -> recordLiveTurn(user, spoken, cards, id) },
        liveFacts = { said -> liveFacts(said) },
        emergencyFor = { text, lang ->
            RedFlags.check(text, lang, null).takeIf { it.triggered }?.messages?.joinToString(" ")?.ifBlank { null }
        },
        unavailable = { detail -> localized(settings.value.language).getString(R.string.voice_unavailable, detail) },
        contextSummary = {
            _ui.value.turns.takeLast(4).joinToString("\n") { t ->
                val who = if (t.role == "user") "Patient" else "Sushrut AI"
                "$who: ${t.text.take(240)}"
            }
        },
    )

    val voiceUi: StateFlow<VoiceUi> = voice.ui
    val voiceAmplitude: () -> Float = { voice.meter.level }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Toggle live voice conversation from the overlay mini panel. */
    fun toggleVoice() {
        val active = voice.ui.value.state !in setOf(VoiceState.IDLE, VoiceState.ERROR)
        if (active) {
            voice.stop()
            return
        }
        if (!hasMicPermission()) {
            _ui.update { it.copy(micPermissionNeeded = true) }
            return
        }
        _ui.update { it.copy(micPermissionNeeded = false) }
        onPromoteMicrophoneFgs()
        voice.start()
    }

    fun dismissMicNotice() {
        _ui.update { it.copy(micPermissionNeeded = false) }
    }

    /** Submit a quick typed question from the overlay mini panel. */
    fun send(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || _ui.value.busy) return
        if (voice.ui.value.state !in setOf(VoiceState.IDLE, VoiceState.ERROR)) {
            voice.stop()
        }
        sendJob?.cancel()
        sendJob = scope.launch { runTurn(trimmed) }
    }

    suspend fun runTurn(raw: String, aiWaitMs: Long = 45_000L): ChatTurn? {
        val text = raw.trim()
        if (text.isEmpty() || _ui.value.busy) return null
        val s = settingsRepo.settings.first()
        val lang = Languages.forTurn(text, s.language, locked = true)
        val userTurn = ChatTurn(UUID.randomUUID().toString(), "user", text, System.currentTimeMillis())
        val replyId = UUID.randomUUID().toString()
        val cur = _ui.value
        _ui.update {
            it.copy(
                lastQuestion = text,
                draft = null,
                busy = true,
                micPermissionNeeded = false,
                turns = it.turns + userTurn,
            )
        }
        val id = cur.consultationId ?: repo.start(lang, "device").also { nid ->
            _ui.update { it.copy(consultationId = nid) }
        }
        val profile = profiles.current()
        val prepared = try {
            withContext(Dispatchers.Default) {
                ConsultationEngine.prepare(
                    TurnInput(text, lang, cur.turns, engineState, profile.facts(), depth = DiagnoseDepth.of(s.diagnoseDepth))
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val fallback = localized(lang).getString(R.string.engine_failed)
            val a = ChatTurn(replyId, "assistant", fallback, System.currentTimeMillis())
            _ui.update { it.copy(lastReply = fallback, draft = null, busy = false, turns = it.turns + a) }
            return a
        }

        var model: ModelAnswer? = null
        var note: String? = null
        if (prepared.wantsAi) {
            when (val route = ai.route()) {
                is AiRouter.Route.None -> note = failureNote(route.reason, route.detail, lang)
                is AiRouter.Route.Use -> {
                    val result = withTimeoutOrNull(aiWaitMs) {
                        var last: AiEvent? = null
                        var streamed = ""
                        route.provider.answer(prepared.aiRequest(s.responseStyle)).map { ev ->
                            if (ev is AiEvent.Draft) {
                                streamed = if (ev.text.startsWith(streamed)) ev.text else streamed + ev.text
                                AiEvent.Draft(Prompts.guard(streamed).first)
                            } else ev
                        }.flowOn(Dispatchers.Default).collect { ev ->
                            if (ev is AiEvent.Draft) _ui.update { it.copy(draft = ev.text) }
                            else last = ev
                        }
                        last
                    }
                    when (val ev = result) {
                        is AiEvent.Answer -> model = ev.answer
                        is AiEvent.Failed -> note = failureNote(ev.reason, ev.detail, lang)
                        else -> note = failureNote(AiFailure.OFFLINE, "no answer in ${aiWaitMs / 1000} s", lang)
                    }
                }
            }
        }

        val out = withContext(Dispatchers.Default) {
            ConsultationEngine.compose(prepared, model, note, concise = true)
        }
        val u = userTurn.copy(classification = out.patientClassification)
        val replyText = Persona.plain(out.reply)
        val a = ChatTurn(replyId, "assistant", replyText, System.currentTimeMillis(), out.cards, out.assistantClassification)
        engineState = out.state
        runCatching {
            repo.appendTurn(id, u)
            repo.appendTurn(id, a)
            repo.saveState(id, out.state, out.emergency)
            profiles.offer(out.suggestions, id)
            val allTurns = _ui.value.turns.dropLast(1) + u + a
            val summary = ConsultationEngine.summarize(allTurns, lang)
            repo.updateSummary(id, summary)
            if (prepared.closerTurn) repo.finish(id, summary)
        }
        _ui.update {
            it.copy(
                lastReply = replyText,
                draft = null,
                emergency = out.cards.emergency,
                busy = false,
                turns = it.turns.dropLast(1) + u + a,
            )
        }
        return a
    }

    private suspend fun liveFacts(said: String): LiveFacts = withContext(Dispatchers.Default) {
        val s = settingsRepo.settings.first()
        val lang = Languages.forTurn(said, s.language, locked = true)
        val p = ConsultationEngine.prepare(
            TurnInput(said, lang, _ui.value.turns, engineState, profiles.current().facts(), depth = DiagnoseDepth.of(s.diagnoseDepth))
        )
        if (p.smallTalk) {
            val name = Languages.name(lang)
            val text = if (p.closerTurn) {
                "CLOSING — the person is ending the conversation. Say only a short, warm goodbye in $name, like: \"${Persona.closingReply(lang)}\" Ask NO question."
            } else {
                "GREETING — the person greeted you or asked who you are. Wait for them to describe the problem."
            }
            return@withContext LiveFacts(text, null, "", closing = p.closerTurn)
        }
        val live = LiveTriage.turn(p, _ui.value.turns.lastOrNull { it.role == "assistant" && it.cards != null }?.cards, s.responseStyle)
        val req = p.aiRequest(s.responseStyle)
        val facts = req.facts.copy(nextQuestion = live.question)
        val toolText = buildString {
            append(Prompts.context(req.profile, facts))
            appendLine("Speak in ${Languages.name(lang)}.")
            appendLine(Prompts.style(s.responseStyle))
        }
        LiveFacts(toolText, live.question, "", closing = false, allowCards = facts.allowDiagnosisAndCards)
    }

    private suspend fun recordLiveTurn(userText: String, spoken: String, cards: LiveCards, exchangeId: String) {
        val s = settingsRepo.settings.first()
        val lang = Languages.forTurn(userText, s.language, locked = true)
        val cur = _ui.value
        val id = cur.consultationId ?: repo.start(lang, "device").also { nid ->
            _ui.update { it.copy(consultationId = nid) }
        }
        val userTurn = ChatTurn("$exchangeId:u", "user", userText, System.currentTimeMillis())
        val replyText = Persona.spoken(spoken).ifBlank { spoken }
        val assistantTurn = ChatTurn("$exchangeId:a", "assistant", replyText, System.currentTimeMillis())
        runCatching {
            repo.appendTurn(id, userTurn)
            repo.appendTurn(id, assistantTurn)
            val allTurns = cur.turns + userTurn + assistantTurn
            val summary = ConsultationEngine.summarize(allTurns, lang)
            repo.updateSummary(id, summary)
            if (Persona.isCloser(userText)) repo.finish(id, summary)
        }
        _ui.update {
            it.copy(
                lastQuestion = userText,
                lastReply = replyText,
                draft = null,
                turns = it.turns + userTurn + assistantTurn,
            )
        }
    }

    private fun localized(lang: String) = appContext.createConfigurationContext(
        Configuration(appContext.resources.configuration).apply { setLocale(Locale.forLanguageTag(lang)) }
    ).resources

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

    fun release() {
        sendJob?.cancel()
        voice.release()
    }
}

internal fun overlayOrbState(voiceState: VoiceState, busy: Boolean): OrbState = when (voiceState) {
    VoiceState.LISTENING, VoiceState.SPEECH_DETECTED -> OrbState.LISTENING
    VoiceState.TRANSCRIBING, VoiceState.UNDERSTANDING -> OrbState.THINKING
    VoiceState.SPEAKING -> OrbState.SPEAKING
    VoiceState.INTERRUPTED -> OrbState.INTERRUPTED
    VoiceState.ERROR -> OrbState.ERROR
    VoiceState.IDLE, VoiceState.PAUSED -> if (busy) OrbState.THINKING else OrbState.IDLE
}
