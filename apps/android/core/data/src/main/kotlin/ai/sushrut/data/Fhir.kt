package ai.sushrut.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** What one person's FHIR export is built from (pure data — no database, so it can be unit-tested). */
data class FhirPerson(
    val id: String,
    val profile: Profile,
    val consultations: List<ConsultationListItem>,
    val checkins: List<Checkin>,
    val vaccinesDone: List<Pair<String, LocalDate>>,   // title, date
    val records: List<SavedRecord> = emptyList(),
)

/**
 * FHIR R4 "collection" Bundle: Patient, Condition, AllergyIntolerance, MedicationStatement, Encounter,
 * Observation (vital signs with LOINC codes) and Immunization — readable by hospital systems and ABDM-style apps.
 * Everything is marked as patient-reported; nothing here is a clinician's diagnosis.
 */
object FhirBundle {
    private const val LOINC = "http://loinc.org"
    private const val UCUM = "http://unitsofmeasure.org"

    fun build(people: List<FhirPerson>, now: Instant = Instant.now()): JsonObject = buildJsonObject {
        put("resourceType", "Bundle")
        put("type", "collection")
        put("timestamp", now.toString())
        putJsonArray("entry") { people.forEach { p -> resources(p).forEach { r -> addJsonObject { put("fullUrl", "urn:uuid:${r.first}"); put("resource", r.second) } } } }
    }

    fun json(people: List<FhirPerson>, now: Instant = Instant.now()): String =
        Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), build(people, now))

    private fun ref(patient: String) = buildJsonObject { put("reference", "urn:uuid:$patient") }
    private fun text(t: String) = buildJsonObject { put("text", t) }

    private fun resources(p: FhirPerson): List<Pair<String, JsonObject>> {
        val pid = "patient-${p.id}"
        val out = mutableListOf<Pair<String, JsonObject>>()
        val pr = p.profile
        out += pid to buildJsonObject {
            put("resourceType", "Patient"); put("id", pid)
            if (pr.name.isNotBlank()) putJsonArray("name") { addJsonObject { put("text", pr.name) } }
            when (pr.sex) { "female" -> put("gender", "female"); "male" -> put("gender", "male"); "other" -> put("gender", "other") }
            pr.dob?.let { put("birthDate", it) }
            if (pr.emergencyContact.phone.isNotBlank()) putJsonArray("contact") {
                addJsonObject {
                    put("name", text(pr.emergencyContact.name.ifBlank { "Emergency contact" }))
                    putJsonArray("telecom") { addJsonObject { put("system", "phone"); put("value", pr.emergencyContact.phone) } }
                }
            }
        }
        fun add(type: String, idx: Int, body: JsonObjectBuilder.() -> Unit) {
            val id = "$type-${p.id}-$idx".lowercase()
            out += id to buildJsonObject { put("resourceType", type); put("id", id); put("subject", ref(pid)); body() }
        }
        pr.conditions.forEachIndexed { i, c -> add("Condition", i) { put("code", text(c)); put("verificationStatus", coded("http://terminology.hl7.org/CodeSystem/condition-ver-status", "provisional")) } }
        pr.allergies.forEachIndexed { i, a ->
            val id = "allergyintolerance-${p.id}-$i"
            out += id to buildJsonObject { put("resourceType", "AllergyIntolerance"); put("id", id); put("patient", ref(pid)); put("code", text(a)) }
        }
        pr.medications.forEachIndexed { i, m -> add("MedicationStatement", i) { put("status", "active"); put("medicationCodeableConcept", text(m)) } }
        p.consultations.forEachIndexed { i, c ->
            add("Encounter", i) {
                put("status", if (c.endedAt != null) "finished" else "in-progress")
                put("class", buildJsonObject { put("system", "http://terminology.hl7.org/CodeSystem/v3-ActCode"); put("code", "VR"); put("display", "virtual") })
                putJsonObject("period") { put("start", Instant.ofEpochMilli(c.startedAt).toString()); c.endedAt?.let { put("end", Instant.ofEpochMilli(it).toString()) } }
                val s = c.summary
                if (s != null) {
                    if (s.symptoms.isNotEmpty()) putJsonArray("reasonCode") { s.symptoms.forEach { add(text(it.label)) } }
                    if (s.text.isNotBlank()) put("text", buildJsonObject { put("status", "generated"); put("div", "<div xmlns=\"http://www.w3.org/1999/xhtml\">${escape(s.text)}</div>") })
                }
            }
        }
        var o = 0
        p.checkins.forEach { ch ->
            val time = Instant.ofEpochMilli(ch.at).toString()
            val d = ch.details
            fun vital(code: String, display: String, value: Number, unit: String, ucum: String) = add("Observation", o++) {
                put("status", "final"); put("category", vitalCategory()); put("code", loinc(code, display)); put("effectiveDateTime", time)
                putJsonObject("valueQuantity") { put("value", value); put("unit", unit); put("system", UCUM); put("code", ucum) }
            }
            d.temperatureF?.let { vital("8310-5", "Body temperature", it, "°F", "[degF]") }
            d.weightKg?.let { vital("29463-7", "Body weight", it, "kg", "kg") }
            d.sugarMgDl?.let { vital("2339-0", "Glucose [Mass/volume] in Blood", it, "mg/dL", "mg/dL") }
            if (d.systolic != null && d.diastolic != null) add("Observation", o++) {
                put("status", "final"); put("category", vitalCategory()); put("code", loinc("85354-9", "Blood pressure panel")); put("effectiveDateTime", time)
                putJsonArray("component") {
                    listOf(Triple("8480-6", "Systolic blood pressure", d.systolic), Triple("8462-4", "Diastolic blood pressure", d.diastolic)).forEach { (code, disp, v) ->
                        addJsonObject {
                            put("code", loinc(code, disp))
                            putJsonObject("valueQuantity") { put("value", v); put("unit", "mmHg"); put("system", UCUM); put("code", "mm[Hg]") }
                        }
                    }
                }
            }
        }
        var med = pr.medications.size
        p.records.forEach { r ->
            val time = Instant.ofEpochMilli(r.at).toString()
            r.record.lab?.results?.forEach { v ->
                add("Observation", o++) {
                    put("status", "preliminary")   // read from a photo, checked by the person, not by the lab
                    put("category", buildJsonArray { add(buildJsonObject { putJsonArray("coding") { addJsonObject {
                        put("system", "http://terminology.hl7.org/CodeSystem/observation-category"); put("code", "laboratory") } } }) })
                    put("code", text(v.test)); put("effectiveDateTime", time)
                    val n = Readings.number(v.value)
                    if (n != null && v.unit.isNotBlank()) putJsonObject("valueQuantity") { put("value", n); put("unit", v.unit) }
                    else put("valueString", listOf(v.value, v.unit).filter { it.isNotBlank() }.joinToString(" "))
                    if (v.refLow != null || v.refHigh != null) putJsonArray("referenceRange") { addJsonObject {
                        v.refLow?.let { lo -> putJsonObject("low") { put("value", lo) } }; v.refHigh?.let { hi -> putJsonObject("high") { put("value", hi) } } } }
                    v.flag?.let { f -> putJsonArray("interpretation") { addJsonObject { putJsonArray("coding") { addJsonObject {
                        put("system", "http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation"); put("code", f) } } } } }
                }
            }
            r.record.prescription?.medicines?.forEach { m ->
                add("MedicationStatement", med++) {
                    put("status", "active"); put("medicationCodeableConcept", text(listOf(m.name, m.strength).filter { it.isNotBlank() }.joinToString(" ")))
                    put("dateAsserted", time)
                    if (m.frequency.isNotBlank()) putJsonArray("dosage") { addJsonObject { put("text", listOf(m.frequency, m.timing).filter { it.isNotBlank() }.joinToString(" ")) } }
                }
            }
        }
        p.vaccinesDone.forEachIndexed { i, (title, day) ->
            val id = "immunization-${p.id}-$i"
            out += id to buildJsonObject {
                put("resourceType", "Immunization"); put("id", id); put("status", "completed"); put("patient", ref(pid))
                put("vaccineCode", text(title)); put("occurrenceDateTime", day.toString()); put("primarySource", false)
            }
        }
        return out
    }

    private fun coded(system: String, code: String) = buildJsonObject { putJsonArray("coding") { addJsonObject { put("system", system); put("code", code) } } }
    private fun loinc(code: String, display: String) = buildJsonObject {
        putJsonArray("coding") { addJsonObject { put("system", LOINC); put("code", code); put("display", display) } }; put("text", display)
    }
    private fun vitalCategory(): JsonArray = buildJsonArray {
        add(buildJsonObject { putJsonArray("coding") { addJsonObject { put("system", "http://terminology.hl7.org/CodeSystem/observation-category"); put("code", "vital-signs") } } })
    }
    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

/** Reads every person on the phone and builds the FHIR export (Settings → Export health record). */
@Singleton
class FhirExporter @Inject constructor(
    private val db: SushrutDatabase,
    private val cipher: TextCipher,
    private val consultations: ConsultationRepository,
    private val checkins: CheckinRepository,
    private val records: RecordRepository,
) {
    suspend fun export(vaccineTitle: (String) -> String?): String {
        val people = db.membersWithSelf(cipher).map { m ->
            val p = runCatching { json.decodeFromString<Profile>(cipher.dec(m.payloadEnc)) }.getOrDefault(Profile())
            FhirPerson(m.id, p, consultations.forMember(m.id).map { it.item }, checkins.forMember(m.id),
                db.care().all(m.id).mapNotNull { d -> vaccineTitle(d.code)?.let { it to LocalDate.parse(d.doneOn) } }, records.forMember(m.id))
        }
        return FhirBundle.json(people)
    }
}

