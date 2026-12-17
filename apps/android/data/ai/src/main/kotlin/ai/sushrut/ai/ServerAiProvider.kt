package ai.sushrut.ai

import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiFailure
import ai.sushrut.conversation.AiProvider
import ai.sushrut.conversation.AiRequest
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.conversation.ModelAnswer
import ai.sushrut.conversation.Prompts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import ai.sushrut.voice.Pcm
import ai.sushrut.voice.SpeechUnavailable
import ai.sushrut.voice.Synthesizer
import ai.sushrut.voice.Transcriber
import ai.sushrut.voice.Transcript
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException

/** Login tokens on the user's server; persisted (encrypted) by the caller. */
data class ServerTokens(val access: String, val refresh: String)

interface TokenStore {
    suspend fun load(): ServerTokens?
    suspend fun save(t: ServerTokens?)
}

/**
 * SushrutAI server route: a guest account on the user's own server, core_service consent only (no
 * history_storage, so the server keeps nothing — the record lives on the phone), then
 * `POST /api/v1/chat/sessions/{sid}/messages` with the conversation as client history, read as SSE
 * (`delta` drafts, `answer`, `error`, `done`).
 */
class ServerAiProvider(
    private val base: HttpUrl,
    private val http: OkHttpClient,
    private val tokens: TokenStore,
) : AiProvider, DocumentReader {
    override val id = "server"
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()
    private var sessionId: String? = null
    private var sessionLang: String? = null

    private fun url(path: String) = base.newBuilder().encodedPath("/api/v1/$path").build()

    private fun post(path: String, body: JsonObject, token: String?): Response =
        http.newCall(Request.Builder().url(url(path)).post(body.toString().toRequestBody(jsonType))
            .apply { if (token != null) header("Authorization", "Bearer $token") }.build()).execute()

    private suspend fun login(): ServerTokens {
        tokens.load()?.let { return it }
        post("auth/guest", JsonObject(emptyMap()), null).use { r ->
            if (!r.isSuccessful) throw ServerError("guest login: HTTP ${r.code}")
            val o = json.parseToJsonElement(r.body!!.string()).jsonObject
            val t = ServerTokens(o["access_token"]!!.jsonPrimitive.content, o["refresh_token"]!!.jsonPrimitive.content)
            tokens.save(t)
            // Required to process the person's messages; history_storage is deliberately NOT granted
            post("consents", buildJsonObject { putJsonArray("purposes") { add("core_service") } }, t.access).close()
            return t
        }
    }

    /** Calls [block]; on 401 refreshes (or makes a new guest) once and retries. */
    private suspend fun <T> authed(block: (String) -> T): T {
        val t = login()
        return try { block(t.access) } catch (e: Unauthorized) {
            val fresh = post("auth/refresh", buildJsonObject { put("refresh_token", t.refresh) }, null).use { r ->
                if (r.isSuccessful) json.parseToJsonElement(r.body!!.string()).jsonObject.let {
                    ServerTokens(it["access_token"]!!.jsonPrimitive.content, it["refresh_token"]!!.jsonPrimitive.content)
                } else null
            }
            tokens.save(fresh)
            sessionId = null
            block((fresh ?: login()).access)
        }
    }

    private fun session(token: String, lang: String): String {
        sessionId?.takeIf { sessionLang == lang }?.let { return it }
        post("chat/sessions", buildJsonObject { put("lang", lang) }, token).use { r ->
            if (r.code == 401) throw Unauthorized()
            if (!r.isSuccessful) throw ServerError("new session: HTTP ${r.code}")
            return json.parseToJsonElement(r.body!!.string()).jsonObject["id"]!!.jsonPrimitive.content.also { sessionId = it; sessionLang = lang }
        }
    }

    private class Unauthorized : IOException()
    private class ServerError(msg: String) : IOException(msg)

    override fun answer(request: AiRequest): Flow<AiEvent> = callbackFlow {
        var source: EventSource? = null
        try {
            val body = buildJsonObject {
                // The device's checked facts go with the question, as the Gemini route sends them
                put("text", request.text)
                put("lang", request.lang)
                put("history", buildJsonArray {
                    request.history.takeLast(12).forEach { t ->
                        add(buildJsonObject { put("role", t.role); put("content", t.text.take(7900)) })
                    }
                    add(buildJsonObject { put("role", "user"); put("content", (Prompts.context(request.profile, request.facts) + "\n" + Prompts.style(request.style) + "\n" + Prompts.language(request.lang)).take(7900)) })
                    add(buildJsonObject { put("role", "assistant"); put("content", "Understood.") })
                })
                put("channel", "text")
                put("context_scope", "chat")
                put("client_interview", true)   // the phone runs the interview; skip the server's question-first triage
            }
            authed { token ->
                val sid = session(token, request.lang)
                val req = Request.Builder().url(url("chat/sessions/$sid/messages"))
                    .header("Authorization", "Bearer $token").header("Accept", "text/event-stream")
                    .post(body.toString().toRequestBody(jsonType)).build()
                source = EventSources.createFactory(http).newEventSource(req, object : EventSourceListener() {
                    override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                        val o = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
                        when (type) {
                            "delta" -> o["text"]?.jsonPrimitive?.content?.let { trySend(AiEvent.Draft(it)) }
                            "answer" -> trySend(when {
                                isTruncated(o) -> AiEvent.Failed(AiFailure.BAD_RESPONSE, "the AI's answer was cut off")
                                else -> parseAnswer(o)?.let { AiEvent.Answer(it) }
                                    ?: AiEvent.Failed(AiFailure.BAD_RESPONSE, "the AI's answer was empty or incomplete")
                            })
                            "error" -> trySend(AiEvent.Failed(AiFailure.SERVER_ERROR, listOfNotNull(
                                o["message"]?.jsonPrimitive?.content, (o["hint"] as? JsonPrimitive)?.content).joinToString(" — ")))
                            "done", "cancelled" -> close()
                        }
                    }
                    override fun onClosed(eventSource: EventSource) { close() }
                    override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                        val ev = when {
                            response?.code == 401 -> { sessionId = null; AiEvent.Failed(AiFailure.SERVER_ERROR, "login expired — try again") }
                            response?.code == 403 -> AiEvent.Failed(AiFailure.SERVER_ERROR, "the server needs consent (HTTP 403)")
                            response != null -> AiEvent.Failed(AiFailure.SERVER_ERROR, "HTTP ${response.code}")
                            else -> failure(t)
                        }
                        trySend(ev); close()
                    }
                })
            }
        } catch (e: Exception) {
            trySend(failure(e)); close()
        }
        awaitClose { source?.cancel() }
    }.flowOn(Dispatchers.IO)

    /** `POST /api/v1/stt` — the server's local speech-to-text (Whisper / IndicConformer); "auto" picks the spoken language. */
    val transcriber = object : Transcriber {
        override val name = "server"
        override suspend fun transcribe(pcm: ShortArray, lang: String): Transcript = withContext(Dispatchers.IO) {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "utterance.wav", Pcm.wav(pcm).toRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("lang", "auto").addFormDataPart("ui", lang).addFormDataPart("engine", "local").build()
            authed { token ->
                http.newCall(Request.Builder().url(url("stt")).header("Authorization", "Bearer $token").post(body).build()).execute().use { r ->
                    if (r.code == 401) throw Unauthorized()
                    if (r.code == 501) throw SpeechUnavailable("the server has no speech-to-text engine")
                    if (!r.isSuccessful) throw ServerError("speech-to-text: HTTP ${r.code}")
                    val o = json.parseToJsonElement(r.body!!.string()).jsonObject
                    Transcript((o["text"] as? JsonPrimitive)?.content.orEmpty().trim(), (o["lang"] as? JsonPrimitive)?.content,
                        (o["low_confidence"] as? JsonPrimitive)?.content == "true")
                }
            }
        }
    }

    /** `POST /api/v1/tts` — the server's local voices (Kokoro, Indic). 501 / failure → null, so the phone's voice speaks. */
    val synthesizer = object : Synthesizer {
        override val name = "server"
        override suspend fun synthesize(text: String, lang: String): ByteArray? = withContext(Dispatchers.IO) {
            runCatching {
                authed { token ->
                    val body = buildJsonObject { put("text", text.take(1500)); put("lang", lang); put("engine", "local") }
                    http.newCall(Request.Builder().url(url("tts")).header("Authorization", "Bearer $token")
                        .post(body.toString().toRequestBody(jsonType)).build()).execute().use { r ->
                        if (r.code == 401) throw Unauthorized()
                        if (!r.isSuccessful) return@use null
                        val b64 = (json.parseToJsonElement(r.body!!.string()).jsonObject["audio_base64"] as? JsonPrimitive)?.content
                        b64?.let { java.util.Base64.getDecoder().decode(it) }
                    }
                }
            }.getOrNull()
        }
    }

    /**
     * Photo reading on the server: upload the image (`POST /documents`), then a lab report is read at once
     * (`POST /reports/parse`, not saved there) and a prescription goes through a background job that is polled.
     */
    override suspend fun read(kind: String, image: ByteArray, mime: String, lang: String): ReadOutcome = withContext(Dispatchers.IO) {
        val slow = http.newBuilder().readTimeout(java.time.Duration.ofMinutes(5)).build()
        fun get(path: String, token: String): JsonObject = http.newCall(Request.Builder().url(url(path))
            .header("Authorization", "Bearer $token").get().build()).execute().use { r ->
            if (r.code == 401) throw Unauthorized()
            if (!r.isSuccessful) throw ServerError("$path: HTTP ${r.code}")
            json.parseToJsonElement(r.body!!.string()).jsonObject
        }
        try {
            authed { token ->
                val upload = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("kind", when (kind) { "lab" -> "lab_report"; "xray" -> "xray"; else -> "prescription" })
                    .addFormDataPart("file", if (mime == "image/png") "photo.png" else "photo.jpg", image.toRequestBody(mime.toMediaType()))
                    .build()
                val docId = http.newCall(Request.Builder().url(url("documents")).header("Authorization", "Bearer $token").post(upload).build())
                    .execute().use { r ->
                        if (r.code == 401) throw Unauthorized()
                        if (!r.isSuccessful) throw ServerError("upload: HTTP ${r.code} ${r.body?.string()?.take(120).orEmpty()}")
                        json.parseToJsonElement(r.body!!.string()).jsonObject["id"]!!.jsonPrimitive.content
                    }
                if (kind == "xray") {
                    val o = slow.newCall(Request.Builder().url(url("images/analyze")).header("Authorization", "Bearer $token")
                        .post(buildJsonObject { put("document_id", docId); put("lang", lang) }.toString().toRequestBody(jsonType)).build())
                        .execute().use { r ->
                            if (r.code == 401) throw Unauthorized()
                            if (!r.isSuccessful) throw ServerError("image: HTTP ${r.code} ${r.body?.string()?.take(160).orEmpty()}")
                            json.parseToJsonElement(r.body!!.string()).jsonObject
                        }
                    ReadOutcome.Ok(ai.sushrut.data.HealthRecord("xray", "server", image = DocumentParsing.serverImage(o)))
                } else if (kind == "lab") {
                    val o = slow.newCall(Request.Builder().url(url("reports/parse")).header("Authorization", "Bearer $token")
                        .post(buildJsonObject { put("document_id", docId); put("save", false) }.toString().toRequestBody(jsonType)).build())
                        .execute().use { r ->
                            if (r.code == 401) throw Unauthorized()
                            if (!r.isSuccessful) throw ServerError("lab report: HTTP ${r.code} ${r.body?.string()?.take(160).orEmpty()}")
                            json.parseToJsonElement(r.body!!.string()).jsonObject
                        }
                    ReadOutcome.Ok(ai.sushrut.data.HealthRecord("lab", "server", lab = DocumentParsing.serverLab(o)))
                } else {
                    val job = post("prescriptions/parse", buildJsonObject { put("document_id", docId) }, token).use { r ->
                        if (r.code == 401) throw Unauthorized()
                        if (!r.isSuccessful) throw ServerError("prescription: HTTP ${r.code}")
                        json.parseToJsonElement(r.body!!.string()).jsonObject["job_id"]!!.jsonPrimitive.content
                    }
                    val deadline = System.currentTimeMillis() + 5 * 60_000
                    var result: String? = null
                    while (result == null) {
                        if (System.currentTimeMillis() > deadline) throw ServerError("the server took more than 5 minutes")
                        Thread.sleep(2_000)
                        val st = get("jobs/$job", token)
                        when ((st["status"] as? JsonPrimitive)?.content) {
                            "done" -> result = st["result_id"]!!.jsonPrimitive.content
                            "error" -> throw ServerError((st["error"] as? JsonPrimitive)?.content ?: "the server could not read it")
                        }
                    }
                    ReadOutcome.Ok(ai.sushrut.data.HealthRecord("prescription", "server",
                        prescription = DocumentParsing.serverPrescription(get("prescriptions/$result", token))))
                }
            }
        } catch (e: Exception) {
            val f = failure(e)
            ReadOutcome.Failed(f.reason, f.detail)
        }
    }

    /** GET an API path with query parameters, signed in; errors become [ServerResult.Failed] with a plain reason. */
    private suspend fun <T> getJson(path: String, query: Map<String, String>, map: (JsonObject) -> T): ServerResult<T> = withContext(Dispatchers.IO) {
        try {
            authed { token ->
                val u = url(path).newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
                http.newCall(Request.Builder().url(u).header("Authorization", "Bearer $token").get().build()).execute().use { r ->
                    if (r.code == 401) throw Unauthorized()
                    val body = r.body?.string().orEmpty()
                    if (!r.isSuccessful) {
                        val detail = runCatching { (json.parseToJsonElement(body).jsonObject["detail"] as? JsonPrimitive)?.content }.getOrNull()
                        throw ServerError(detail ?: "HTTP ${r.code}")
                    }
                    ServerResult.Ok(map(json.parseToJsonElement(body).jsonObject))
                }
            }
        } catch (e: Exception) {
            ServerResult.Failed(failure(e).detail)
        }
    }

    /** The catalogue in the matcher's TSV format (GET /medicines/match-index), for [MedicineCatalogue]. */
    suspend fun medicineIndex(): ServerResult<String> = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(url("medicines/match-index")).get().build()).execute().use { r ->
                if (!r.isSuccessful) throw ServerError("HTTP ${r.code}")
                ServerResult.Ok(r.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            ServerResult.Failed(failure(e).detail)
        }
    }

    suspend fun searchMedicines(q: String) = getJson("medicines/search", mapOf("q" to q), ServerParsing::search)
    suspend fun alternatives(id: String) = getJson("medicines/$id/alternatives", emptyMap(), ServerParsing::alternatives)

    /** Location is rounded to ~1 km here, and to ~100 m again on the server, before it is used. */
    suspend fun nearby(lat: Double, lon: Double) = getJson("emergency/nearby",
        mapOf("lat" to "%.2f".format(java.util.Locale.ROOT, lat), "lon" to "%.2f".format(java.util.Locale.ROOT, lon)), ServerParsing::nearby)

    /** Tells the server whether a number from the nearby list connected. Numbers several people say are dead lose the big button. */
    suspend fun reportNumber(dial: String, connected: Boolean): ServerResult<Unit> = withContext(Dispatchers.IO) {
        try {
            authed { token ->
                post("emergency/report", buildJsonObject { put("dial", dial); put("connected", connected) }, token).use { r ->
                    if (r.code == 401) throw Unauthorized()
                    if (!r.isSuccessful) throw ServerError("HTTP ${r.code}")
                    ServerResult.Ok(Unit)
                }
            }
        } catch (e: Exception) {
            ServerResult.Failed(failure(e).detail)
        }
    }

    private fun failure(t: Throwable?): AiEvent.Failed {
        ServerConnection.unconfirmedFingerprint(t)?.let { return AiEvent.Failed(AiFailure.UNTRUSTED_CERTIFICATE, it) }
        return if (t is IOException && t !is ServerError) AiEvent.Failed(AiFailure.OFFLINE, t.message ?: "cannot reach the server")
        else AiEvent.Failed(AiFailure.SERVER_ERROR, t?.message ?: "unknown error")
    }

    companion object {
        /** The server salvaged a model reply that stopped mid-JSON (e.g. "Your vision doesn"): never show it. */
        fun isTruncated(o: JsonObject): Boolean =
            ((o["structured"] as? JsonObject)?.get("_truncated") as? JsonPrimitive)?.content == "true"

        /** A real answer is at least a short sentence; fragments like "Your vision doesn." are rejected. */
        fun looksComplete(reply: String): Boolean = reply.trim().split(Regex("\\s+")).size >= 4

        /** Maps the backend `answer` payload ({reply, structured{possible_conditions, self_care, watch_for, tips}}). */
        fun parseAnswer(o: JsonObject): ModelAnswer? {
            val reply = (o["reply"] as? JsonPrimitive)?.content?.takeIf { looksComplete(it) } ?: return null
            val st = o["structured"] as? JsonObject
            fun strings(k: String) = (st?.get(k) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
            val conds = (st?.get("possible_conditions") as? JsonArray)?.mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                val name = (c["name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                ConditionDto(name, (c["name_en"] as? JsonPrimitive)?.content ?: name, (c["likelihood"] as? JsonPrimitive)?.content,
                    supporting = (c["supporting"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList())
            } ?: emptyList()
            val sources = (o["citations"] as? JsonArray)?.mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                val title = (c["title"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ai.sushrut.conversation.SourceDto((c["n"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0, title,
                    (c["url"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" })
            } ?: emptyList()
            return ModelAnswer(reply, conds, strings("self_care").ifEmpty { strings("tips") }, strings("watch_for"),
                provider = "server", model = (o["model"] as? JsonPrimitive)?.content, sources = sources)
        }
    }
}
