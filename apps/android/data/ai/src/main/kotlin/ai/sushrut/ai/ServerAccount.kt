package ai.sushrut.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Optional email account on the SushrutAI server (docs/ACCOUNTS.md): sign in with a password; creating an account and
 * resetting a password each email a code that proves the email. The phone's guest session is sent along when
 * signing in, so the server keeps or moves whatever it holds for this phone. Health records themselves stay on the
 * phone; signing in links this phone to the email account.
 */
class ServerAccount(
    private val base: HttpUrl,
    private val http: OkHttpClient,
    private val tokens: TokenStore,
) {
    /** The answer to signing in, creating an account or resetting a password. */
    sealed interface Verify {
        /** [outcome]: created, claimed, signed_in or merged. [passwordChanged]: an existing account's password was
         *  reset, and its other devices were signed out. */
        data class Ok(val outcome: String, val passwordChanged: Boolean = false) : Verify
        /** The email has an account and this phone has [records] records there: ask, then call again with a choice. */
        data class AskMerge(val records: Int) : Verify
        data object WrongCode : Verify
        data object WrongPassword : Verify
        /** Too many wrong passwords for this email: wait, or reset the password. */
        data object Locked : Verify
        data class Failed(val why: String) : Verify
    }

    /** The answer to asking for an emailed code. */
    sealed interface CodeSent {
        data object Sent : CodeSent
        /** The server has no email sender set up, so accounts can't be made or reset right now. */
        data object NoEmail : CodeSent
        data class Failed(val why: String) : CodeSent
    }

    data class Info(val signedIn: Boolean, val email: String?)

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    private fun url(path: String) = base.newBuilder().encodedPath("/api/v1/$path").build()

    private fun call(method: String, path: String, body: JsonObject?, token: String?): Response =
        http.newCall(Request.Builder().url(url(path))
            .method(method, body?.toString()?.toRequestBody(jsonType) ?: if (method == "POST") ByteArray(0).toRequestBody() else null)
            .apply { if (token != null) header("Authorization", "Bearer $token") }.build()).execute()

    private fun obj(r: Response): JsonObject? = runCatching { json.parseToJsonElement(r.body!!.string()).jsonObject }.getOrNull()

    private fun detail(o: JsonObject?): String? = runCatching { o?.get("detail")?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun tokensOf(o: JsonObject) = ServerTokens(o["access_token"]!!.jsonPrimitive.content, o["refresh_token"]!!.jsonPrimitive.content)

    /** This phone's session: the saved one (renewed if expired), or a new guest with the core_service consent. */
    private suspend fun session(): ServerTokens {
        tokens.load()?.let { t ->
            call("GET", "auth/account", null, t.access).use { r -> if (r.isSuccessful) return t }
            call("POST", "auth/refresh", buildJsonObject { put("refresh_token", t.refresh) }, null).use { r ->
                if (r.isSuccessful) obj(r)?.let { tokensOf(it) }?.let { tokens.save(it); return it }
            }
        }
        call("POST", "auth/guest", JsonObject(emptyMap()), null).use { r ->
            if (!r.isSuccessful) throw java.io.IOException("guest login: HTTP ${r.code}")
            val t = tokensOf(obj(r)!!)
            tokens.save(t)
            call("POST", "consents", buildJsonObject { putJsonArray("purposes") { add("core_service") } }, t.access).close()
            return t
        }
    }

    /** Who this phone is signed in as. */
    suspend fun info(): Info = withContext(Dispatchers.IO) {
        val t = tokens.load() ?: return@withContext Info(false, null)
        val o = call("GET", "auth/account", null, t.access).use { r -> if (r.isSuccessful) obj(r) else null }
            ?: call("POST", "auth/refresh", buildJsonObject { put("refresh_token", t.refresh) }, null).use { r ->
                if (!r.isSuccessful) return@withContext Info(false, null)
                val fresh = tokensOf(obj(r)!!); tokens.save(fresh)
                call("GET", "auth/account", null, fresh.access).use { r2 -> if (r2.isSuccessful) obj(r2) else null }
            } ?: return@withContext Info(false, null)
        val guest = o["is_guest"]?.jsonPrimitive?.contentOrNull != "false"
        Info(!guest, o["email"]?.jsonPrimitive?.contentOrNull)
    }

    /** Emails a 6-digit code, for creating an account or resetting a password. The code only ever arrives by email. */
    suspend fun requestCode(email: String, lang: String): CodeSent = withContext(Dispatchers.IO) {
        runCatching {
            call("POST", "auth/otp/request", buildJsonObject { put("email", email.trim()); put("lang", lang) }, null).use { r ->
                when {
                    r.isSuccessful -> CodeSent.Sent
                    r.code == 503 -> CodeSent.NoEmail
                    else -> CodeSent.Failed(detail(obj(r)) ?: "HTTP ${r.code}")
                }
            }
        }.getOrElse { CodeSent.Failed(it.message ?: it.javaClass.simpleName) }
    }

    /** Signs in with email and password; [guestRecords] is "merge" or "leave" after [Verify.AskMerge]. */
    suspend fun login(email: String, password: String, guestRecords: String? = null): Verify = signIn("auth/login", buildJsonObject {
        put("email", email.trim()); put("password", password)
        if (guestRecords != null) put("guest_records", guestRecords)
    })

    /** Creates an account, or resets a forgotten password: the emailed [code] proves the email, then [newPassword] is
     *  set. A reset signs out the account's other devices. */
    suspend fun verify(email: String, code: String, newPassword: String, guestRecords: String? = null): Verify =
        signIn("auth/otp/verify", buildJsonObject {
            put("email", email.trim()); put("code", code.trim()); put("new_password", newPassword)
            if (guestRecords != null) put("guest_records", guestRecords)
        })

    private suspend fun signIn(path: String, body: JsonObject): Verify = withContext(Dispatchers.IO) {
        runCatching {
            val t = session()
            call("POST", path, body, t.access).use { r ->
                val o = obj(r)
                val withCode = path.endsWith("verify")
                when {
                    r.isSuccessful && o != null -> {
                        tokens.save(tokensOf(o))
                        Verify.Ok(o["account"]?.jsonPrimitive?.contentOrNull ?: "signed_in",
                            o["password_changed"]?.jsonPrimitive?.contentOrNull == "true")
                    }
                    r.code == 409 -> {
                        val d = runCatching { o!!["detail"]!!.jsonObject }.getOrNull()
                        if (d?.get("code")?.jsonPrimitive?.contentOrNull == "guest_records")
                            Verify.AskMerge(d["records"]?.jsonPrimitive?.intOrNull ?: 0)
                        else Verify.Failed(detail(o) ?: "HTTP 409")
                    }
                    withCode && r.code == 400 -> Verify.WrongCode
                    !withCode && r.code == 401 -> Verify.WrongPassword
                    !withCode && r.code == 429 -> Verify.Locked
                    else -> Verify.Failed(detail(o) ?: "HTTP ${r.code}")
                }
            }
        }.getOrElse { Verify.Failed(it.message ?: it.javaClass.simpleName) }
    }

    /** Signs this phone out; the next server request starts a new guest. */
    suspend fun signOut() = withContext(Dispatchers.IO) {
        tokens.load()?.let { t -> runCatching { call("POST", "auth/logout", null, t.access).close() } }
        tokens.save(null)
    }
}
