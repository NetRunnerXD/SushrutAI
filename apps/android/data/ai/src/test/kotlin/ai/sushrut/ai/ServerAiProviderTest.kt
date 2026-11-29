package ai.sushrut.ai

import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiFailure
import ai.sushrut.conversation.AiRequest
import ai.sushrut.conversation.DeviceFacts
import ai.sushrut.conversation.ProfileFacts
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Talks to a fake server that speaks the backend's exact protocol (guest → consent → session → SSE). */
class ServerAiProviderTest {
    private val server = MockWebServer()
    private val seen = mutableListOf<String>()
    private var saved: ServerTokens? = null
    private val store = object : TokenStore {
        override suspend fun load() = saved
        override suspend fun save(t: ServerTokens?) { saved = t }
    }

    private fun sse(vararg events: Pair<String, String>) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(events.joinToString("") { (e, d) -> "event: $e\ndata: $d\n\n" })

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += "${request.method} ${request.path} ${request.getHeader("Authorization") ?: ""}"
                return when (request.path) {
                    "/api/v1/auth/guest" -> MockResponse().setBody("""{"user_id":"u1","access_token":"A1","refresh_token":"R1"}""")
                    "/api/v1/consents" -> MockResponse().setBody("""{"active":["core_service"]}""")
                    "/api/v1/chat/sessions" -> MockResponse().setResponseCode(201).setBody("""{"id":"s1","lang":"en"}""")
                    "/api/v1/chat/sessions/s1/messages" -> sse(
                        "status" to """{"stage":"thinking"}""",
                        "delta" to """{"text":"I'm sorry"}""",
                        "answer" to """{"reply":"I'm sorry you feel dizzy. It may match low BP on standing.","model":"qwen","structured":{"possible_conditions":[{"name":"Orthostatic hypotension","name_en":"Orthostatic hypotension","likelihood":"moderate","urgency":"see_doctor_week","supporting":["dizzy on standing"]}],"self_care":["Stand up slowly"],"watch_for":["Fainting"]}}""",
                        "done" to "{}")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private val req = AiRequest("I feel dizzy when I stand", "en", emptyList(), ProfileFacts(ageYears = 52),
        DeviceFacts(listOf("dizziness (3 days)"), "Neurologist", "within a week", emptyList(), null), true)

    @Test fun `guest login, consent, session, then streamed answer`() = runBlocking {
        val events = ServerAiProvider(server.url("/"), OkHttpClient(), store).answer(req).toList()
        assertTrue(events.first() is AiEvent.Draft)
        val a = (events.last() as AiEvent.Answer).answer
        assertEquals("server", a.provider)
        assertEquals("Orthostatic hypotension", a.conditions.single().nameEn)
        assertEquals(listOf("Stand up slowly"), a.selfCare)
        assertEquals(ServerTokens("A1", "R1"), saved)
        assertEquals(listOf("POST /api/v1/auth/guest ", "POST /api/v1/consents Bearer A1", "POST /api/v1/chat/sessions Bearer A1",
            "POST /api/v1/chat/sessions/s1/messages Bearer A1"), seen)
    }

    @Test fun `only core_service consent is given — the server stores nothing`() = runBlocking {
        ServerAiProvider(server.url("/"), OkHttpClient(), store).answer(req).toList()
        server.takeRequest() // guest
        val consent = server.takeRequest().body.readUtf8()
        assertEquals("""{"purposes":["core_service"]}""", consent)
        server.takeRequest() // session
        val msg = server.takeRequest().body.readUtf8()
        assertTrue(msg, msg.contains("\"context_scope\":\"chat\"") && msg.contains("Age: 52"))
    }

    @Test fun `saved tokens are reused, no second guest account`() = runBlocking {
        saved = ServerTokens("A9", "R9")
        ServerAiProvider(server.url("/"), OkHttpClient(), store).answer(req).toList()
        assertFalse(seen.any { it.contains("auth/guest") })
        assertTrue(seen.last().endsWith("Bearer A9"))
    }

    @Test fun `unreachable server is reported as offline`() = runBlocking {
        val url = server.url("/"); server.shutdown()
        val e = ServerAiProvider(url, OkHttpClient(), store).answer(req).toList().single() as AiEvent.Failed
        assertEquals(AiFailure.OFFLINE, e.reason)
    }

    @Test fun `addresses — https anywhere, http only on the home network`() {
        assertTrue(ServerConnection.parse("https://192.168.1.10:3443") is ServerConnection.Check.Ok)
        assertTrue((ServerConnection.parse("http://192.168.1.10:8787") as ServerConnection.Check.Ok).encrypted.not())
        assertTrue(ServerConnection.parse("http://10.0.2.2:8787") is ServerConnection.Check.Ok)
        assertTrue(ServerConnection.parse("http://example.com") is ServerConnection.Check.Invalid)
        assertTrue(ServerConnection.parse("http://8.8.8.8") is ServerConnection.Check.Invalid)
        assertEquals("https", (ServerConnection.parse("192.168.1.10:3443") as ServerConnection.Check.Ok).url.scheme)
    }

    /** Seen live: the server salvaged `doesn"t` as the reply "Your vision doesn." */
    @Test fun `a salvaged, cut-off server answer is rejected`() {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"reply":"Your vision doesn.","structured":{"reply":"Your vision doesn","_truncated":true}}""") as kotlinx.serialization.json.JsonObject
        assertTrue(ServerAiProvider.isTruncated(o))
        assertEquals(null, ServerAiProvider.parseAnswer(o))
        assertFalse(ServerAiProvider.looksComplete("Your vision doesn."))
        assertTrue(ServerAiProvider.looksComplete("Your symptoms can match BPPV."))
    }

    @Test fun `public servers use normal certificate checks, home servers the confirmed pin`() {
        val public = ServerConnection.client("", host = "sushrutai-api.onrender.com")
        // Standard trust: OkHttp's own host-name check, not the pin-only one
        assertTrue(public.hostnameVerifier.javaClass.name.contains("OkHostnameVerifier"))
        val home = ServerConnection.client("AA:BB", host = "192.168.0.210")
        assertFalse(home.hostnameVerifier.javaClass.name.contains("OkHostnameVerifier"))
    }

    @Test fun `server citations become sources`() {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"reply":"Your headache can match a tension-type headache.","structured":{},"citations":[
               {"n":1,"title":"NHS: Tension-type headaches","url":"https://www.nhs.uk/conditions/tension-headaches/"},
               {"n":2,"title":"ICMR STW","url":null},{"n":3,"title":""}]}""") as kotlinx.serialization.json.JsonObject
        val a = ServerAiProvider.parseAnswer(o)!!
        assertEquals(listOf(1, 2), a.sources.map { it.n })
        assertEquals(null, a.sources[1].url)
    }

    @Test fun `firebase json answer is parsed`() {
        val a = FirebaseAiProvider.parse("""{"reply":"Your headache can match migraine.","possible_conditions":[{"name":"মাইগ্রেন","name_en":"Migraine","likelihood":"high","urgency":"self_care"}],"self_care":["Rest"],"watch_for":[]}""", "gemini")!!
        assertEquals("Migraine", a.conditions.single().nameEn)
        assertEquals("firebase", a.provider)
    }
}
