package ai.sushrut.clinical

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The nearest help to call in an emergency: OpenStreetMap places, their phone numbers checked for a shape an Indian
 * mobile can dial, and the one place for the big "call nearest" button. Same rules as the server
 * (services/api/app/emergency_help.py); both are held to golden/nearby.jsonl.
 */
object NearbyHelp {
    const val BEST_MAX_KM = 25.0
    private const val AMBULANCE_HEAD_START_KM = 1.0
    private const val EMERGENCY_DEPT_HEAD_START_KM = 1.0
    const val DEAD_MIN_REPORTS = 3
    val NATIONAL = setOf("108", "112", "102", "14416")

    data class Place(
        val name: String,
        val kind: String,            // hospital | clinic | ambulance
        val phone: String?,          // as written on the map
        val dial: String?,           // what the dialler gets; null when it can't be dialled as written
        val lat: Double,
        val lon: Double,
        val distanceKm: Double,
        val emergencyDept: Boolean,
        val address: String?,
        val source: String = "openstreetmap",
        val checked: Boolean = false,
        val checkedOn: String? = null,
        val reportedDead: Boolean = false,
    )

    fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * 6371.0 * asin(sqrt(a))
    }

    private val EXT = Regex("""(ext\.?|extn\.?|x)\s*\d+\s*$""", RegexOption.IGNORE_CASE)
    private val SPLIT = Regex("""[;,/]|\bor\b""", RegexOption.IGNORE_CASE)

    /** One phone value as a number a phone in India can dial, or null when it can't be dialled as written. */
    fun dialable(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val s = EXT.replace(raw.trim(), "")
        val plus = s.startsWith("+")
        val d = s.filter { it in '0'..'9' }
        if (d.isEmpty() || d.toSet().size == 1) return null
        val rest = when {
            plus -> if (!d.startsWith("91")) return if (d.length in 8..15) "+$d" else null else d.substring(2)
            d.startsWith("0091") -> d.substring(4)
            d.length == 12 && d.startsWith("91") -> d.substring(2)
            d.startsWith("0") -> d.substring(1)
            else -> d
        }
        if ((rest.startsWith("1800") || rest.startsWith("1860")) && rest.length in 10..11) return rest
        if (rest.length in 3..5 && rest[0] == '1' && !plus) return rest
        if (rest.length == 10 && rest[0] != '0' && rest.toSet().size > 1) return "+91$rest"
        return null
    }

    /** The first dialable number in a tag that may hold several ("a; b", "a, b", "a / b"). */
    fun firstDialable(raw: String?): String? = SPLIT.split(raw.orEmpty()).firstNotNullOfOrNull { dialable(it) }

    private val PHONE_TAGS = listOf("emergency:phone", "phone", "contact:phone", "contact:mobile", "mobile")

    /** (text as tagged, dialable number): the first tag with a dialable number wins, otherwise the first text. */
    fun phoneOf(tags: Map<String, String>): Pair<String?, String?> {
        var shown: String? = null
        for (k in PHONE_TAGS) {
            val v = tags[k]?.takeIf { it.isNotBlank() } ?: continue
            val first = v.split(";")[0].trim()
            if (shown == null) shown = first
            firstDialable(v)?.let { return first to it }
        }
        return shown to null
    }

    fun score(p: Place): Double = p.distanceKm - (if (p.kind == "ambulance") AMBULANCE_HEAD_START_KM else 0.0) -
        (if (p.emergencyDept) EMERGENCY_DEPT_HEAD_START_KM else 0.0)

    /** Python's round(x, 1) for the distances shown (half to even on the decimal value). */
    private fun round1(x: Double): Double = java.math.BigDecimal(x).setScale(1, java.math.RoundingMode.HALF_EVEN).toDouble()

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull

    /** Places from an Overpass answer, best first. */
    fun parseOverpass(data: JsonObject, lat: Double, lon: Double): List<Place> {
        val out = mutableListOf<Place>()
        val seen = HashSet<Any>()
        for (el in (data["elements"] as? JsonArray).orEmpty()) {
            val e = el as? JsonObject ?: continue
            val tags = (e["tags"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }?.toMap().orEmpty()
            val center = e["center"] as? JsonObject
            val la = e.num("lat") ?: center?.num("lat") ?: continue
            val lo = e.num("lon") ?: center?.num("lon") ?: continue
            val kind = when { tags["emergency"] == "ambulance_station" -> "ambulance"; tags["amenity"] == "clinic" -> "clinic"; else -> "hospital" }
            var name = (tags["name:en"] ?: tags["name"] ?: "").trim()
            if (name.isEmpty()) { if (kind != "ambulance") continue; name = "Ambulance station" }
            val key: Any = if (kind == "ambulance") Triple(name.lowercase(), Math.round(la * 100), Math.round(lo * 100)) else name.lowercase()
            if (!seen.add(key)) continue
            val (shown, dial) = phoneOf(tags)
            out += Place(name, kind, shown, dial, la, lo, round1(km(lat, lon, la, lo)), tags["emergency"] == "yes",
                listOfNotNull(tags["addr:street"], tags["addr:city"]).joinToString(", ").ifBlank { null })
        }
        return out.sortedWith(compareBy<Place>({ score(it) }, { it.dial == null }))
    }

    /** reports: dialled number to (people who said it did not connect, people who said it did). */
    fun markReports(places: List<Place>, reports: Map<String, Pair<Int, Int>>): List<Place> = places.map { p ->
        val (fails, oks) = reports[p.dial.orEmpty()] ?: (0 to 0)
        p.copy(reportedDead = fails >= DEAD_MIN_REPORTS && fails > oks)
    }

    /** The one place for the big button, or null (then 108 goes first). */
    fun pickBest(places: List<Place>): Place? = places
        .filter { it.dial != null && !it.reportedDead && it.distanceKm <= BEST_MAX_KM && it.dial !in NATIONAL }
        .minByOrNull(::score)

    fun overpassQuery(lat: Double, lon: Double, radius: Int): String {
        val around = "(around:$radius,$lat,$lon)"
        return "[out:json][timeout:8];(nwr[\"amenity\"=\"hospital\"]$around;nwr[\"healthcare\"=\"hospital\"]$around;" +
            "nwr[\"amenity\"=\"clinic\"][\"emergency\"=\"yes\"]$around;nwr[\"emergency\"=\"ambulance_station\"]$around;);out center tags 60;"
    }
}
