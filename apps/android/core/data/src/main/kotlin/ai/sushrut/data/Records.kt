package ai.sushrut.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

// ------------------------------------------------------------------------------------------------ models
@Serializable
data class RxMedicine(
    val name: String,
    val strength: String = "",
    val form: String = "",
    val frequency: String = "",          // as written: "1-0-1", "BD", "twice a day"
    val timing: String = "",             // before / after food …
    val durationDays: Int? = null,
    val instructions: String = "",
    val unsure: Boolean = false,         // the reader could not read it confidently
    // medicine matcher (domain/clinical MedicineMatcher): "" = not checked, accept | confirm | unknown | picked | declined
    val matchBand: String = "",
    val matchedName: String = "",        // the catalogue medicine it is linked to (accept, or the person's pick)
    val choices: List<String> = emptyList(),   // up to three catalogue names to pick from (confirm)
    val otherReadings: List<String> = emptyList(),   // the reader's other spellings of an unclear name
    val productId: String = "",          // the catalogue product it is linked to (prices come from it)
    val salts: String = "",              // what it contains: "Metformin 500 mg" ("" = not known)
    val choiceIds: List<String> = emptyList(),     // ids and salts of [choices], in the same order
    val choiceSalts: List<String> = emptyList(),
    val slots: List<String> = emptyList(),         // times of day the person set (Dosing.Slot keys); empty = as written
    val meal: String? = null,            // before | after | with | empty, as the person set it; null = as written
)

@Serializable
data class PrescriptionReading(
    val doctor: String = "",
    val date: String = "",
    val medicines: List<RxMedicine> = emptyList(),
    val diagnosis: List<String> = emptyList(),
    val tests: List<String> = emptyList(),
    val advice: List<String> = emptyList(),
    val alerts: List<String> = emptyList(),
)

@Serializable
data class LabValue(
    val test: String,
    val value: String,
    val unit: String = "",
    val refLow: Double? = null,
    val refHigh: Double? = null,
    val refText: String = "",
    val flag: String? = null,            // H | L | null (normal or unknown)
    val check: String = "",              // a reading to look at again: implausible | unit | indices | differential
)

@Serializable
data class LabReading(val lab: String = "", val date: String = "", val results: List<LabValue> = emptyList()) {
    val abnormal: List<LabValue> get() = results.filter { it.flag == "H" || it.flag == "L" }
}

/** One finding on a medical image, as shown: only those the reader is sure enough of (see DocumentParsing.findings). */
@Serializable
data class ImageFinding(
    val text: String,                    // in plain words
    val label: String = "",              // the radiology term
    val location: String = "",
    val category: String = "other",
    val confidence: Int = 0,             // 0-100
    val band: String = "possible",       // possible | likely
    val urgent: Boolean = false,
    val box: List<Int>? = null,          // [ymin, xmin, ymax, xmax], 0-1000 on the image
)

@Serializable
data class ImageReading(
    val modality: String = "other",      // chest_xray | other_xray | ct | mri | ultrasound | skin | …
    val bodyPart: String = "",
    val view: String = "",
    val quality: String = "good",        // good | limited | poor
    val summary: String = "",
    val findings: List<ImageFinding> = emptyList(),
    val supported: Boolean = true,       // false: a document or ordinary photo, not a medical image
)

/** One saved reading. [source]: gemini | server. */
@Serializable
data class HealthRecord(
    val kind: String,                    // prescription | lab | xray
    val source: String,
    val prescription: PrescriptionReading? = null,
    val lab: LabReading? = null,
    val image: ImageReading? = null,
)

data class SavedRecord(val id: Long, val at: Long, val record: HealthRecord)

// ------------------------------------------------------------------------------------------------ reading rules
object Readings {
    private val num = Regex("""-?\d+(?:[.,]\d+)?""")

    /** First number in a lab value ("12.5", "<0.5", "1,200" and Indian "1,50,000" grouping; "12,5" is a decimal comma). */
    fun number(s: String): Double? =
        num.find(s.replace(Regex("""(?<=\d),(?=\d{2,3}(?:\D|$))"""), ""))?.value?.replace(',', '.')?.toDoubleOrNull()

    /** H / L from the printed range when the reader did not flag it; keeps an explicit flag. */
    fun flag(v: LabValue): String? {
        v.flag?.uppercase()?.takeIf { it == "H" || it == "L" }?.let { return it }
        val x = number(v.value) ?: return null
        if (v.refHigh != null && x > v.refHigh) return "H"
        if (v.refLow != null && x < v.refLow) return "L"
        return null
    }

    /** "13.0 - 17.0", "<200", "> 40", "3.5–5.0" → low/high. */
    fun range(text: String): Pair<Double?, Double?> {
        val t = text.trim().replace(Regex("""(?<=\d),(?=\d{2,3}(?:\D|$))"""), "")   // "1,50,000 - 4,50,000"
        Regex("""(-?\d+(?:\.\d+)?)\s*(?:-|–|to)\s*(-?\d+(?:\.\d+)?)""").find(t)?.let { return it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
        Regex("""(?:<|≤|upto|up to|less than)\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(t)?.let { return null to it.groupValues[1].toDouble() }
        Regex("""(?:>|≥|more than|above)\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(t)?.let { return it.groupValues[1].toDouble() to null }
        return null to null
    }

    fun normalise(r: LabReading): LabReading = r.copy(results = r.results.filter { it.test.isNotBlank() }.map { v ->
        val (lo, hi) = if (v.refLow == null && v.refHigh == null) range(v.refText) else v.refLow to v.refHigh
        v.copy(refLow = lo, refHigh = hi).let { it.copy(flag = flag(it)) }
    })

    /**
     * Suggested reminder times for how a prescription is written. Indian prescriptions usually write
     * morning-noon-night as "1-0-1"; Latin abbreviations (OD, BD, TDS, QID, HS) and plain words also appear.
     * Returns empty when it can't tell (then the person picks the times).
     */
    fun times(frequency: String): List<LocalTime> {
        val f = frequency.lowercase().trim()
        val m = LocalTime.of(8, 0); val a = LocalTime.of(14, 0); val e = LocalTime.of(20, 0); val n = LocalTime.of(22, 0)
        Regex("""^\s*([0-9½]+)\s*[-–x×]\s*([0-9½]+)\s*[-–x×]\s*([0-9½]+)(?:\s*[-–x×]\s*([0-9½]+))?""").find(f)?.let { g ->
            val parts = g.groupValues.drop(1).filter { it.isNotEmpty() }
            val slots = if (parts.size == 4) listOf(m, a, e, n) else listOf(m, a, e)
            return slots.filterIndexed { i, _ -> parts[i] != "0" }
        }
        return when {
            Regex("""\b(qid|qds|four times|4 times)\b""").containsMatchIn(f) -> listOf(m, LocalTime.of(12, 0), LocalTime.of(16, 0), e)
            Regex("""\b(tds|tid|thrice|three times|3 times)\b""").containsMatchIn(f) -> listOf(m, a, e)
            Regex("""\b(bd|bid|twice|two times|2 times)\b""").containsMatchIn(f) -> listOf(m, e)
            Regex("""\b(hs|at bedtime|bedtime|at night|night)\b""").containsMatchIn(f) -> listOf(n)
            Regex("""\b(od|qd|once|daily|every morning|morning)\b""").containsMatchIn(f) -> listOf(m)
            else -> emptyList()
        }
    }

    /** Medicines that may contain something the person is allergic to (simple name match — a pharmacist confirms). */
    fun allergyAlerts(p: PrescriptionReading, allergies: List<String>): List<Pair<String, String>> =
        p.medicines.flatMap { med -> allergies.filter { a -> a.length >= 3 && (med.name.contains(a, true) || a.contains(med.name, true)) }.map { med.name to it } }
}

// ------------------------------------------------------------------------------------------------ repository
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class RecordRepository @Inject constructor(private val db: SushrutDatabase, private val cipher: TextCipher, private val settings: SettingsRepository) {
    private val dao get() = db.records()

    val records: Flow<List<SavedRecord>> = settings.activeMember.flatMapLatest { dao.observe(it) }.map { rows -> rows.mapNotNull(::toSaved) }

    private fun toSaved(e: RecordEntity) = runCatching { SavedRecord(e.id, e.at, json.decodeFromString<HealthRecord>(cipher.dec(e.payloadEnc))) }.getOrNull()

    suspend fun forMember(member: String): List<SavedRecord> = dao.all(member).mapNotNull(::toSaved)
    suspend fun get(id: Long): SavedRecord? = dao.get(id)?.let(::toSaved)

    suspend fun save(r: HealthRecord): Long =
        dao.insert(RecordEntity(memberId = settings.activeMember.first(), kind = r.kind, at = System.currentTimeMillis(),
            payloadEnc = cipher.enc(json.encodeToString(r))))

    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun deleteAll() = dao.deleteAll()
}
