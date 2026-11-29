package ai.sushrut.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** A medicine from the server's catalogue (CDSCO / NPPA / Jan Aushadhi data). */
data class Medicine(
    val id: String,
    val name: String,
    val manufacturer: String,
    val composition: String,
    val form: String,
    val pack: String,
    val mrp: Double?,
    val perUnit: Double?,
    val janAushadhi: Boolean,
    val priceSource: String?,
)

data class MedicineAlternatives(
    val product: Medicine?,
    val alternatives: List<Medicine>,
    val warnings: List<String>,
    val narrowTherapeutic: List<String>,
)

/** A hospital or clinic near the person (OpenStreetMap, via the server). */
data class Place(
    val name: String,
    val kind: String,
    val phone: String?,
    val lat: Double,
    val lon: Double,
    val distanceKm: Double?,
    val emergencyDept: Boolean,
    val address: String?,
)

data class Nearby(val places: List<Place>, val unavailable: Boolean, val note: String)

sealed interface ServerResult<out T> {
    data class Ok<T>(val value: T) : ServerResult<T>
    data class Failed(val detail: String) : ServerResult<Nothing>
}

/** JSON → models for the catalogue and nearby endpoints (pure, unit-tested). */
object ServerParsing {
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.content != "null" }?.content.orEmpty()
    private fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.objs(k: String) = (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

    /** 650.0 → "650", 2.5 → "2.5". */
    fun num(s: String): String = s.toDoubleOrNull()?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: s

    private val FORMS = mapOf("TAB" to "tablet", "CAP" to "capsule", "SYP" to "syrup", "SUSP" to "suspension", "INJ" to "injection",
        "DROPS" to "drops", "OINT" to "ointment", "CREAM" to "cream", "GEL" to "gel", "INH" to "inhaler", "SACHET" to "sachet")

    /** `composition` is a list of {generic, strength, unit, per} or a string. */
    private fun composition(o: JsonObject): String = when (val c = o["composition"]) {
        is JsonArray -> c.mapNotNull { e ->
            (e as? JsonObject)?.let { i ->
                val generic = i.s("generic").replaceFirstChar { it.uppercase() }
                val strength = listOf(num(i.s("strength")), i.s("unit")).filter(String::isNotBlank).joinToString(" ")
                listOf(generic, strength + (i.s("per").takeIf { it.isNotBlank() }?.let { "/$it" } ?: "")).filter(String::isNotBlank).joinToString(" ")
            } ?: (e as? JsonPrimitive)?.content
        }.filter { it.isNotBlank() }.joinToString(" + ")
        is JsonPrimitive -> c.content.takeIf { it != "null" }.orEmpty()
        else -> ""
    }

    fun medicine(o: JsonObject): Medicine {
        val price = o["price"] as? JsonObject
        val form = o.s("form").let { FORMS[it.uppercase()] ?: it.lowercase() }
        val unit = o.s("pack_unit").let { if (it == "units") (if (form.isNotBlank()) form + "s" else "") else it }
        return Medicine(o.s("id"), o.s("name"), o.s("manufacturer"), composition(o), form,
            listOf(num(o.s("pack_size")), unit).filter { it.isNotBlank() }.joinToString(" "),
            price?.d("mrp_inr"), price?.d("per_unit_inr"), o.b("is_janaushadhi"), price?.s("source")?.ifBlank { null })
    }

    fun search(o: JsonObject): List<Medicine> = o.objs("results").map(::medicine)

    fun alternatives(o: JsonObject) = MedicineAlternatives(
        product = (o["product"] as? JsonObject)?.let(::medicine),
        alternatives = o.objs("alternatives").map(::medicine).sortedWith(compareBy({ it.perUnit == null }, { it.perUnit ?: 0.0 })),
        warnings = ((o["warnings"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content ?: (it as? JsonObject)?.s("text") }.orEmpty() +
            o.objs("banned_fdc").map { it.s("description").ifBlank { it.s("status_note") } }).filter { it.isNotBlank() },
        narrowTherapeutic = (o["nti"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty(),
    )

    fun nearby(o: JsonObject) = Nearby(
        places = o.objs("places").map { p ->
            Place(p.s("name"), p.s("kind"), p.s("phone").ifBlank { null }, p.d("lat") ?: 0.0, p.d("lon") ?: 0.0, p.d("distance_km"),
                p.b("emergency_dept"), p.s("address").ifBlank { null })
        }.filter { it.name.isNotBlank() },
        unavailable = o.b("unavailable"),
        note = o.s("note"),
    )
}
