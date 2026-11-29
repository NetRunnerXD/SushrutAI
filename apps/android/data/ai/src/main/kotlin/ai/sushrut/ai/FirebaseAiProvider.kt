package ai.sushrut.ai

import ai.sushrut.clinical.data.PromptData
import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiFailure
import ai.sushrut.conversation.AiProvider
import ai.sushrut.conversation.AiRequest
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.conversation.ModelAnswer
import ai.sushrut.conversation.Prompts
import ai.sushrut.voice.Pcm
import ai.sushrut.voice.SpeechUnavailable
import ai.sushrut.voice.Transcriber
import ai.sushrut.voice.Transcript
import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.IOException

/**
 * Gemini through Firebase AI Logic, called from the phone. No API key is in the APK: requests go through Firebase
 * (protected by App Check), configured by `google-services.json`. Without that file the app still works and says
 * plainly that Gemini is not set up.
 */
class FirebaseAiProvider(private val context: Context, private val modelName: String) : AiProvider {
    override val id = "firebase"

    private val answerSchema: Schema by lazy {
        val strings = Schema.array(Schema.string())
        Schema.obj(
            mapOf(
                "reply" to Schema.string(),
                "possible_conditions" to Schema.array(Schema.obj(mapOf(
                    "name" to Schema.string(), "name_en" to Schema.string(),
                    "likelihood" to Schema.enumeration(listOf("high", "moderate", "low")),
                    "urgency" to Schema.enumeration(listOf("emergency", "see_doctor_24h", "see_doctor_week", "self_care")),
                    "supporting" to strings, "against" to strings,
                ), optionalProperties = listOf("supporting", "against"))),
                "suggested_tests" to strings,
                "specialist" to Schema.enumeration(PromptData.SPECIALISTS),
                "self_care" to strings, "watch_for" to strings, "follow_up_questions" to strings,
            ),
        )
    }

    private val generalSchema: Schema by lazy {
        val strings = Schema.array(Schema.string())
        Schema.obj(mapOf("reply" to Schema.string(), "tips" to strings, "watch_for" to strings, "follow_up_questions" to strings),
            optionalProperties = listOf("watch_for"))
    }

    val configured: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()

    /** Talk live: the model speaks only what [LiveTalkSession.answerTool] is given. */
    suspend fun openLive(config: LiveTalkConfig, scope: CoroutineScope): LiveTalkSession {
        val session = FirebaseLiveSession(context, scope, config)
        session.open()
        return session
    }

    override fun answer(request: AiRequest): Flow<AiEvent> = flow {
        if (!configured) {
            emit(AiEvent.Failed(AiFailure.NOT_CONFIGURED, "Firebase is not set up in this build (google-services.json missing)"))
            return@flow
        }
        val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = if (request.symptomatic) answerSchema else generalSchema
                temperature = 0.4f
                // The clinical reasoning is already done on the phone, so the model needs little "thinking" of its own.
                // (Its effect on latency is unmeasured: on 2026-11-29 the service itself took 70–180 s per call.)
                thinkingConfig = thinkingConfig { thinkingBudget = THINKING_BUDGET }
            },
            systemInstruction = content { text(Prompts.system(request.lang, request.symptomatic) + "\n\n" + Prompts.style(request.style) + "\n" + Prompts.language(request.lang)) },
        )
        val turns = request.history.takeLast(12).map { t -> content(if (t.role == "user") "user" else "model") { text(t.text) } } +
            content("user") { text(Prompts.context(request.profile, request.facts) + "\nPATIENT SAYS:\n" + request.text) }
        val sb = StringBuilder()
        try {
            model.generateContentStream(turns).collect { chunk ->
                chunk.text?.let { sb.append(it) }
                Prompts.draftReply(sb.toString())?.let { emit(AiEvent.Draft(it)) }
            }
        } catch (e: Exception) {
            emit(AiEvent.Failed(if (e is IOException || e.cause is IOException) AiFailure.OFFLINE else AiFailure.SERVER_ERROR,
                e.message?.take(200) ?: e.javaClass.simpleName))
            return@flow
        }
        val parsed = parse(sb.toString(), modelName)
        emit(if (parsed != null) AiEvent.Answer(parsed) else AiEvent.Failed(AiFailure.BAD_RESPONSE, "Gemini returned no usable answer"))
    }

    /** Gemini listens to the utterance (audio understanding) and returns the exact words, in their own script. */
    val transcriber = object : Transcriber {
        override val name = "gemini"
        override suspend fun transcribe(pcm: ShortArray, lang: String): Transcript {
            if (!configured) throw SpeechUnavailable("Firebase is not set up in this build")
            val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(modelName = modelName,
                generationConfig = generationConfig { temperature = 0f })
            val langName = ai.sushrut.conversation.Languages.name(lang)
            val r = model.generateContent(content {
                inlineData(Pcm.wav(pcm), "audio/wav")
                text("Transcribe exactly what the patient says in this audio. They usually speak $langName or English, sometimes " +
                    "mixed. Write each word in the script of the language spoken. Return only the words — no notes, no " +
                    "quotes. If there is no speech, return an empty string.")
            })
            return Transcript(r.text.orEmpty().trim().trim('"'), lang)
        }
    }

    companion object {
        /** Tokens of model "thinking" before it answers (Gemini 3.x thinks by default). */
        const val THINKING_BUDGET = 256
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parse(text: String, model: String?): ModelAnswer? {
            val o = runCatching { json.parseToJsonElement(text.trim().removePrefix("```json").removeSuffix("```")).jsonObject }.getOrNull()
                ?: return null
            val reply = (o["reply"] as? JsonPrimitive)?.content?.takeIf { ServerAiProvider.looksComplete(it) } ?: return null
            fun strings(k: String) = (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
            val conds = (o["possible_conditions"] as? JsonArray)?.mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                val name = (c["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                ConditionDto(name, (c["name_en"] as? JsonPrimitive)?.content ?: name, (c["likelihood"] as? JsonPrimitive)?.content,
                    supporting = (c["supporting"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList())
            }?.take(5) ?: emptyList()
            return ModelAnswer(reply, conds, strings("self_care").ifEmpty { strings("tips") }, strings("watch_for"), "firebase", model)
        }
    }
}
