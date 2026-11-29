@file:OptIn(com.google.firebase.ai.type.PublicPreviewAPI::class)

package ai.sushrut.ai

import ai.sushrut.voice.Pcm
import ai.sushrut.voice.SpeechUnavailable
import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Voice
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
import kotlinx.coroutines.flow.MutableSharedFlow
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
    private val _events = MutableSharedFlow<LiveTalkEvent>(extraBufferCapacity = 64)
    override val events: Flow<LiveTalkEvent> = _events
    private val mic = Channel<ByteArray>(capacity = 50, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private var socket: com.google.firebase.ai.type.LiveSession? = null
    private var jobs: List<Job> = emptyList()
    @Volatile private var closed = false

    suspend fun open() {
        if (com.google.firebase.FirebaseApp.getApps(context).isEmpty()) {
            throw SpeechUnavailable("Firebase is not set up in this build")
        }
        val model = Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = config.model,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
                // A locked language also fixes the voice's language, so the speech never drifts to another one
                val voice = Voice(config.voiceName?.takeIf { it.isNotBlank() } ?: "Aoede")
                speechConfig = if (config.lockLanguage) SpeechConfig(voice, ai.sushrut.conversation.Languages.bcp47(config.lang)) else SpeechConfig(voice)
            },
            // Native: Gemini Live answers itself. Checked: it may only read the phone's answer from the tool.
            tools = if (config.native) listOf(Tool.functionDeclarations(listOf(
                FunctionDeclaration(LiveTalk.FACTS_TOOL,
                    "The app's checked facts for this turn: symptoms, warning signs, doctor, tests and the next question. Call first, every turn.",
                    mapOf("question" to Schema.string("What the person just said, in their words."))),
                FunctionDeclaration(LiveTalk.CARDS_TOOL,
                    "Show the possible conditions, self-care and warning signs you are about to explain as cards on the screen.",
                    mapOf(
                        "possible_conditions" to Schema.array(Schema.string("A condition this can be linked to, short name")),
                        "self_care" to Schema.array(Schema.string("A home-care step (no medicines or doses)")),
                        "watch_for" to Schema.array(Schema.string("A warning sign that needs a doctor")),
                    ), optionalParameters = listOf("possible_conditions", "self_care", "watch_for")),
            ))) else listOf(Tool.functionDeclarations(listOf(FunctionDeclaration(
                LiveTalk.TOOL,
                "Return Sushrut AI's checked health answer. Speak only the result text.",
                mapOf("question" to Schema.string("The person's question, in their words.")),
            )))),
            systemInstruction = content {
                text(if (config.native) LiveTalk.nativeInstruction(config.lang, config.elderly, config.context, config.lockLanguage, config.style)
                     else LiveTalk.instruction(config.lang, config.elderly, config.context))
            },
        )
        val session = model.connect()
        socket = session
        jobs = listOf(
            scope.launch(Dispatchers.IO) {
                try {
                    for (frame in mic) {
                        if (closed) break
                        session.sendAudioRealtime(InlineData(frame, "audio/pcm;rate=16000"))
                    }
                } catch (_: ClosedSendChannelException) {
                } catch (e: Exception) {
                    if (!closed && e !is kotlinx.coroutines.CancellationException) emit(LiveTalkEvent.Failed(e.message?.take(200) ?: "microphone stream"))
                }
            },
            scope.launch(Dispatchers.IO) {
                try {
                    session.receive().collect { msg ->
                        when (msg) {
                            is LiveServerContent -> onContent(msg)
                            is LiveServerToolCall -> msg.functionCalls.forEach { call ->
                                val question = (call.args["question"] as? JsonPrimitive)?.content?.trim().orEmpty()
                                val lists = call.args.mapNotNull { (k, v) ->
                                    (v as? kotlinx.serialization.json.JsonArray)?.let { arr ->
                                        k to arr.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
                                    }
                                }.toMap()
                                emit(LiveTalkEvent.ToolCall(call.id.orEmpty(), call.name, question, lists))
                            }
                            is LiveServerToolCallCancellation -> emit(LiveTalkEvent.Interrupted)
                            is LiveServerGoAway -> emit(LiveTalkEvent.Failed("the live session is ending"))
                            else -> {}
                        }
                    }
                } catch (e: Exception) {
                    if (!closed && e !is kotlinx.coroutines.CancellationException) {
                        emit(LiveTalkEvent.Failed(e.message?.take(200) ?: e.javaClass.simpleName))
                    }
                }
            },
        )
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

    override suspend fun close() {
        if (closed) return
        closed = true
        mic.close()
        jobs.forEach { it.cancel() }
        withContext(Dispatchers.IO) { runCatching { socket?.close() } }
        socket = null
    }

    private suspend fun emit(event: LiveTalkEvent) { _events.emit(event) }
}
