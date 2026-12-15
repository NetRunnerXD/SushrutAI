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
class FirebaseAiProvider(
    private val context: Context,
    private val modelName: String,
    private val transcribeModel: String = "gemini-3.5-transcribe",
) : AiProvider {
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
                "prohibited_food" to strings, "ready_to_conclude" to Schema.boolean(),
                "more" to Schema.string(),
            ),
            optionalProperties = listOf("more", "prohibited_food"),
        )
    }

    private val generalSchema: Schema by lazy {
        val strings = Schema.array(Schema.string())
        Schema.obj(mapOf("reply" to Schema.string(), "tips" to strings, "watch_for" to strings, "follow_up_questions" to strings,
            "more" to Schema.string()), optionalProperties = listOf("watch_for", "more"))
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
            systemInstruction = content {
                text(
                    Prompts.system(
                        request.lang,
                        request.symptomatic,
                        request.facts.phase,
                        request.facts.allowDiagnosisAndCards,
                    ) + "\n\n" + Prompts.style(request.style) + "\n" + Prompts.language(request.lang)
                )
            },
        )
        val turns = request.history.takeLast(12).map { t -> content(if (t.role == "user") "user" else "model") { text(t.text) } } +
            content("user") { text(Prompts.context(request.profile, request.facts) + "\nPATIENT SAYS:\n" + request.text) }
        val sb = StringBuilder()
        // Each structured list is sent once, as soon as its JSON array has fully streamed (its card can show then)
        val sent = HashSet<String>()
        try {
            model.generateContentStream(turns).collect { chunk ->
                chunk.text?.let { sb.append(it) }
                val so = sb.toString()
                Prompts.draftReply(so)?.let { emit(AiEvent.Draft(it)) }
                if (request.facts.allowDiagnosisAndCards) {
                    partial(so, sent)?.let { emit(it) }
                }
            }
        } catch (e: Exception) {
            emit(AiEvent.Failed(if (e is IOException || e.cause is IOException) AiFailure.OFFLINE else AiFailure.SERVER_ERROR,
                e.message?.take(200) ?: e.javaClass.simpleName))
            return@flow
        }
        val parsed = parse(sb.toString(), modelName)
        emit(if (parsed != null) AiEvent.Answer(parsed) else AiEvent.Failed(AiFailure.BAD_RESPONSE, "Gemini returned no usable answer"))
    }

    @Volatile override var lastUnderstandError: String? = null

    override suspend fun understand(prompt: String): String? {
        if (!configured) return null
        val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                temperature = 0f
            },
        )
        return try {
            model.generateContent(prompt).text.also { lastUnderstandError = if (it.isNullOrBlank()) "empty reply" else null }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            lastUnderstandError = (e.message ?: e.javaClass.simpleName).take(200); null
        }
    }

    /** Gemini listens to the utterance (audio understanding) and returns the exact words, in the user's language script. */
    val transcriber = object : Transcriber {
        override val name = "gemini"
        override suspend fun transcribe(pcm: ShortArray, lang: String): Transcript {
            if (!configured) throw SpeechUnavailable("Firebase is not set up in this build")
            val langName = ai.sushrut.conversation.Languages.name(lang)
            val prompt = "Transcribe the exact words spoken by the patient in this audio. " +
                "The user's selected language is $langName. Write the transcript ONLY in $langName's native script " +
                "(never transliterate $langName into another alphabet/script, and never translate or invent words). " +
                "Return only the exact spoken words — no notes, no quotes. If there is no speech, return an empty string."
            suspend fun runWith(m: String) = Firebase.ai(backend = GenerativeBackend.googleAI())
                .generativeModel(modelName = m, generationConfig = generationConfig { temperature = 0f })
                .generateContent(content {
                    inlineData(Pcm.wav(pcm), "audio/wav")
                    text(prompt)
                })
            val r = try {
                runWith(transcribeModel)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || transcribeModel == modelName) throw e
                runWith(modelName)
            }
            return Transcript(r.text.orEmpty().trim().trim('"'), lang)
        }
    }

    companion object {
        /** The lists that completed since the last chunk, as one [AiEvent.Partial] (null if none). */
        fun partial(so: String, sent: MutableSet<String>): AiEvent.Partial? {
            fun strings(key: String): List<String>? {
                if (key in sent) return null
                val arr = Prompts.completedArray(so, key) ?: return null
                sent += key
                return runCatching { json.parseToJsonElement(arr) as JsonArray }.getOrNull()
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.let { s -> Prompts.guard(s).first }?.takeIf(String::isNotBlank) }
            }
            val conds = if ("possible_conditions" in sent) null else Prompts.completedArray(so, "possible_conditions")?.let { arr ->
                sent += "possible_conditions"
                runCatching { json.parseToJsonElement(arr) as JsonArray }.getOrNull()?.mapNotNull { e ->
                    val c = e as? JsonObject ?: return@mapNotNull null
                    val name = (c["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                    ConditionDto(name, (c["name_en"] as? JsonPrimitive)?.content ?: name, (c["likelihood"] as? JsonPrimitive)?.content,
                        supporting = (c["supporting"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList())
                }?.take(5)
            }
            val care = strings("self_care") ?: strings("tips")
            val watch = strings("watch_for")
            return if (conds == null && care == null && watch == null) null else AiEvent.Partial(conds, care, watch)
        }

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
            val ready = (o["ready_to_conclude"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
            return ModelAnswer(
                reply = reply,
                conditions = conds,
                selfCare = strings("self_care").ifEmpty { strings("tips") },
                watchFor = strings("watch_for"),
                provider = "firebase",
                model = model,
                more = (o["more"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.split(Regex("\\s+")).size >= 4 },
                prohibitedFood = strings("prohibited_food"),
                readyToConclude = ready,
                specialist = (o["specialist"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() },
            )
        }
    }
}
