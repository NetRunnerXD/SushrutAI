package ai.sushrut.ai

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Email sign-in against a fake server that answers like services/api/app/routers/auth.py. */
class ServerAccountTest {
    private val server = MockWebServer()
    private val seen = mutableListOf<String>()
    private var saved: ServerTokens? = null
    private val store = object : TokenStore {
        override suspend fun load() = saved
        override suspend fun save(t: ServerTokens?) { saved = t }
    }
    private var hasRecords = true
    private var noEmail = false
    private var locked = false

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                seen += "${request.method} ${request.path} ${request.getHeader("Authorization") ?: ""} $body"
                val auth = request.getHeader("Authorization")
                return when (request.path) {
                    "/api/v1/auth/guest" -> MockResponse().setBody("""{"user_id":"g1","access_token":"G1","refresh_token":"GR1"}""")
                    "/api/v1/consents" -> MockResponse().setBody("""{"active":["core_service"]}""")
                    "/api/v1/auth/account" -> when (auth) {
                        "Bearer G1" -> MockResponse().setBody("""{"user_id":"g1","is_guest":true,"email":null}""")
                        "Bearer A1" -> MockResponse().setBody("""{"user_id":"u1","is_guest":false,"email":"asha@example.org"}""")
                        else -> MockResponse().setResponseCode(401)
                    }
                    "/api/v1/auth/otp/request" -> if (noEmail) MockResponse().setResponseCode(503).setBody("""{"detail":"Email delivery is not configured"}""")
                        else MockResponse().setBody("""{"sent":true,"channel":"email"}""")
                    "/api/v1/auth/login" -> when {
                        "\"password\":\"right password\"" !in body -> MockResponse().setResponseCode(if (locked) 429 else 401)
                            .setBody("""{"detail":"Wrong email or password"}""")
                        hasRecords && "guest_records" !in body -> MockResponse().setResponseCode(409)
                            .setBody("""{"detail":{"code":"guest_records","records":2,"message":"Bring this device's records into it?"}}""")
                        else -> MockResponse().setBody("""{"user_id":"u1","is_guest":false,"account":"signed_in","records_moved":0,"password_changed":false,"access_token":"A1","refresh_token":"AR1"}""")
                    }
                    "/api/v1/auth/otp/verify" -> when {
                        "\"code\":\"000000\"" in body -> MockResponse().setResponseCode(400).setBody("""{"detail":"Invalid or expired code"}""")
                        hasRecords && "guest_records" !in body -> MockResponse().setResponseCode(409)
                            .setBody("""{"detail":{"code":"guest_records","records":4,"message":"Bring this device's records into it?"}}""")
                        "new_password" !in body -> MockResponse().setResponseCode(422)
                        else -> MockResponse().setBody("""{"user_id":"u1","is_guest":false,"account":"merged","records_moved":4,"password_changed":true,"access_token":"A1","refresh_token":"AR1"}""")
                    }
                    "/api/v1/auth/logout" -> MockResponse().setResponseCode(204)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun account() = ServerAccount(server.url("/"), OkHttpClient(), store)

    @Test fun `asks before merging, then signs in with the guest session`() = runBlocking {
        val a = account()
        assertFalse(a.info().signedIn)
        assertEquals(ServerAccount.CodeSent.Sent, a.requestCode("asha@example.org", "hi"))
        assertTrue(seen.any { "otp/request" in it && "\"lang\":\"hi\"" in it })
        assertEquals(ServerAccount.Verify.AskMerge(4), a.verify("asha@example.org", "123456", "new password"))
        assertEquals("G1", saved?.access)  // nothing changes until the person chooses
        assertEquals(ServerAccount.Verify.Ok("merged", passwordChanged = true), a.verify("asha@example.org", "123456", "new password", "merge"))
        assertTrue(seen.any { "otp/verify Bearer G1" in it && "\"guest_records\":\"merge\"" in it && "\"new_password\":\"new password\"" in it })
        assertEquals(ServerTokens("A1", "AR1"), saved)
        assertEquals(ServerAccount.Info(true, "asha@example.org"), a.info())
    }

    @Test fun `wrong code`() = runBlocking {
        assertEquals(ServerAccount.Verify.WrongCode, account().verify("asha@example.org", "000000", "new password"))
    }

    @Test fun `no records signs straight in`() = runBlocking {
        hasRecords = false
        assertEquals(ServerAccount.Verify.Ok("merged", passwordChanged = true), account().verify("asha@example.org", "123456", "new password"))
    }

    @Test fun `password sign-in asks about records, then signs in`() = runBlocking {
        val a = account()
        assertEquals(ServerAccount.Verify.WrongPassword, a.login("asha@example.org", "wrong"))
        assertEquals(ServerAccount.Verify.AskMerge(2), a.login("asha@example.org", "right password"))
        assertEquals(ServerAccount.Verify.Ok("signed_in"), a.login("asha@example.org", "right password", "leave"))
        assertTrue(seen.any { "auth/login Bearer G1" in it && "\"guest_records\":\"leave\"" in it })
        assertEquals(ServerTokens("A1", "AR1"), saved)
    }

    @Test fun `locked after too many wrong passwords`() = runBlocking {
        locked = true
        assertEquals(ServerAccount.Verify.Locked, account().login("asha@example.org", "wrong"))
    }

    @Test fun `no email sender on the server`() = runBlocking {
        noEmail = true
        assertEquals(ServerAccount.CodeSent.NoEmail, account().requestCode("asha@example.org", "en"))
    }

    @Test fun `sign out forgets the tokens`() = runBlocking {
        saved = ServerTokens("A1", "AR1")
        account().signOut()
        assertNull(saved)
        assertTrue(seen.any { it.startsWith("POST /api/v1/auth/logout Bearer A1") })
    }
}
