@file:OptIn(com.google.firebase.ai.type.PublicPreviewAPI::class)

package ai.sushrut.ai

import ai.sushrut.voice.Pcm
import ai.sushrut.voice.SpeechUnavailable
import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.ActivityDetectionConfig
import com.google.firebase.ai.type.RealtimeInputConfig
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerToolCall
import com.google.firebase.ai.type.LiveServerToolCallCancellation
import com.google.firebase.ai.type.LiveSessionResumptionUpdate
import com.google.firebase.ai.type.SessionResumptionConfig
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Opens a Firebase AI Logic Live session and forwards microphone PCM. Tool calls are not answered here:
 * the consultation screen runs the checked turn and then calls [LiveTalkSession.answerTool].
 */
internal class FirebaseLiveSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val config: LiveTalkConfig,
) : LiveTalkSession {
    // One consumer and nothing lost: events from before the screen subscribes, and while it is busy, wait in order
    // (a shared flow dropped them, and its suspending emit held up the socket behind a slow screen)
    private val _events = Channel<LiveTalkEvent>(Channel.UNLIMITED)
    override val events: Flow<LiveTalkEvent> = _events.receiveAsFlow()
    private val mic = Channel<ByteArray>(capacity = 50, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    @Volatile private var socket: com.google.firebase.ai.type.LiveSession? = null
    private var model: com.google.firebase.ai.LiveGenerativeModel? = null
    private var jobs: List<Job> = emptyList()
    private var receiver: Job? = null
    @Volatile private var closed = false
    /** The server's latest resumption handle: a reconnect continues the same conversation. */
    @Volatile private var handle: String? = null
    private val reconnecting = kotlinx.coroutines.sync.Mutex()
    /** Tool calls already passed on (Live may resend one after a reconnect or a hiccup). */
    private val seenCalls = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    suspend fun open() {
        if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
            throw SpeechUnavailable("Firebase is not set up in this build")
        }
        val m = Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = config.model,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
                // A locked language also fixes the voice's language, so the speech never drifts to another one
                val voice = Voice(config.voiceName?.takeIf { it.isNotBlank() } ?: "Aoede")
                speechConfig = if (config.lockLanguage) SpeechConfig(voice, ai.sushrut.conversation.Languages.bcp47(config.lang)) else SpeechConfig(voice)
                // The default end of turn fires on a short breath, so the reply cut the person off mid-sentence
                realtimeInputConfig = RealtimeInputConfig.builder()
                    .setAutomaticActivityDetection(
                        ActivityDetectionConfig.builder()
                            .setEndSensitivity(ActivityDetectionConfig.Sensitivity.LOW)
                            .setSilenceDurationMs(LiveTalk.endSilenceMs(config.elderly))
                            .setPrefixPaddingMs(300)
                            .build(),
                    )
                    .build()
            },
            // Native: Gemini Live answers itself. Checked: it may only read the phone's answer from the tool.
            tools = if (config.native) listOf(Tool.functionDeclarations(listOf(
                FunctionDeclaration(LiveTalk.FACTS_TOOL, LiveTalk.FACTS_TOOL_DESCRIPTION,
                    mapOf("question" to Schema.string("Exactly what the person just said, in their own words."))),
                FunctionDeclaration(LiveTalk.CARDS_TOOL, LiveTalk.CARDS_TOOL_DESCRIPTION,
                    mapOf(
                        "possible_conditions" to Schema.array(Schema.string("A condition this can be linked to: a short common name, e.g. 'Migraine'")),
                        "self_care" to Schema.array(Schema.string("One home-care step, a short phrase (no medicine names or doses)")),
                        "watch_for" to Schema.array(Schema.string("One warning sign that needs a doctor or hospital, a short phrase")),
                        "prohibited_food" to Schema.array(Schema.string("One food or drink to avoid, a short phrase")),
                        "specialist" to Schema.string("Recommended medical specialist, e.g. 'Urologist', 'Endocrinologist', 'Cardiologist'"),
                    ), optionalParameters = listOf("possible_conditions", "self_care", "watch_for", "prohibited_food", "specialist")),
            ))) else listOf(Tool.functionDeclarations(listOf(FunctionDeclaration(
                LiveTalk.TOOL,
                "Return Sushrut AI's checked health answer. Speak only the result text.",
                mapOf("question" to Schema.string("The person's question, in their words.")),
            )))),
            systemInstruction = content {
                text(if (config.native) LiveTalk.nativeInstruction(config.lang, config.elderly, config.context, config.lockLanguage, config.style, config.introDone)
                     else LiveTalk.instruction(config.lang, config.elderly, config.context, config.introDone))
            },
        )
        model = m
        // Asking for resumption handles lets a dropped or expiring socket continue the same conversation
        val session = runCatching { m.connect(SessionResumptionConfig()) }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            m.connect()
        }
        socket = session
        jobs = listOf(
            scope.launch(Dispatchers.IO) {
                try {
                    for (frame in mic) {
                        if (closed) break
                        val s = socket ?: continue
                        // A frame lost while the socket is being replaced is dropped, not fatal: the receiver reconnects
                        try { s.sendAudioRealtime(InlineData(frame, "audio/pcm;rate=16000")) }
                        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
                    }
                } catch (_: ClosedSendChannelException) {
                }
            },
        )
        receiver = receive(session)
    }

    private fun receive(session: com.google.firebase.ai.type.LiveSession): Job = scope.launch(Dispatchers.IO) {
        try {
            session.receive().collect { msg ->
                when (msg) {
                    is LiveServerContent -> onContent(msg)
                    is LiveServerToolCall -> msg.functionCalls.forEach { call ->
                        val id = call.id.orEmpty()
                        // The same call twice (a resend) is answered once
                        if (id.isNotEmpty() && !seenCalls.add(id)) return@forEach
                        val args = LiveTalk.toolArgs(call.args)
                        emit(LiveTalkEvent.ToolCall(id, call.name, args.question, args.lists))
                    }
                    is LiveServerToolCallCancellation -> emit(LiveTalkEvent.ToolCancelled(msg.functionIds))
                    is LiveSessionResumptionUpdate -> if (msg.resumable != false) msg.newHandle?.takeIf { it.isNotBlank() }?.let { handle = it }
                    // The server is about to close this socket: move to a new one before it does
                    is LiveServerGoAway -> scope.launch { reconnect("the server is rotating the session") }
                    else -> {}
                }
            }
            // The stream ended without close(): the server hung up
            if (!closed) reconnect("the connection closed")
        } catch (e: Exception) {
            if (!closed && e !is kotlinx.coroutines.CancellationException) reconnect(e.message?.take(200) ?: e.javaClass.simpleName)
        }
    }

    /** Replaces a dying socket with a new one (resuming the conversation when the server gave a handle). */
    private suspend fun reconnect(why: String) {
        if (closed) return
        val old = socket
        reconnecting.withLock {
            if (closed || socket !== old) return       // already replaced by another caller
            val m = model ?: return
            android.util.Log.w("SushrutLive", "reconnecting: $why")
            emit(LiveTalkEvent.Reconnecting)
            receiver?.takeIf { it != kotlin.coroutines.coroutineContext[Job] }?.cancel()
            withContext(NonCancellable) { runCatching { old?.close() } }
            for ((i, wait) in listOf(0L, 600L, 1_500L).withIndex()) {
                if (closed) return
                if (wait > 0) delay(wait)
                val fresh = runCatching { m.connect(handle?.let { SessionResumptionConfig(it) } ?: SessionResumptionConfig()) }
                    .recoverCatching { if (i == 0 && handle != null) m.connect(SessionResumptionConfig()) else throw it }
                    .getOrNull()
                if (fresh != null) {
                    socket = fresh
                    receiver = receive(fresh)
                    emit(LiveTalkEvent.Reconnected(resumed = handle != null))
                    return
                }
            }
            socket = null
            emit(LiveTalkEvent.Failed(why))
        }
    }

    private suspend fun onContent(msg: LiveServerContent) {
        if (msg.interrupted) emit(LiveTalkEvent.Interrupted)
        // Pieces are passed on as they come, spacing included: "head" + "ache" must stay one word on screen
        msg.inputTranscription?.text?.takeIf { it.isNotBlank() }?.let { emit(LiveTalkEvent.Heard(it)) }
        msg.outputTranscription?.text?.takeIf { it.isNotBlank() }?.let { emit(LiveTalkEvent.Spoken(it)) }
        msg.content?.parts.orEmpty().forEach { part ->
            if (part is InlineDataPart && part.mimeType.startsWith("audio/")) {
                emit(LiveTalkEvent.Audio(part.inlineData, LiveTalk.sampleRate(part.mimeType)))
            }
        }
        if (msg.turnComplete) emit(LiveTalkEvent.TurnComplete)
    }

    override fun sendMic(frame: ShortArray) {
        if (!closed) mic.trySend(Pcm.pcm16le(frame))
    }

    override suspend fun answerTool(id: String, name: String, text: String) {
        val session = socket ?: return
        val body: JsonObject = buildJsonObject { put("result", JsonPrimitive(text)) }
        withContext(Dispatchers.IO) { session.sendFunctionResponse(listOf(FunctionResponsePart(name, body, id))) }
    }

    override suspend fun say(text: String) {
        val session = socket ?: return
        withContext(Dispatchers.IO) { session.send(text) }
    }

    /** Context for the model's next answer, without ending the person's turn (so it doesn't answer this). */
    override suspend fun note(text: String) {
        val session = socket ?: return
        withContext(Dispatchers.IO) { session.send(content("user") { text(text) }, false) }
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        mic.close()
        jobs.forEach { it.cancel() }
        receiver?.cancel()
        // Always closes the socket, even when the screen that ran the talk is already being torn down
        withContext(NonCancellable + Dispatchers.IO) { runCatching { socket?.close() } }
        socket = null
        _events.close()
    }

    private fun emit(event: LiveTalkEvent) { _events.trySend(event) }
}
