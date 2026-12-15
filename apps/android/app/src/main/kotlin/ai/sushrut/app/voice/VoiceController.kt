package ai.sushrut.app.voice

import ai.sushrut.clinical.QuestionLoop
import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.LiveTalk
import ai.sushrut.ai.LiveTalkConfig
import ai.sushrut.ai.LiveTalkEvent
import ai.sushrut.ai.LiveTalkSession
import ai.sushrut.conversation.ChatTurn
import ai.sushrut.conversation.LiveTriage
import ai.sushrut.conversation.Persona
import ai.sushrut.voice.FRAME_MS
import ai.sushrut.voice.ConversationAudio
import ai.sushrut.voice.LiveAudioGate
import ai.sushrut.voice.DeviceSpeaker
import ai.sushrut.voice.Focus
import ai.sushrut.voice.IntroOnce
import ai.sushrut.voice.MicBacklog
import ai.sushrut.voice.MicSource
import ai.sushrut.voice.Pcm
import ai.sushrut.voice.PcmStreamPlayer
import ai.sushrut.voice.Synthesizer
import ai.sushrut.voice.Transcriber
import ai.sushrut.voice.Vad
import ai.sushrut.voice.VadConfig
import ai.sushrut.voice.VadEvent
import ai.sushrut.voice.VoiceEvent
import ai.sushrut.voice.VoiceMachine
import ai.sushrut.voice.VoiceState
import ai.sushrut.voice.WavPlayer
import ai.sushrut.voice.speakable
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How Gemini Live runs: answering itself or via the checked tool, the voice, the language lock and answer style. */
/** What Live handed over through the cards tool for the turn it is speaking. */
data class LiveCards(
    val conditions: List<String> = emptyList(),
    val selfCare: List<String> = emptyList(),
    val watchFor: List<String> = emptyList(),
    val prohibitedFood: List<String> = emptyList(),
    val specialist: String? = null,
)

/** The phone's decisions for one live turn: the facts tool's answer, the one next question, the silent context note. */
/** [closing]: the person is ending the conversation ("thank you", "ok bye"): no next question, no context note. */
data class LiveFacts(
    val toolText: String = "",
    val question: String? = null,
    val note: String = "",
    val closing: Boolean = false,
    val allowCards: Boolean = false,
)

private fun LiveCards.toLists() = LiveTriage.Lists(conditions, selfCare, watchFor)
private fun LiveTriage.Lists.toCards(prohibitedFood: List<String> = emptyList()) =
    LiveCards(conditions.take(5), selfCare.take(6), watchFor.take(5), prohibitedFood.take(8))

data class LiveOptions(val native: Boolean = true, val voiceName: String? = null, val lockLanguage: Boolean = true, val style: String = "direct")

data class VoiceUi(
    val state: VoiceState = VoiceState.IDLE,
    val heard: String? = null,          // what was just transcribed
    val message: String? = null,        // why voice stopped / can't start (already localised)
    val noSpeech: Boolean = false,      // the last utterance had no words
    /** Live: the person's words so far this turn, growing as Gemini transcribes them. */
    val liveUser: String = "",
    /** Live: what Gemini is saying, word by word as its speech is transcribed. */
    val liveReply: String = "",
    /** Live: the cards Gemini handed over for the answer it is speaking (shown before the exchange is saved). */
    val liveCards: LiveCards? = null,
    /** True while Gemini Live (not turn-by-turn voice) runs. */
    val live: Boolean = false,
    /** Live: the interview's next question (shown in the question dock while talking). */
    val liveQuestion: String? = null,
    /** Live: this exchange's id; the saved turns reuse it, so the captions turn into the saved turns in place. */
    val liveId: String? = null,
    /** Live: the connection is being renewed. */
    val reconnecting: Boolean = false,
)

/**
 * The audio meter, apart from [VoiceUi]: it changes 15–30 times a second, so only the orb and waveform (which read
 * it in their draw phase) follow it — the conversation around them never recomposes for a level change.
 */
class VoiceMeter {
    @Volatile var level: Float = 0f
        internal set
    private val ring = FloatArray(40)
    private var n = 0
    /** Recent microphone levels, oldest first (a fresh list, read once per frame by the waveform). */
    val levels: List<Float> get() = synchronized(ring) { List(minOf(n, ring.size)) { i -> ring[(n - minOf(n, ring.size) + i) % ring.size] } }
    internal fun push(mic: Float, shown: Float) { synchronized(ring) { ring[n % ring.size] = mic; n++ }; level = shown }
    internal fun reset() { synchronized(ring) { n = 0 }; level = 0f }
    val hasSamples: Boolean get() = n > 0
}

/**
 * A spoken consultation. The server engine is turn by turn: the phone listens (VAD), speech-to-text writes the
 * words, the normal consultation runs, and the reply is read aloud. Firebase is Gemini Live: the mic stays
 * open, and the model may speak only the text the consultation returns. Talking over a reply stops it.
 */
class VoiceController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val ai: AiRouter,
    private val mic: () -> MicSource,
    /** Runs one consultation turn for the transcript and returns the assistant's turn (null: not sent). */
    /** Runs one consultation turn; the Long is how long the AI engine may take before the phone answers alone. */
    private val ask: suspend (String, Long) -> ChatTurn?,
    private val settings: suspend () -> Triple<String, Float, Boolean>,   // language, speaking speed, elderly mode
    private val unavailable: (String) -> String,                          // localised "voice can't start" message
    /** Recent turns, so a Live session can continue a consultation that already has typed messages. */
    private val contextSummary: suspend () -> String = { "" },
    /** The Gemini Live model chosen in Settings. */
    private val liveModel: suspend () -> String = { LiveTalk.MODEL },
    /** Localised "Live voice isn't available (why) — using step-by-step voice". */
    private val liveFallbackNote: (String) -> String = { it },
    /** Native Live on/off (Settings) and the Gemini voice name. */
    private val liveNative: suspend () -> LiveOptions = { LiveOptions() },
    /** Native Live: saves one exchange (what the person said, what Gemini said, the cards it gave) with the phone's cards. */
    private val recordLive: suspend (String, String, LiveCards, String) -> Unit = { _, _, _, _ -> },
    /** Native Live: the phone's checked facts for what the person said (the facts tool's answer; no AI model). */
    private val liveFacts: suspend (String) -> LiveFacts = { LiveFacts() },
    /** The phone's red-flag message for what the person said, or null. */
    private val emergencyFor: (String, String) -> String? = { _, _ -> null },
) {
    private val _ui = MutableStateFlow(VoiceUi())
    val ui: StateFlow<VoiceUi> = _ui.asStateFlow()
    val meter = VoiceMeter()

    private var job: Job? = null
    private var turnJob: Job? = null
    private val player = WavPlayer()
    private val device by lazy { DeviceSpeaker(context) }
    // Only a call (or a permanent loss) pauses; after a call the conversation picks up again by itself
    private val focus by lazy { Focus(context, onLost = { pause() }, onRegained = { if (_ui.value.state == VoiceState.PAUSED) resume() }) }
    private var transcriber: Transcriber? = null
    private var synthesizer: Synthesizer? = null
    @Volatile private var deviceSpeaking = false
    private var lastReply: String? = null
    private var livePlayer: PcmStreamPlayer? = null
    @Volatile private var liveGate: LiveAudioGate? = null
    /** Live audio is played only after a checked tool reply, and dropped again on interrupt. */
    private val acceptLiveAudio = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The spoken introduction while Live connects: once per conversation. */
    private val intro = IntroOnce()
    /** The recorded introduction / greeting (Gemini Live voice, bundled), and its player. */
    private val clips by lazy { IntroClips(context) }
    private val clipPlayer by lazy { ClipPlayer(context) }

    /** A new conversation: the next voice start introduces Sushrut AI again. */
    fun resetIntro() = intro.reset()

    private fun on(e: VoiceEvent) = _ui.update { it.copy(state = VoiceMachine.reduce(it.state, e)) }
    private val speaking: Boolean get() = player.playing || deviceSpeaking || clipPlayer.playing || livePlayer?.playing == true

    val active: Boolean get() = _ui.value.state != VoiceState.IDLE

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            when (val r = ai.speech()) {
                is AiRouter.SpeechRoute.None -> { _ui.value = VoiceUi(message = unavailable(r.detail)); return@launch }
                is AiRouter.SpeechRoute.Live -> {
                    val why = live(r.open) ?: return@launch          // Live ran (and has ended)
                    val fb = r.fallback ?: run { _ui.value = VoiceUi(message = unavailable(why)); return@launch }
                    transcriber = fb.transcriber; synthesizer = fb.synthesizer
                    fallbackNote = liveFallbackNote(why)
                }
                is AiRouter.SpeechRoute.Use -> { transcriber = r.transcriber; synthesizer = r.synthesizer }
            }
            val (_, _, elderly) = settings()
            val vad = Vad(if (elderly) VadConfig.ELDERLY else VadConfig.GENERAL, elderly)
            ConversationAudio.start(context)
            VoiceService.start(context)
            _ui.value = VoiceUi(message = fallbackNote)
            fallbackNote = null
            on(VoiceEvent.Start)
            var tick = 0
            try {
                mic().frames().collect { frame ->
                    if (_ui.value.state == VoiceState.PAUSED) { vad.reset(); return@collect }
                    // The reply counts as "speaking" from the moment it is ready — also while its audio is still being
                    // synthesised — so the patient can interrupt at any point and is never silently ignored.
                    val replying = speaking || _ui.value.state == VoiceState.SPEAKING
                    val ev = vad.process(frame, replying)
                    if (++tick % 3 == 0) {
                        val mic = Pcm.level(vad.lastRms)
                        meter.push(mic, if (player.playing) player.level else mic)
                    }
                    when (ev) {
                        VadEvent.SpeechStarted -> { on(VoiceEvent.SpeechStarted); _ui.update { it.copy(noSpeech = false) } }
                        // Stop the voice and end the rest of that turn (the reply is already saved), so the patient's
                        // words become the next turn
                        VadEvent.BargeIn -> { on(VoiceEvent.BargeIn); stopSpeaking(); turnJob?.cancel() }
                        is VadEvent.Utterance -> if (turnJob?.isActive != true) turnJob = launch { turn(ev.pcm) }
                        null -> {}
                    }
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    on(VoiceEvent.Failed(e.message ?: "microphone")); _ui.update { it.copy(message = unavailable(e.message ?: "microphone")) }
                } else throw e
            } finally {
                stopSpeaking(); ConversationAudio.stop(context); VoiceService.stop(context)
            }
        }
    }

    /**
     * Gemini Live. Microphone audio goes straight to the session. A tool call is the only thing that runs a
     * consultation turn; the model's own medical speech is not played. Playback stops the moment the patient
     * talks over it, or when the model says it was interrupted.
     */
    private var toolJob: Job? = null
    private var lastToolKey = ""
    private var lastToolAt = 0L
    private var lastToolWords: String? = null
    private var liveAudioStarted: java.util.concurrent.atomic.AtomicBoolean? = null
    private var liveFallback: Job? = null

    /** Runs the checked consultation turn for a Live tool call and hands the reply back to the live voice. */
    private fun isEcho(heard: String, said: String?): Boolean {
        if (said.isNullOrBlank()) return false
        fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.length > 2 }.toSet()
        val h = words(heard); val q = words(said)
        return h.size >= 4 && h.count { it in q } >= h.size * 0.85
    }

    private suspend fun liveTurn(session: LiveTalkSession, ev: LiveTalkEvent.ToolCall, key: String, lang: String) {
        // The microphone picked up the app's own question from the speaker: that is not the person's answer
        if (isEcho(ev.question, lastReply)) {
            session.answerTool(ev.id, ev.name, LiveTalk.WAIT_REPLY)
            return
        }
        on(VoiceEvent.UtteranceReady)
        on(VoiceEvent.Transcribed(ev.question))
        _ui.update { it.copy(heard = ev.question, noSpeech = false) }
        // The live voice is waiting on this reply: give the AI engine 20 s, then the phone answers on its own
        val reply = ask(ev.question, LIVE_AI_WAIT_MS)
        val words = reply?.text?.let(::speakable)?.takeIf { it.isNotBlank() }
        if (words == null) {
            session.answerTool(ev.id, ev.name, LiveTalk.WAIT_REPLY)
            if (_ui.value.state == VoiceState.UNDERSTANDING) { on(VoiceEvent.ReplyReady); on(VoiceEvent.PlaybackDone) }
            return
        }
        lastToolKey = key; lastToolAt = android.os.SystemClock.elapsedRealtime(); lastToolWords = words
        on(VoiceEvent.ReplyReady)
        acceptLiveAudio.set(true)
        liveAudioStarted?.set(false)
        lastReply = words
        session.answerTool(ev.id, ev.name, words)
        // If the live model never sends audio, the phone still reads the checked reply.
        liveFallback?.cancel()
        liveFallback = scope.launch {
            delay(2_500)
            if (liveAudioStarted?.get() != true && acceptLiveAudio.get() && _ui.value.state == VoiceState.SPEAKING) {
                deviceSpeaking = true
                try { device.speak(words, lang, settings().second) } finally { deviceSpeaking = false }
                if (_ui.value.state == VoiceState.SPEAKING) on(VoiceEvent.PlaybackDone)
                acceptLiveAudio.set(false)
            }
        }
    }

    private var fallbackNote: String? = null
    private var native = true

    /** Runs a Live conversation. Returns null when it ran, or why it could not start (then turn-by-turn voice is used). */
    private suspend fun live(open: suspend (LiveTalkConfig, CoroutineScope) -> LiveTalkSession): String? = coroutineScope {
        val (lang, rate, elderly) = settings()
        // Connecting takes a few seconds: Sushrut AI introduces itself at once (on-device voice, on the loudspeaker,
        // before the call audio mode starts), and what the person says meanwhile is kept for Live
        val introText = if (intro.claim()) Persona.intro(lang) else null
        val backlog = MicBacklog(8_000)
        val introJob = introText?.let { text ->
            _ui.value = VoiceUi(live = true, state = VoiceState.SPEAKING, liveId = IntroOnce.CAPTION_ID)
            meter.reset()
            launch { speakIntro(text, lang, rate) }
        }
        val earlyMic = introJob?.let { j -> launch { listenWhileConnecting(backlog, elderly) { j.isActive } } }
        val session = try {
            val opts = liveNative()
            val nativeMode = opts.native
            native = nativeMode
            open(LiveTalkConfig(lang, elderly, contextSummary(), liveModel(), nativeMode, opts.voiceName, opts.lockLanguage, opts.style,
                introDone = introText != null), this)
        } catch (e: Exception) {
            earlyMic?.cancel()
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("SushrutVoice", "Gemini Live could not start: ${e.message}", e)
            introJob?.join()
            return@coroutineScope LiveTalk.plainReason(e.message ?: e.javaClass.simpleName)
        }
        // The introduction finishes (or was interrupted) before the call audio mode starts, so it isn't cut or rerouted
        introJob?.join()
        earlyMic?.cancelAndJoin()
        val (_, _, elderlyNow) = settings()
        val vad = Vad(if (elderlyNow) VadConfig.ELDERLY else VadConfig.GENERAL, elderlyNow)
        val player = PcmStreamPlayer(context)
        val heldMic = ArrayDeque<ShortArray>()
        ConversationAudio.start(context)
        VoiceService.start(context)
        // The introduction's caption stays until the person speaks
        _ui.update { cur ->
            if (introText != null && cur.liveId == IntroOnce.CAPTION_ID) VoiceUi(live = true, liveReply = cur.liveReply, liveId = cur.liveId)
            else VoiceUi(live = true)
        }
        meter.reset()
        on(VoiceEvent.Start)
        // What the person said while Live was connecting goes first
        backlog.drain().takeIf { it.isNotEmpty() }?.let { held ->
            android.util.Log.i(AUDIO_TAG, "sending ${held.size * FRAME_MS} ms said while Live connected")
            held.forEach(session::sendMic)
        }
        var tick = 0
        var recentSpoken = ""
        livePlayer = player
        acceptLiveAudio.set(false)
        var spokeAt = 0L
        val audioStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        liveAudioStarted = audioStarted
        toolJob = null; lastToolKey = ""; lastToolWords = null
        var drainJob: kotlinx.coroutines.Job? = null
        var droppedAudio = 0
        // Native mode: Gemini answers by itself; its audio is always welcome and each exchange is saved
        // The gate decides which audio plays, turn after turn; it reopens at every model-turn boundary
        val gate = LiveAudioGate(native, acceptLiveAudio) { android.util.Log.i(AUDIO_TAG, it) }
        liveGate = gate
        android.util.Log.i(AUDIO_TAG, "live session up: native=$native, route=${ConversationAudio.route}, usage=${ConversationAudio.usage}")
        var patientSaid = ""; var aiSaid = ""; var safetySent = false; var cards = LiveCards()
        var nextQuestion: String? = null; var followUpSent = false
        // This exchange: its id, the cards the model handed over (null: none yet), and the phone's facts for the words
        var exchangeId: String? = null; var toolCards: LiveCards? = null
        var factsFor = ""; var facts: LiveFacts? = null; var factsToolAnswered = false; var factsJob: Job? = null
        val cancelledCalls = HashSet<String>()
        // Silent context waits for the model to be idle. Client content sent while Gemini is generating interrupts that
        // generation (Live API rule): the round-4 note, sent ~650 ms after the person paused, cut every answer off before
        // its first audio, and the 'Interrupted' that followed closed the audio gate, so the re-generated answer arrived
        // with captions but was dropped unheard. Notes now go out only after TurnComplete (or on a fresh socket).
        var pendingNote: String? = null
        // A plain "hello" / "who are you": the recorded greeting plays instead of the model's own answer, and the
        // model's audio stays muted until the person says something else
        var muteModel = false; var greetingFor: String? = null
        fun flushNote() {
            val n = pendingNote ?: return
            pendingNote = null
            scope.launch { runCatching { session.note(n) }.onFailure { android.util.Log.w("SushrutVoice", "live context note failed", it) } }
            android.util.Log.i(AUDIO_TAG, "context note sent while the model is idle (${n.length} chars)")
        }
        /** Starts the recorded greeting for this exchange when the person only greeted; true while it applies. */
        fun greetingTurn(): Boolean {
            if (!native) return false
            if (muteModel) return true
            if (patientSaid.isBlank() || !Persona.isGreeting(patientSaid) || greetingFor == exchangeId) return false
            val clip = clips.clip(lang) ?: return false
            val res = clips.raw(lang) ?: return false
            greetingFor = exchangeId; muteModel = true
            aiSaid = clip.text; nextQuestion = null; followUpSent = true
            pendingNote = "APP CONTEXT: the app has just greeted the person in your voice: \"${clip.text}\" Do not greet or " +
                "introduce yourself again; wait for them to describe what's bothering them."
            player.stop(); audioStarted.set(false)
            recentSpoken = clip.text.takeLast(500); spokeAt = android.os.SystemClock.elapsedRealtime()
            val id = exchangeId
            android.util.Log.i(AUDIO_TAG, "greeting: playing the recorded reply instead of the model's")
            _ui.update { it.copy(state = VoiceState.SPEAKING, liveReply = "", liveQuestion = null) }
            scope.launch {
                playClip(clip, res, id) { spokeAt = android.os.SystemClock.elapsedRealtime() }
                if (_ui.value.state == VoiceState.SPEAKING || _ui.value.state == VoiceState.INTERRUPTED) _ui.update { it.copy(state = VoiceState.LISTENING) }
            }
            return true
        }
        // Our own text turns (safety message, follow-up) produce an answer that must be heard
        fun sayTurn(text: String) { gate.onOwnTurn(); android.util.Log.i(AUDIO_TAG, "own text turn sent; gate open"); scope.launch { runCatching { session.say(text) }.onFailure { android.util.Log.w("SushrutVoice", "live say failed", it) } } }
        suspend fun factsNow(said: String): LiveFacts {
            val key = said.trim()
            facts?.takeIf { key == factsFor }?.let { return it }
            val f = runCatching { liveFacts(key) }.getOrDefault(LiveFacts())
            factsFor = key; facts = f
            if (f.closing) {
                // A "thank you": no follow-up question, and the question dock goes away
                nextQuestion = null; followUpSent = true; pendingNote = null
                _ui.update { it.copy(liveQuestion = null) }
                return f
            }
            nextQuestion = f.question
            followUpSent = f.question == null
            _ui.update { it.copy(liveQuestion = f.question) }
            return f
        }
        // The phone's own pass over what the person said: the cards and next question appear even when the model
        // doesn't call the facts tool, and the model gets them as silent context for its answer
        fun proactive(said: String, wait: Long) {
            factsJob?.cancel()
            factsJob = scope.launch {
                if (wait > 0) delay(wait)
                if (said.isBlank()) return@launch
                val f = factsNow(said)
                if (!factsToolAnswered && f.note.isNotBlank() && !f.closing) pendingNote = f.note
            }
        }
        val events = scope.launch {
            session.events.collect { ev ->
                when (ev) {
                    is LiveTalkEvent.Heard -> {
                        val echo = native && android.os.SystemClock.elapsedRealtime() - spokeAt <= 2_500 && LiveTalk.isSelfEcho(ev.text, recentSpoken)
                        if (!echo) {
                            // A new turn starts when the person speaks after the last answer was saved
                            val words = joinTranscript(patientSaid, ev.text)
                            // Something more than a greeting: the model answers again (a late "hello" transcript doesn't count)
                            if (muteModel && !Persona.isGreeting(words)) muteModel = false
                            if (patientSaid.isEmpty()) exchangeId = java.util.UUID.randomUUID().toString()
                            _ui.update { it.copy(heard = words.trim(), liveUser = words.trim(), noSpeech = false, liveId = exchangeId,
                                liveReply = if (patientSaid.isEmpty()) "" else it.liveReply,
                                liveCards = if (patientSaid.isEmpty()) null else it.liveCards) }
                            // "Thank you" / "ok bye": nothing more is asked (no follow-up, no context note, no question dock)
                            if (Persona.isCloser(words)) {
                                nextQuestion = null; followUpSent = true; pendingNote = null
                                _ui.update { it.copy(liveQuestion = null) }
                            }
                            // Once the person pauses, the phone works out this turn (cards, next question, context)
                            if (native) proactive(words, 650)
                            if (native) {
                                patientSaid = words
                                gate.onHeard()                       // a new turn: its answer may play
                                // The phone's red-flag rules run on every sentence, whatever Gemini says
                                // Emergency red flags are surfaced via the SOS/Emergency warning card in livePreview without interrupting AI speech.
                            }
                        }
                    }
                    is LiveTalkEvent.Spoken -> if (greetingTurn()) Unit else {
                        recentSpoken = (recentSpoken + " " + ev.text).trim().takeLast(500)
                        spokeAt = android.os.SystemClock.elapsedRealtime()
                        if (native) aiSaid = joinTranscript(aiSaid, ev.text)
                        val shown = Persona.spoken(if (native) aiSaid else joinTranscript(_ui.value.liveReply, ev.text))
                        // The reply has started: the phone's pass for the person's words runs now if it hasn't yet
                        if (native && patientSaid.isNotBlank() && patientSaid.trim() != factsFor && factsJob?.isActive != true) proactive(patientSaid, 0)
                        // No cards from the model: the spoken words give them, sentence by sentence
                        val fromWords = if (native && toolCards == null && Regex("[.!?।]").containsMatchIn(ev.text))
                            LiveTriage.fromTranscript(aiSaid).takeIf { !it.isEmpty }?.toCards() else null
                        _ui.update { it.copy(liveReply = shown, liveCards = fromWords ?: it.liveCards) }
                    }
                    // Only the gate and a pause decide. The UI state used to as well: INTERRUPTED (after any barge-in or
                    // server interrupt during a reply) dropped all audio, and only played audio could leave that state,
                    // so every reply after the first interruption was silent.
                    is LiveTalkEvent.Audio -> if (greetingTurn()) droppedAudio++ else if (!gate.accept(_ui.value.state == VoiceState.PAUSED) { n ->
                            android.util.Log.i(AUDIO_TAG, "model turn #$n starts: gate=${gate.isOpen} state=${_ui.value.state} " +
                                "${ev.pcm.size} B @ ${ev.sampleRate} Hz, usage=${ConversationAudio.usage}, route=${ConversationAudio.route}, ${player.describe()}")
                        }) {
                        droppedAudio++
                    } else {
                        // The model's own voice arrived, so the phone does not also read the reply.
                        liveFallback?.cancel(); liveFallback = null
                        if (deviceSpeaking) device.stop()
                        // Native: the reply starts when Gemini's voice arrives
                        if (native && _ui.value.state in setOf(VoiceState.LISTENING, VoiceState.SPEECH_DETECTED, VoiceState.INTERRUPTED)) {
                            on(VoiceEvent.UtteranceReady); on(VoiceEvent.Transcribed(patientSaid.ifBlank { "…" })); on(VoiceEvent.ReplyReady)
                        }
                        if (!audioStarted.getAndSet(true)) {
                            val granted = focus.acquire()
                            android.util.Log.i(AUDIO_TAG, "reply audio started: ${ev.pcm.size} B @ ${ev.sampleRate} Hz, focus=$granted, usage=${ConversationAudio.usage}")
                        }
                        player.write(ev.pcm, ev.sampleRate)
                    }
                    is LiveTalkEvent.ToolCall -> if (native) {
                        // Native mode's tools are answered on the phone at once — no text model, no quota
                        when (ev.name) {
                            LiveTalk.FACTS_TOOL -> {
                                factsJob?.cancel(); factsToolAnswered = true
                                scope.launch {
                                    val said = patientSaid.ifBlank { ev.question }
                                    val f = factsNow(said)
                                    android.util.Log.i("SushrutVoice", "facts tool answered; next question: ${f.question != null}")
                                    // Every call gets an answer (Live waits on it), unless Live itself withdrew the call
                                    if (ev.id !in cancelledCalls) runCatching { session.answerTool(ev.id, ev.name, f.toolText.ifBlank { "No extra facts; answer naturally." }) }
                                }
                            }
                            LiveTalk.CARDS_TOOL -> {
                                if (facts?.allowCards != true) {
                                    if (ev.id !in cancelledCalls) scope.launch { runCatching { session.answerTool(ev.id, ev.name, "Hidden during questioning phase; do not show cards yet.") } }
                                } else {
                                    val given = LiveCards(
                                        ev.lists["possible_conditions"].orEmpty().take(5),
                                        ev.lists["self_care"].orEmpty().take(6),
                                        ev.lists["watch_for"].orEmpty().take(5),
                                        ev.lists["prohibited_food"].orEmpty().take(8),
                                        ev.lists["specialist"]?.firstOrNull(),
                                    )
                                    // A second call in the same turn adds to the first rather than wiping it
                                    toolCards = toolCards?.let { old ->
                                        LiveTriage.merge(given.toLists(), old.toLists()).toCards((old.prohibitedFood + given.prohibitedFood).distinct())
                                            .copy(specialist = given.specialist ?: old.specialist)
                                    } ?: given
                                    cards = toolCards!!
                                    // The cards spawn now, while Gemini starts speaking — not after the exchange is saved
                                    nextQuestion = null; followUpSent = true
                                    _ui.update { it.copy(liveCards = cards, liveQuestion = null) }
                                    if (ev.id !in cancelledCalls) scope.launch { runCatching { session.answerTool(ev.id, ev.name, "Shown. Now speak your answer.") } }
                                }
                            }
                            else -> scope.launch { runCatching { session.answerTool(ev.id, ev.name, "Not available; answer naturally.") } }
                        }
                    } else {
                        val echo = android.os.SystemClock.elapsedRealtime() - spokeAt <= 2_500 &&
                            LiveTalk.isSelfEcho(ev.question, recentSpoken)
                        if (echo || ev.question.isBlank()) {
                            session.answerTool(ev.id, ev.name, if (ev.question.isBlank()) LiveTalk.EMPTY_REPLY else LiveTalk.ECHO_REPLY)
                            return@collect
                        }
                        // One consultation turn per question. Live may call the tool again while it waits, or for
                        // the same words: never run that as a second turn (it showed the message twice).
                        val key = ev.question.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
                        if (toolJob?.isActive == true) {
                            session.answerTool(ev.id, ev.name, LiveTalk.WAIT_REPLY)
                            return@collect
                        }
                        val sameAsLast = key == lastToolKey && android.os.SystemClock.elapsedRealtime() - lastToolAt < 60_000
                        if (sameAsLast && lastToolWords != null) {
                            session.answerTool(ev.id, ev.name, lastToolWords!!)
                            return@collect
                        }
                        toolJob = scope.launch { liveTurn(session, ev, key, lang) }
                    }
                    // A withdrawn tool call is not an interruption: stopping playback here dropped the answer's audio
                    is LiveTalkEvent.ToolCancelled -> cancelledCalls += ev.ids
                    LiveTalkEvent.Reconnecting -> _ui.update { it.copy(reconnecting = true) }
                    is LiveTalkEvent.Reconnected -> {
                        _ui.update { it.copy(reconnecting = false) }
                        // A drop in the middle of an exchange: the server won't redo it, so ask for the rest of a cut
                        // answer, or for an answer to words that were heard but never answered
                        if (native && ev.resumed) scope.launch {
                            val heard = patientSaid.trim(); val said = aiSaid.trim()
                            when {
                                said.isNotEmpty() && !said.endsWith('?') && !said.endsWith('.') && !said.endsWith('।') ->
                                    sayTurn(LiveTalk.continueTurn(said))
                                heard.isNotEmpty() && said.isEmpty() -> sayTurn(LiveTalk.answerAgainTurn(heard))
                            }
                        }
                        // A fresh (not resumed) socket knows nothing: give it the conversation so far, silently
                        if (!ev.resumed) scope.launch {
                            val ctx = buildString {
                                appendLine("APP CONTEXT — the connection was renewed; continue this same consultation. Do not reply to this message.")
                                appendLine(contextSummary())
                                if (patientSaid.isNotBlank()) appendLine("Patient (just now): ${patientSaid.trim()}")
                                facts?.note?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
                            }
                            runCatching { session.note(ctx) }   // a fresh socket is idle: safe to send now
                        }
                    }
                    LiveTalkEvent.Interrupted -> {
                        // The server has stopped that generation, so whatever audio follows belongs to a new answer:
                        // native mode drops what was queued but keeps the gate open (closing it here silenced the
                        // next answer until the person spoke again)
                        android.util.Log.i(AUDIO_TAG, "server interrupted the reply; native=$native")
                        player.stop(); audioStarted.set(false)
                        gate.onServerInterrupted()
                        if (_ui.value.state == VoiceState.SPEAKING) on(VoiceEvent.BargeIn)
                    }
                    // The tool-call turn completes before any spoken audio exists. Ending playback there
                    // drops the reply. Wait for audio to start, then for the buffer to finish.
                    LiveTalkEvent.TurnComplete -> {
                      android.util.Log.i(AUDIO_TAG, "turn complete: model turn #${gate.turns}, state=${_ui.value.state}, ${player.describe()}")
                      gate.onTurnComplete()
                      // Nothing is playing after an interrupted reply: listen again rather than staying 'interrupted'
                      if (_ui.value.state == VoiceState.INTERRUPTED && !player.playing) _ui.update { it.copy(state = VoiceState.LISTENING) }
                      // With tools, Live completes a "turn" for each tool call before it has said anything; an exchange
                      // is saved (and cleared) only once Gemini has actually spoken its answer.
                      if (native && aiSaid.isBlank()) greetingTurn()   // the model said nothing to a "hello": the recording answers
                      if (native && aiSaid.isNotBlank()) {
                        val u = patientSaid.trim(); val a = aiSaid.trim()
                        val endedWithQuestion = a.endsWith('?') || a.endsWith('？')
                        // If Gemini skipped FACTS_TOOL this turn, compute the phone's facts now before checking follow-up
                        if (!factsToolAnswered && u.isNotBlank()) {
                            factsJob?.cancel()
                            factsNow(u)
                        }
                        // The interview's question must be asked during questioning (never after conclusion or when cards were emitted)
                        val q = nextQuestion
                        var askedAfter: String? = null
                        if (q != null && toolCards == null && facts?.allowCards != true &&
                            !followUpSent && !QuestionLoop.replyAsks(a, q) && !safetySent && !Persona.isCloser(patientSaid)) {
                            followUpSent = true
                            android.util.Log.i("SushrutVoice", "answer had no question; asking the follow-up")
                            flushNote(); sayTurn(LiveTalk.followUpTurn(q))
                            askedAfter = q
                        }
                        // Only save conclusion cards when the model actually concluded (not when it asked another question)
                        val k = if (!endedWithQuestion && (toolCards != null || facts?.allowCards == true)) {
                            LiveTriage.merge(toolCards?.toLists(), LiveTriage.fromTranscript(a))
                                .toCards(toolCards?.prohibitedFood.orEmpty())
                                .copy(specialist = toolCards?.specialist)
                        } else LiveCards()
                        val id = exchangeId ?: java.util.UUID.randomUUID().toString()
                        patientSaid = ""; aiSaid = ""; safetySent = false; cards = LiveCards(); toolCards = null
                        factsToolAnswered = false; factsJob?.cancel(); exchangeId = null; cancelledCalls.clear()
                        flushNote()
                        android.util.Log.i("SushrutVoice", "live turn saved: ${k.conditions.size} conditions, ${k.selfCare.size} self-care; ends: …${a.takeLast(110)}")
                        if (!endedWithQuestion && k.conditions.isNotEmpty()) {
                            nextQuestion = null
                            _ui.update { it.copy(liveQuestion = null) }
                        }
                        if (u.isNotBlank()) scope.launch {
                            runCatching { recordLive(u, askedAfter?.let { "$a\n\n$it" } ?: a, k, id) }.onFailure { android.util.Log.w("SushrutVoice", "saving live turn failed", it) }
                            // Saved: the exchange is in the conversation now, so the live captions hand over to it
                            // (unless the person has already started the next turn)
                            if (patientSaid.isEmpty()) _ui.update { it.copy(liveUser = "", liveReply = "", liveCards = null, liveId = null) }
                        }
                        // (the spoken follow-up question has no patient words of its own; its question card is already shown)
                      }
                      if (audioStarted.get() && _ui.value.state == VoiceState.SPEAKING) {
                        // Audio is queued (the player never blocks), so a long reply can still have many
                        // seconds left to play here. Wait for it (up to 2 minutes) in its own job, so events
                        // such as an interruption are still handled meanwhile.
                        drainJob?.cancel()
                        drainJob = scope.launch {
                            var spins = 0
                            while (spins < 2_400 && _ui.value.state == VoiceState.SPEAKING && !player.drained()) {
                                delay(50); spins++
                            }
                            android.util.Log.i(AUDIO_TAG, "model turn #${gate.turns} played out: state=${_ui.value.state}, gate=${gate.isOpen}, ${player.describe()}")
                            if (_ui.value.state == VoiceState.SPEAKING) on(VoiceEvent.PlaybackDone)
                            if (!native) acceptLiveAudio.set(false)
                            audioStarted.set(false)
                        }
                      }
                    }
                    is LiveTalkEvent.Failed -> {
                        android.util.Log.w("SushrutVoice", "Gemini Live ended: ${ev.message}")
                        on(VoiceEvent.Failed(ev.message))
                        _ui.update { it.copy(message = unavailable(ev.message)) }
                    }
                }
            }
        }
        try {
            mic().frames().collect { frame ->
                if (_ui.value.state == VoiceState.PAUSED) { vad.reset(); return@collect }
                // Only audio that is actually coming out of the speaker counts. Marking the whole reply
                // as "speaking" before the first sample made the patient's own voice a barge-in, which
                // then discarded the reply.
                val replying = player.playing || deviceSpeaking
                // The reply's own loudness is the echo reference: with the call route the echo canceller removes most
                // of it; without (no route), the mic must be louder than the reply itself to count as the person
                val ev = vad.process(frame, replying, echoRms = player.rms, echoFactor = if (ConversationAudio.echoCancelled) 0.35f else 1.1f)
                if (++tick % 3 == 0) {
                    val micLevel = Pcm.level(vad.lastRms)
                    meter.push(micLevel, if (player.playing) player.level else micLevel)
                }
                if (ev == VadEvent.BargeIn) {
                    android.util.Log.i(AUDIO_TAG, "barge-in: mic=${vad.lastRms} echo=${player.rms} aec=${ConversationAudio.echoCancelled}")
                    gate.onBargeIn(); player.stop(); clipPlayer.stop(); audioStarted.set(false); on(VoiceEvent.BargeIn)
                    // The person really interrupted: give Gemini what they said while it was talking
                    while (heldMic.isNotEmpty()) session.sendMic(heldMic.removeFirst())
                } else if (ev == VadEvent.SpeechStarted) {
                    on(VoiceEvent.SpeechStarted); _ui.update { it.copy(noSpeech = false) }
                }
                if (replying && ev != VadEvent.BargeIn) {
                    // While the reply plays the mic hears the reply; Gemini must not get that (it took it for the
                    // person and cancelled its own answer). Keep the last 1.5 s in case this turns into an interruption.
                    heldMic.addLast(frame); while (heldMic.size * FRAME_MS > 1_500) heldMic.removeFirst()
                } else {
                    heldMic.clear()
                    session.sendMic(frame)
                }
            }
        } catch (e: Exception) {
            if (e !is kotlinx.coroutines.CancellationException) {
                on(VoiceEvent.Failed(e.message ?: "microphone"))
                _ui.update { it.copy(message = unavailable(e.message ?: "microphone")) }
            } else throw e
        } finally {
            events.cancel(); drainJob?.cancel(); liveFallback?.cancel(); toolJob?.cancel(); factsJob?.cancel(); acceptLiveAudio.set(false); livePlayer = null; liveGate = null
            android.util.Log.i(AUDIO_TAG, "live session ended after ${gate.turns} model turns (${gate.dropped} chunks dropped), ${player.describe()}")
            // Ended mid-exchange (stop, or the call failed): what was said is still saved, not lost with the captions
            val u = patientSaid.trim(); val a = aiSaid.trim()
            if (native && u.isNotBlank() && a.isNotBlank()) {
                val k = LiveTriage.merge(toolCards?.toLists(), LiveTriage.fromTranscript(a)).toCards()
                val id = exchangeId ?: java.util.UUID.randomUUID().toString()
                scope.launch(kotlinx.coroutines.NonCancellable) {
                    runCatching { recordLive(u, a, k, id) }
                    if (_ui.value.state == VoiceState.IDLE) _ui.value = VoiceUi(message = _ui.value.message)
                }
            } else if (_ui.value.state == VoiceState.IDLE && _ui.value.live) _ui.value = VoiceUi(message = _ui.value.message)
            session.close(); player.close(); focus.release(); ConversationAudio.stop(context); VoiceService.stop(context)
        }
        null
    }

    private suspend fun turn(pcm: ShortArray) {
        val (lang, rate, _) = settings()
        on(VoiceEvent.UtteranceReady)
        val text = try {
            transcriber!!.transcribe(pcm, lang).text
        } catch (e: Exception) {
            on(VoiceEvent.Failed(e.message ?: "")); _ui.update { it.copy(message = unavailable(e.message ?: "speech-to-text")) }
            return
        }
        on(VoiceEvent.Transcribed(text))
        _ui.update { it.copy(heard = text.ifBlank { null }, noSpeech = text.isBlank()) }
        if (text.isBlank()) return
        val reply = ask(text, 90_000)?.text
        if (reply == null) { on(VoiceEvent.Transcribed("")); return }   // not sent (busy) → keep listening
        lastReply = reply
        on(VoiceEvent.ReplyReady)
        val clip = clips.clip(lang)?.takeIf { it.text == reply }
        val res = clips.raw(lang)
        if (clip != null && res != null) {
            // "Hello": the recorded greeting, not the speech engine
            focus.acquire()
            try { playClip(clip, res, null) } finally { focus.release() }
        } else say(reply, lang, rate)
        if (_ui.value.state == VoiceState.SPEAKING) on(VoiceEvent.PlaybackDone)
    }

    private suspend fun say(text: String, lang: String, rate: Float) {
        val words = speakable(text)
        focus.acquire()
        try {
            val wav = synthesizer?.synthesize(words, lang)
            if (wav != null && _ui.value.state == VoiceState.SPEAKING) player.play(wav, rate)
            else if (_ui.value.state == VoiceState.SPEAKING) {
                deviceSpeaking = true
                try { device.speak(words, lang, rate) } finally { deviceSpeaking = false }
            }
        } finally { focus.release() }
    }

    fun repeatLast() {
        val r = lastReply ?: return
        if (_ui.value.state != VoiceState.LISTENING) return
        scope.launch {
            val (lang, rate, _) = settings()
            // Repeating is the only way to SPEAKING that doesn't come from a new reply, so it is set directly
            _ui.update { it.copy(state = VoiceState.SPEAKING) }
            say(r, lang, rate)
            on(VoiceEvent.PlaybackDone)
        }
    }

    fun interrupt() {
        if (speaking || acceptLiveAudio.get()) {
            liveGate?.onBargeIn() ?: acceptLiveAudio.set(false); stopSpeaking(); on(VoiceEvent.BargeIn); _ui.update { it.copy(state = VoiceState.LISTENING) }
        }
    }
    fun pause() { liveGate?.onPause(); acceptLiveAudio.set(false); stopSpeaking(); on(VoiceEvent.Pause) }
    // Resuming a live session reopens its audio gate (it used to stay shut until the person spoke again)
    fun resume() { liveGate?.onResume(); on(VoiceEvent.Resume) }

    fun stop() {
        turnJob?.cancel(); job?.cancel(); job = null
        stopSpeaking()
        // A live exchange that is still being saved keeps its captions until it is, so it doesn't vanish and reappear
        val cur = _ui.value
        _ui.value = if (cur.live && cur.liveUser.isNotBlank() && cur.liveReply.isNotBlank())
            VoiceUi(live = true, liveUser = cur.liveUser, liveReply = cur.liveReply, liveCards = cur.liveCards, liveId = cur.liveId)
        else VoiceUi()
    }

    private fun stopSpeaking() {
        player.stop(); livePlayer?.stop(); clipPlayer.stop(); if (deviceSpeaking) device.stop(); deviceSpeaking = false
    }

    fun release() { stop(); device.release() }

    /**
     * Says [text] with the phone's own voice while the caption grows word by word and the orb shows speaking.
     * Tapping stop or talking over it ends it early.
     */
    private suspend fun speakIntro(text: String, lang: String, rate: Float) = coroutineScope {
        val clip = clips.clip(lang)?.takeIf { it.text == text }
        val res = clips.raw(lang)
        if (clip != null && res != null) {
            // The bundled premium voice: the caption and the orb follow the recording itself
            val finished = playClip(clip, res, IntroOnce.CAPTION_ID)
            android.util.Log.i(AUDIO_TAG, "recorded introduction ${if (finished) "played" else "interrupted"} while Live connected")
            _ui.update { cur ->
                val c = if (cur.liveId == IntroOnce.CAPTION_ID) cur.copy(liveReply = text) else cur
                if (c.state == VoiceState.SPEAKING || c.state == VoiceState.INTERRUPTED) c.copy(state = VoiceState.LISTENING) else c
            }
            return@coroutineScope
        }
        android.util.Log.w(AUDIO_TAG, "no recorded introduction for $lang; using the phone's voice")
        val caption = launch {
            val step = IntroOnce.wordMs(rate)
            for ((i, shown) in IntroOnce.captions(text).withIndex()) {
                _ui.update { if (it.liveId == IntroOnce.CAPTION_ID) it.copy(liveReply = shown) else it }
                meter.push(0f, if (i % 2 == 0) 0.55f else 0.35f)
                delay(step)
            }
        }
        deviceSpeaking = true
        val finished = try { device.speak(speakable(text), lang, rate) } finally { deviceSpeaking = false }
        caption.cancel()
        android.util.Log.i(AUDIO_TAG, "introduction ${if (finished) "spoken" else "interrupted"} while Live connected")
        meter.push(0f, 0f)
        _ui.update { cur ->
            val c = if (cur.liveId == IntroOnce.CAPTION_ID) cur.copy(liveReply = text) else cur
            if (c.state == VoiceState.SPEAKING || c.state == VoiceState.INTERRUPTED) c.copy(state = VoiceState.LISTENING) else c
        }
    }

    /**
     * Plays a bundled clip on the conversation's route, the caption with id [captionId] growing with the voice and
     * the orb following its loudness. Marked as the assistant speaking, so the microphone treats it as echo and
     * talking over it interrupts it. True when it played to the end.
     */
    private suspend fun playClip(clip: IntroClip, res: Int, captionId: String?, onFrame: (Int) -> Unit = {}): Boolean {
        deviceSpeaking = true
        try {
            return clipPlayer.play(res) { ms ->
                if (captionId != null) _ui.update { if (it.liveId == captionId) it.copy(liveReply = clip.captionAt(ms)) else it }
                meter.push(0f, clip.levelAt(ms))
                onFrame(ms)
            }
        } finally {
            deviceSpeaking = false
            meter.push(0f, 0f)
        }
    }

    /**
     * The microphone while Live connects: during the introduction only a deliberate interruption counts (it stops
     * the introduction); afterwards everything the person says is kept in [backlog] for Live.
     */
    private suspend fun listenWhileConnecting(backlog: MicBacklog, elderly: Boolean, introPlaying: () -> Boolean) {
        val vad = Vad(if (elderly) VadConfig.ELDERLY else VadConfig.GENERAL, elderly)
        try {
            mic().frames().collect { frame ->
                backlog.add(frame)
                val playing = introPlaying() && deviceSpeaking
                if (playing) {
                    // The phone's voice is not in the echo canceller's path: ask for clearly louder speech to interrupt
                    if (vad.process(frame, true, echoRms = 0.05f, echoFactor = 2f) == VadEvent.BargeIn) {
                        android.util.Log.i(AUDIO_TAG, "introduction interrupted by the person")
                        device.stop(); clipPlayer.stop()
                    } else backlog.keepLast(600)
                } else {
                    val level = Pcm.level(Pcm.rms(frame))
                    meter.push(level, level)
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("SushrutVoice", "microphone while connecting: ${e.message}")
        }
    }

    /** Live transcription arrives in pieces that carry their own spacing (" I have", " a head", "ache"). */
    private fun joinTranscript(so: String, piece: String): String {
        if (piece.isEmpty()) return so
        if (so.isEmpty()) return piece.trimStart()
        val trimmedPiece = piece.trimStart()
        val trimmedSo = so.trim()
        // Handle cumulative transcription updates (some Live models resend the full utterance so far)
        if (trimmedSo.isNotEmpty() && trimmedPiece.startsWith(trimmedSo)) return trimmedPiece
        if (trimmedSo.isNotEmpty() && trimmedSo.endsWith(piece.trim())) return so
        // Pieces normally bring their leading space; if neither side has one and both are words of a spaced script,
        // add a space after sentence punctuation, capital/digit boundaries, or separate Indic/word tokens
        val needsSpace = !so.last().isWhitespace() && !piece.first().isWhitespace() &&
            (so.last() in ".!?,;:।" || piece.first().isUpperCase() || piece.first().isDigit())
        return so + (if (needsSpace) " " else "") + piece
    }

    private companion object {
        /** How long a Live tool call waits for the AI engine's words before the phone's own checked text is used. */
        const val LIVE_AI_WAIT_MS = 20_000L
        /** Logcat tag for the Live reply audio path: `adb logcat -s SushrutAudio`. */
        const val AUDIO_TAG = "SushrutAudio"
    }
}
