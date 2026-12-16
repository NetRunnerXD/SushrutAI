package ai.sushrut.app.ui.consultation

import ai.sushrut.clinical.DiagnoseDepth
import ai.sushrut.ai.LiveTalk
import ai.sushrut.conversation.Persona
import ai.sushrut.conversation.Understanding
import ai.sushrut.clinical.SymptomExtractor
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.app.voice.LiveCards
import ai.sushrut.app.voice.LiveFacts
import ai.sushrut.conversation.LiveTriage
import ai.sushrut.app.voice.LiveOptions
import ai.sushrut.conversation.Languages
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
import ai.sushrut.conversation.ConsultationPhase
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject

data class ConsultationUi(
    val loading: Boolean = true,
    val consultationId: String? = null,
    val turns: List<ChatTurn> = emptyList(),
    val busy: Boolean = false,
    val summary: ConsultationSummary? = null,
    /** The summary shown under the turn that concluded the consultation (the chat stays open for questions). */
    val conclusion: ConsultationSummary? = null,
    val language: String = "en",
    /** The AI's reply written so far while it streams (replaced by the checked answer). */
    val draft: String? = null,
    /** Hold every reply in [language] (otherwise each message is answered in the language it was written in). */
    val locked: Boolean = true,
    val style: String = "direct",
    val elderly: Boolean = false,
    val voiceName: String = "Aoede",
    /** The id the reply being written will have (its cards keep their place when the checked answer lands). */
    val draftId: String? = null,
    /** Cards known before the reply is finished: the device's at once, then each AI list as it completes. */
    val draftCards: TurnCards? = null,
    /** Live voice: the device's cards for what is being said right now (before the exchange is saved). */
    val livePreview: TurnCards? = null,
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
    /** The question budget chosen in Settings → Diagnose. */
    private fun depth() = DiagnoseDepth.of(settings.value.diagnoseDepth)

    init {
        viewModelScope.launch {
            val s = settingsRepo.settings.first()
            // The language chosen in Settings is the conversation's language; replies always stay in it
            val lang = s.language
            val rec = existingId?.let { repo.load(it) }
            val base = ConsultationUi(loading = false, language = lang, locked = true, style = s.responseStyle,
                elderly = s.elderlyMode, voiceName = s.voiceName)
            if (rec != null) {
                engineState = rec.state
                _ui.value = base.copy(consultationId = rec.item.id, turns = rec.turns,
                    summary = rec.item.summary.takeIf { rec.item.endedAt != null }, language = rec.language)
            } else _ui.value = base
        }
    }

    /** Voice consultation. Server: turn by turn. Firebase: Gemini Live, speaking only what [runTurn] returns. */
    val voice = VoiceController(
        context = appContext, scope = viewModelScope, ai = ai, mic = { micSource(appContext) },
        ask = { text, aiWaitMs -> runTurn(text, aiWaitMs) },
        settings = { settingsRepo.settings.first().let { s -> Triple(_ui.value.language, s.speechRate, _ui.value.elderly) } },
        liveModel = { settingsRepo.settings.first().liveModel },
        liveFallbackNote = { why -> localized(_ui.value.language).getString(R.string.voice_live_fallback, why) },
        liveNative = { settingsRepo.settings.first().let { s -> LiveOptions(s.voiceMode == "native", _ui.value.voiceName, _ui.value.locked, _ui.value.style) } },
        recordLive = { user, spoken, cards, id -> recordLiveTurn(user, spoken, cards, id) },
        liveFacts = { said -> liveFacts(said) },
        emergencyFor = { text, lang ->
            RedFlags.check(text, lang, null).takeIf { it.triggered }?.messages?.joinToString(" ")?.ifBlank { null }
        },
        unavailable = { detail -> localized(_ui.value.language).getString(R.string.voice_unavailable, detail) },
        contextSummary = {
            _ui.value.turns.takeLast(6).joinToString("\n") { t ->
                val who = if (t.role == "user") "Patient" else "Sushrut AI"
                "$who: ${t.text.take(300)}"
            }
        },
    )

    init {
        // Connection drops and recoveries go to the debug log, so a cut answer can be traced to the network
        viewModelScope.launch {
            var was = false
            voice.ui.collect { v ->
                if (v.reconnecting != was) {
                    was = v.reconnecting
                    _ui.value.consultationId?.let { repo.note(it, "network", if (was) "reconnecting" else "reconnected") }
                }
            }
        }
    }

    override fun onCleared() { voice.release() }

    private var sendJob: kotlinx.coroutines.Job? = null
    fun send(raw: String) { sendJob = viewModelScope.launch { runTurn(raw) } }

    /** Stop the answer being written (the question stays; nothing is saved for the unfinished answer). */
    fun stopAnswer() {
        sendJob?.cancel(); sendJob = null
        _ui.update { it.copy(busy = false, draft = null, draftCards = null, draftId = null) }
    }

    // ---- chat settings: change this consultation now and are remembered for the next one
    private val settingsStore = settingsRepo

    fun setLanguage(code: String) {
        if (code !in Languages.SUPPORTED || code == _ui.value.language) return
        _ui.update { it.copy(language = code) }
        viewModelScope.launch { settingsStore.update { it.copy(speechLanguage = code) } }
        restartVoice()
    }
    fun setLocked(on: Boolean) {
        _ui.update { it.copy(locked = on) }
        viewModelScope.launch { settingsStore.update { it.copy(languageLock = on) } }
        restartVoice()
    }
    fun setStyle(style: String) {
        _ui.update { it.copy(style = style) }
        viewModelScope.launch { settingsStore.update { it.copy(responseStyle = style) } }
        restartVoice()
    }
    fun setElderly(on: Boolean) {
        _ui.update { it.copy(elderly = on) }
        viewModelScope.launch { settingsStore.update { it.copy(elderlyMode = on, speechRate = if (on) 0.9f else it.speechRate) } }
        restartVoice()
    }
    fun setVoice(name: String) {
        _ui.update { it.copy(voiceName = name) }
        viewModelScope.launch { settingsStore.update { it.copy(voiceName = name) } }
        restartVoice()
    }

    /** A Live session is set up once; a changed language, lock, style or voice applies by reconnecting. */
    private fun restartVoice() {
        if (!voice.active) return
        viewModelScope.launch { voice.stop(); kotlinx.coroutines.delay(300); voice.start() }
    }

    /** The turn's language: the locked one, or (unlocked) the language this message is in, which becomes the chat's. */
    private fun turnLanguage(text: String): String {
        val cur = _ui.value
        val lang = Languages.forTurn(text, cur.language, cur.locked)
        if (lang != cur.language) _ui.update { it.copy(language = lang) }
        return lang
    }

    /** One turn; returns the assistant's turn, or null when it wasn't sent (empty, busy, still loading). */
    /**
     * One turn; returns the assistant's turn, or null when it wasn't sent (empty, busy, still loading).
     * [aiWaitMs]: how long the AI engine may take before the phone answers on its own (Gemini Live passes a
     * short wait, because the live voice is waiting on this reply).
     */
    suspend fun runTurn(raw: String, aiWaitMs: Long = 90_000): ChatTurn? {
        val text = raw.trim()
        if (text.isEmpty() || _ui.value.busy || _ui.value.loading) return null
        turnLanguage(text)
        val cur = _ui.value
        val userTurn = ChatTurn(UUID.randomUUID().toString(), "user", text, System.currentTimeMillis())
        val replyId = UUID.randomUUID().toString()
        _ui.update { it.copy(turns = it.turns + userTurn, busy = true, summary = null, conclusion = null, draftId = replyId, draftCards = null) }
        run {
            // A consultation row is created with the first message, so History never fills with empty visits
            val id = cur.consultationId ?: repo.start(cur.language, "device").also { nid -> _ui.update { it.copy(consultationId = nid) } }
            val profile = profiles.current()
            // Guided: the text model restates the words in plain clinical English first; the engine reads that, while
            // the chat keeps showing what the person actually said
            val guided = settings.value.voiceMode == "guided"
            val engineText = if (guided) understand(id, text, cur.turns) else text
            engineTexts[userTurn.id] = engineText
            val engineTurns = engineView(cur.turns)
            val prepared = try {
                withContext(Dispatchers.Default) {
                    ConsultationEngine.prepare(TurnInput(engineText, cur.language, engineTurns, engineState, profile.facts(), depth = depth()))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return engineFailed(id, userTurn, text, cur.language, profile.ageYears, e)
            }
            var model: ModelAnswer? = null
            var note: String? = null
            // The device's cards show at once (emergency, what you told us, doctor, tests, plan); the reply follows
            val previousCards = cur.turns.lastOrNull { it.role == "assistant" && it.cards != null }?.cards
            val early = withContext(Dispatchers.Default) { runCatching { ConsultationEngine.early(prepared, previousCards) }.getOrNull() }
            _ui.update { it.copy(draftCards = early) }
            if (prepared.wantsAi) {
                when (val route = ai.route()) {
                    is AiRouter.Route.None -> note = failureNote(route.reason, route.detail, cur.language)
                    is AiRouter.Route.Use -> {
                        val result = withTimeoutOrNull(aiWaitMs) {
                            var last: AiEvent? = null
                            var raw = ""
                            // Streaming, JSON parsing and the guard run off the main thread; only the UI update lands on it
                            route.provider.answer(prepared.aiRequest(cur.style)).map { ev ->
                                if (ev is AiEvent.Draft) {
                                    // Gemini sends the text so far; a server may send pieces — both become the text so far
                                    raw = if (ev.text.startsWith(raw)) ev.text else raw + ev.text
                                    AiEvent.Draft(Prompts.guard(raw).first)
                                } else ev
                            }.flowOn(Dispatchers.Default).collect { ev ->
                                when (ev) {
                                    is AiEvent.Draft -> _ui.update { it.copy(draft = ev.text) }
                                    is AiEvent.Partial -> _ui.update { u ->
                                        val base = u.draftCards ?: TurnCards()
                                        u.copy(draftCards = base.copy(
                                            conditions = ev.conditions?.map { c -> ConditionDto(c.name, c.nameEn, c.likelihood, "new", "active", c.supporting) } ?: base.conditions,
                                            selfCare = ev.selfCare?.take(6) ?: base.selfCare,
                                            watchFor = ev.watchFor?.take(5) ?: base.watchFor))
                                    }
                                    else -> last = ev
                                }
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
                withContext(Dispatchers.Default) { ConsultationEngine.compose(prepared, model, note, concise = true) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return engineFailed(id, userTurn, text, cur.language, profile.ageYears, e)
            }
            val u = userTurn.copy(classification = out.patientClassification)
            // Guided: the voice reads this exactly, so it is plain, filler-free and ends with the engine's own question
            val replyText = if (guided) Persona.guided(out.reply, out.cards.question?.text).ifBlank { out.reply } else Persona.plain(out.reply)
            val a = ChatTurn(replyId, "assistant", replyText, System.currentTimeMillis(), out.cards, out.assistantClassification)
            val concluded = concludedNow(engineState, out.state)
            engineState = out.state
            repo.appendTurn(id, u)
            repo.appendTurn(id, a)
            repo.saveState(id, out.state, out.emergency)
            profiles.offer(out.suggestions, id)
            val turns = _ui.value.turns.dropLast(1) + u + a
            val summary = ConsultationEngine.summarize(engineView(turns), cur.language)
            repo.updateSummary(id, summary)
            if (prepared.closerTurn) repo.finish(id, summary)
            _ui.update { it.copy(turns = turns, busy = false, draft = null, draftCards = null, draftId = null,
                summary = if (prepared.closerTurn) summary else it.summary, conclusion = if (concluded) summary else null) }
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
        _ui.update { it.copy(turns = it.turns + a, busy = false, draft = null, draftCards = null, draftId = null) }
        return a
    }

    /**
     * Native Live: Gemini answered by voice. Save the exchange exactly as spoken, with the phone's own cards
     * (symptoms, doctor, tests, red flags) worked out from what the person said.
     */
    /**
     * The facts tool's answer for Gemini Live: what the phone's checked rules decided for this turn — the same facts
     * the text model gets — so a spoken answer has the text mode's structure (explanation, the doctor and tests
     * exactly as decided, the one next question) and style. Nothing is saved here; the turn is saved when it ends.
     */
    private suspend fun liveFacts(said: String): LiveFacts = withContext(Dispatchers.Default) {
        val cur = _ui.value
        val lang = Languages.forTurn(said, cur.language, cur.locked)
        val p = ConsultationEngine.prepare(TurnInput(said, lang, cur.turns, engineState, profiles.current().facts(), depth = depth()))
        // A greeting or a "thank you": no cards, no next question
        if (p.smallTalk) {
            val name = Languages.name(lang)
            val text = if (p.closerTurn) "CLOSING — the person is ending the conversation. Say only a short, warm goodbye in $name, like: " +
                "\"${Persona.closingReply(lang)}\" Ask NO question, give no new advice, and do not call ${LiveTalk.CARDS_TOOL}."
            else "GREETING — the person only greeted you or asked who you are. The app is playing its own recorded greeting " +
                "right now (\"${Persona.greetingReply(lang)}\"). Say nothing this turn, ask nothing, and do not call ${LiveTalk.CARDS_TOOL}; " +
                "wait for the person to describe the problem."
            return@withContext LiveFacts(text, null, "", closing = p.closerTurn)
        }
        // The phone's decisions for these words: the cards appear mid-conversation, before the exchange is saved, and
        // the one next question comes from the same interview as typed chat
        val live = LiveTriage.turn(p, cur.turns.lastOrNull { it.cards != null }?.cards, cur.style)
        _ui.update { it.copy(livePreview = live.cards) }
        val text = buildString {
            val req = p.aiRequest(cur.style)
            val facts = req.facts.copy(nextQuestion = live.question)
            append(Prompts.context(req.profile, facts))
            if (!req.symptomatic) appendLine("This is a general health question or conversation: answer it directly and ask nothing about symptoms.")
            appendLine("Speak in ${Languages.name(lang)}.")
            appendLine(Prompts.style(cur.style))
            val inAdaptiveWindow = facts.phase == ConsultationPhase.QUESTIONING &&
                (facts.questionsAsked + 1) >= facts.minQuestions && !facts.allowDiagnosisAndCards
            if (facts.allowDiagnosisAndCards) {
                appendLine("NOW: 1) call ${LiveTalk.CARDS_TOOL} with the possible conditions, self-care steps, prohibited foods (prohibited_food) and warning signs you will mention.")
                val tell = !facts.routingAlreadySaid
                appendLine("2) Then speak your conclusion" +
                    (if (tell) facts.doctor?.let { ", say the doctor exactly as given ($it)" } ?: "" else "") +
                    (if (tell && facts.tests.isNotEmpty()) " and the tests exactly as given" else "") +
                    " and foods to avoid.")
                appendLine("3) Do NOT ask any follow-up questions.")
            } else if (inAdaptiveWindow) {
                appendLine("NOW: You are at question ${facts.questionsAsked + 1} of at most ${facts.maxQuestions - 1}.")
                appendLine("- If you have enough clarity to conclude: call ${LiveTalk.CARDS_TOOL} (with possible_conditions, self_care, prohibited_food, watch_for), speak the conclusion (specialist, tests, foods to avoid), and ask NO questions.")
                // The app's doctor and tests: without them the voice picked its own specialist and the card disagreed
                facts.doctor?.let { appendLine("  When you conclude, the doctor to name is exactly: $it${facts.timing?.let { t -> " ($t)" } ?: ""} — never a different specialist.") }
                if (facts.tests.isNotEmpty()) appendLine("  Tests to name exactly: ${facts.tests.joinToString()}.")
                appendLine("- Otherwise: do NOT call ${LiveTalk.CARDS_TOOL} and do NOT mention diseases/doctors/tests yet; ask ONE focused symptom question.")
            } else if (facts.phase == ConsultationPhase.QUESTIONING) {
                appendLine("NOW: 1) Do NOT call ${LiveTalk.CARDS_TOOL} yet. Do NOT mention possible diseases, doctors, tests, or prohibited foods.")
                val q = live.question
                if (q != null) appendLine("2) If their answer showed something specific, say what it means in one short sentence (never a filler like 'that helps' or 'that's important to know'); otherwise just ask. End by asking this question aloud, in natural words: \"$q\"")
                else appendLine("2) Ask one short clarifying symptom question.")
            } else {
                appendLine("NOW: Answer the person's question directly in plain words without asking any follow-up questions, and do NOT call ${LiveTalk.CARDS_TOOL}.")
            }
            appendLine("STRICT: NEVER say 'this is not a diagnosis', 'this isn't a diagnosis', 'this is not medical advice', or 'I cannot diagnose'.")
        }
        val reqFacts = p.aiRequest(cur.style).facts
        val canAllowCards = reqFacts.allowDiagnosisAndCards ||
            (reqFacts.phase == ConsultationPhase.QUESTIONING && (reqFacts.questionsAsked + 1) >= reqFacts.minQuestions)
        LiveFacts(text, live.question, live.note, allowCards = canAllowCards)
    }

    private suspend fun recordLiveTurn(userText: String, spoken: String, cards: LiveCards = LiveCards(), exchangeId: String? = null) {
        turnLanguage(userText)
        val cur = _ui.value
        val id = cur.consultationId ?: repo.start(cur.language, "live").also { nid -> _ui.update { it.copy(consultationId = nid) } }
        // The live captions' ids, so the exchange on screen becomes the saved turns in place (no flicker, no re-reveal)
        val userTurn = ChatTurn(exchangeId?.let { liveUserId(it) } ?: UUID.randomUUID().toString(), "user", userText, System.currentTimeMillis())
        val out = runCatching {
            withContext(Dispatchers.Default) {
                val p = ConsultationEngine.prepare(TurnInput(userText, cur.language, cur.turns, engineState, profiles.current().facts(), depth = depth()))
                // The same cards as text mode: the phone's (symptoms, doctor, tests, question) plus what Live explained
                val endedWithQuestion = spoken.trim().let { it.endsWith('?') || it.endsWith('？') }
                ConsultationEngine.compose(p, ModelAnswer(
                    reply = spoken,
                    conditions = cards.conditions.map { ConditionDto(it) },
                    selfCare = cards.selfCare,
                    watchFor = cards.watchFor,
                    provider = "live",
                    prohibitedFood = cards.prohibitedFood,
                    specialist = cards.specialist,
                    readyToConclude = !endedWithQuestion &&
                        (cards.conditions.isNotEmpty() || cards.prohibitedFood.isNotEmpty() || cards.selfCare.isNotEmpty()),
                ), concise = true)
            }
        }.getOrNull()
        val u = userTurn.copy(classification = out?.patientClassification)
        // The words saved are the words the person heard (the captions turn into this text in place): the engine's
        // re-composed reply could swap the spoken question for another and made the caption change or vanish
        val replyText = Persona.spoken(spoken).ifBlank { out?.reply ?: spoken }
        val a = ChatTurn(exchangeId?.let { liveReplyId(it) } ?: UUID.randomUUID().toString(), "assistant", replyText, System.currentTimeMillis(),
            out?.cards?.copy(answeredBy = "live"), out?.assistantClassification)
        val concluded = out != null && concludedNow(engineState, out.state)
        out?.let { engineState = it.state }
        repo.appendTurn(id, u); repo.appendTurn(id, a)
        out?.let { repo.saveState(id, it.state, it.emergency); profiles.offer(it.suggestions, id) }
        val turns = _ui.value.turns + u + a
        val summary = ConsultationEngine.summarize(turns, cur.language)
        repo.updateSummary(id, summary)
        // "Okay, thank you", "bye": the person is ending it, so the summary shows (whatever the classifier called it)
        val isCloser = Persona.isCloser(userText) && out?.emergency != true
        if (isCloser) repo.finish(id, summary)
        _ui.update { it.copy(turns = turns, livePreview = null, summary = if (isCloser) summary else it.summary,
            conclusion = if (concluded && !isCloser) summary else null) }
    }

    /** Guided mode: what the engine read for each of the person's turns (the restatement), by turn id. */
    private val engineTexts = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The turns as the engine sees them: the person's turns replaced by their restatement where there is one. */
    private fun engineView(turns: List<ChatTurn>) = turns.map { t -> engineTexts[t.id]?.let { t.copy(text = it) } ?: t }

    /**
     * Guided step 1: the text model restates the person's words (see [Understanding]). Anything slow, failed or
     * suspicious falls back to the words as said, so a turn never waits more than a few seconds or breaks on it.
     */
    private suspend fun understand(consultationId: String, text: String, history: List<ChatTurn>): String {
        val route = ai.route() as? AiRouter.Route.Use ?: return text
        val lastQ = history.lastOrNull { it.role == "assistant" }?.cards?.question?.text
        val raw = withTimeoutOrNull(UNDERSTAND_WAIT_MS) {
            runCatching { route.provider.understand(Understanding.prompt(text, lastQ)) }.getOrNull()
        }
        val r = withContext(Dispatchers.Default) { Understanding.parse(raw, text, lastQ,
            reported = engineView(history).filter { it.role == "user" }.flatMap { t -> SymptomExtractor.extract(t.text, java.time.LocalDateTime.now()).symptoms.map { it.name } }.toSet()) }
        val why = when {
            r != null -> null
            raw != null -> "failed the check: ${raw.take(160)}"
            route.provider.lastUnderstandError != null -> "error: ${route.provider.lastUnderstandError}"
            else -> "no answer in ${UNDERSTAND_WAIT_MS / 1000} s"
        }
        repo.note(consultationId, "understood", r?.restated ?: "(kept as said, $why)")
        return r?.let { res -> res.age?.takeIf { !Regex("(?i)\\bage\\b").containsMatchIn(res.restated) }?.let { "${res.restated} Age $it years old." } ?: res.restated } ?: text
    }

    /** True on the turn the consultation reached its conclusion (the doctor, tests and care were given). */
    private fun concludedNow(before: EngineState, after: EngineState) =
        before.phase != ConsultationPhase.CONCLUDED && before.phase != ConsultationPhase.POST_CONCLUSION &&
            after.phase == ConsultationPhase.CONCLUDED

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

/** The saved turns of a live exchange reuse its caption ids, so the stream keeps the same items. */
internal fun liveUserId(exchange: String) = "$exchange:u"
internal fun liveReplyId(exchange: String) = "$exchange:a"

/** How long guided mode waits for the restatement before using the person's own words. */
private const val UNDERSTAND_WAIT_MS = 6_000L
