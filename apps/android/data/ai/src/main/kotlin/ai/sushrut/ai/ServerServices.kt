package ai.sushrut.ai

import ai.sushrut.clinical.NearbyHelp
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

/** A hospital, clinic or ambulance station near the person (OpenStreetMap; numbers checked as in NearbyHelp). */
typealias Place = ai.sushrut.clinical.NearbyHelp.Place

/**
 * Places near the person, nearest help first. [best] is the place for the big "call nearest" button, or null when
 * nothing dialable is close (then 108 goes first). [savedAt] is set when this is the list kept from an earlier lookup.
 */
data class Nearby(
    val places: List<Place>,
    val unavailable: Boolean,
    val note: String,
    val best: Place? = null,
    val savedAt: Long? = null,
)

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

    fun place(p: JsonObject): Place {
        val phone = p.s("phone").ifBlank { null }
        // an older server sends no "dial": check the number here the same way
        val dial = p.s("dial").ifBlank { null } ?: NearbyHelp.firstDialable(phone)
        return Place(p.s("name"), p.s("kind").ifBlank { "hospital" }, phone, dial, p.d("lat") ?: 0.0, p.d("lon") ?: 0.0,
            p.d("distance_km") ?: 0.0, p.b("emergency_dept"), p.s("address").ifBlank { null }, p.s("source").ifBlank { "openstreetmap" },
            checked = p.b("checked"), checkedOn = p.s("checked_on").ifBlank { null }, reportedDead = p.b("reported_dead"))
    }

    fun nearby(o: JsonObject): Nearby {
        val places = o.objs("places").map(::place).filter { it.name.isNotBlank() }
        val best = (o["best"] as? JsonObject)?.let(::place)?.takeIf { it.name.isNotBlank() && it.dial != null }
            ?: if ("best" in o) null else NearbyHelp.pickBest(places)  // an older server has no "best": pick it here
        return Nearby(places, o.b("unavailable"), o.s("note"), best)
    }
}

/** The price of a prescribed medicine and, where one costs less, the cheapest with the same salts and strength. */
data class MedicinePrice(val product: Medicine, val cheaper: Medicine?)

/** Prices beside a prescription (pure, unit-tested). Same rules as the server's readout (app/clinical/readout.py):
 *  a course is costed only for tablets and capsules, at one unit a dose, for the days written. */
object Pricing {
    private val units = setOf("tablet", "capsule")

    fun of(alt: MedicineAlternatives): MedicinePrice? {
        val product = alt.product ?: return null
        val cheaper = alt.alternatives.filter { it.id != product.id && it.perUnit != null }
            .filter { product.perUnit == null || it.perUnit!! < product.perUnit }
            .minByOrNull { it.perUnit!! }
        return MedicinePrice(product, cheaper)
    }

    /** What the whole course costs: per unit × units a day × days; null when any part is unknown. */
    fun course(perUnit: Double?, perDay: Double?, days: Int?, form: String): Double? {
        if (perUnit == null || perDay == null || days == null || days <= 0) return null
        if (units.none { form.lowercase().startsWith(it) }) return null
        return perUnit * perDay * days
    }
}
