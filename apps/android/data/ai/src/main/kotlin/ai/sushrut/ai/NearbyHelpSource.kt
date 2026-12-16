package ai.sushrut.ai

import ai.sushrut.clinical.NearbyHelp
import ai.sushrut.data.TextCipher
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Asks OpenStreetMap's public Overpass servers straight from the phone, for when no SushrutAI server is set in
 * Settings. Same rules as the server (NearbyHelp): location rounded to ~1 km first, three servers tried in turn,
 * 8 s each, the search widened until three places with a dialable number are found.
 */
class DirectNearby(private val http: OkHttpClient = defaultClient, private val mirrors: List<String> = MIRRORS) {

    suspend fun find(lat: Double, lon: Double): ServerResult<Nearby> = withContext(Dispatchers.IO) {
        val la = round2(lat); val lo = round2(lon)
        var places: List<Place> = emptyList()
        var reached = false
        for (radius in RADII_M) {
            val data = mirrors.firstNotNullOfOrNull { url -> runCatching { post(url, NearbyHelp.overpassQuery(la, lo, radius)) }.getOrNull() }
                ?: break
            reached = true
            places = NearbyHelp.parseOverpass(data, la, lo)
            if (places.count { it.dial != null } >= 3) break
        }
        if (!reached) return@withContext ServerResult.Failed("could not reach the map service")
        val top = places.take(8)
        ServerResult.Ok(Nearby(top, unavailable = false, note = NOTE, best = NearbyHelp.pickBest(top)))
    }

    private fun post(url: String, query: String): JsonObject =
        http.newCall(Request.Builder().url(url).header("User-Agent", "SushrutAI/1.0 (health app)")
            .post(FormBody.Builder().add("data", query).build()).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            Json.parseToJsonElement(r.body!!.string()).jsonObject
        }

    companion object {
        val MIRRORS = listOf("https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter")
        val RADII_M = listOf(5000, 15000, 40000)
        const val NOTE = "From OpenStreetMap; phone numbers can be missing or out of date. 108 / 112 always work."
        private val defaultClient by lazy {
            OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build()
        }
        fun round2(x: Double) = String.format(Locale.ROOT, "%.2f", x).toDouble()
    }
}

/**
 * The last nearby list, kept on the phone (encrypted) so the emergency screen has a number to call at once,
 * even with no signal; and the numbers this person said did not connect, so they never get the big button again
 * on this phone. Only rounded (~1 km) coordinates are in the list.
 */
@Singleton
class NearbyStore @Inject constructor(@ApplicationContext ctx: Context, private val cipher: TextCipher) {
    private val file = File(ctx.filesDir, "nearby.enc")
    private val deadFile = File(ctx.filesDir, "nearby_dead.enc")

    @Synchronized fun save(n: Nearby, now: Long = System.currentTimeMillis()) {
        runCatching { file.writeText(cipher.enc(NearbyCodec.encode(n.copy(savedAt = now)).toString())) }
    }

    @Synchronized fun load(): Nearby? = runCatching {
        if (!file.exists()) null else NearbyCodec.decode(Json.parseToJsonElement(cipher.dec(file.readText())).jsonObject)
    }.getOrNull()?.let(::withDeadMarked)

    /** Numbers this person said did not connect. */
    @Synchronized fun dead(): Set<String> = runCatching {
        if (!deadFile.exists()) emptySet() else cipher.dec(deadFile.readText()).split("\n").filter { it.isNotBlank() }.toSet()
    }.getOrDefault(emptySet())

    @Synchronized fun markDead(dial: String, dead: Boolean) {
        val now = if (dead) dead() + dial else dead() - dial
        runCatching { deadFile.writeText(cipher.enc(now.joinToString("\n"))) }
    }

    /** Takes the big button away from numbers this person already said did not connect. */
    fun withDeadMarked(n: Nearby): Nearby {
        val dead = dead()
        if (dead.isEmpty()) return n
        val places = n.places.map { if (it.dial in dead) it.copy(reportedDead = true) else it }
        return n.copy(places = places, best = if (n.best?.dial in dead) NearbyHelp.pickBest(places) else n.best)
    }
}

/** The kept list is stored in the server's own JSON shape, so one parser reads both. */
object NearbyCodec {
    fun encode(n: Nearby): JsonObject = buildJsonObject {
        put("places", buildJsonArray { n.places.forEach { add(place(it)) } })
        n.best?.let { put("best", place(it)) }
        put("unavailable", n.unavailable)
        put("note", n.note)
        n.savedAt?.let { put("saved_at", it) }
    }

    fun decode(o: JsonObject): Nearby {
        val n = ServerParsing.nearby(o)
        val saved = (o["saved_at"] as? JsonPrimitive)?.longOrNull
        // keep the stored "best" even when it is absent (null means no button was shown)
        return n.copy(best = if ("best" in o) n.best else null, savedAt = saved)
    }

    private fun place(p: Place) = buildJsonObject {
        put("name", p.name); put("kind", p.kind); put("phone", p.phone); put("dial", p.dial)
        put("lat", p.lat); put("lon", p.lon); put("distance_km", p.distanceKm); put("emergency_dept", p.emergencyDept)
        put("address", p.address); put("source", p.source); put("checked", p.checked); put("checked_on", p.checkedOn)
        put("reported_dead", p.reportedDead)
    }

}

/** For callers without OkHttp on their classpath (the app module): [DirectNearby] with its default client. */
suspend fun findNearbyDirect(lat: Double, lon: Double): ServerResult<Nearby> = DirectNearby().find(lat, lon)
