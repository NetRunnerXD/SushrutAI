package ai.sushrut.data

import ai.sushrut.conversation.ConsultationSummary
import ai.sushrut.conversation.SymptomChip
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class FhirBundleTest {
    private val person = FhirPerson(
        id = SELF,
        profile = Profile(name = "Asha", sex = "female", dob = "1990-02-03", conditions = listOf("Diabetes"),
            allergies = listOf("Penicillin"), medications = listOf("Metformin"), emergencyContact = EmergencyContact("Ravi", "+91 98")),
        consultations = listOf(ConsultationListItem("c1", 1_700_000_000_000, 1_700_000_600_000, false,
            ConsultationSummary(listOf(SymptomChip("fever", "Fever")), "General Physician", null, null, emptyList(), false, 2, "Fever <3 days"))),
        checkins = listOf(Checkin(1, LocalDate.of(2026, 1, 2), 1_700_000_000_000, CheckinDetails(2, temperatureF = 100.4, systolic = 130, diastolic = 85))),
        vaccinesDone = listOf("BCG" to LocalDate.of(1990, 2, 3)),
    )

    private fun resources(b: JsonObject) = b["entry"]!!.jsonArray.map { it.jsonObject["resource"]!!.jsonObject }
    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun `bundle has every resource type`() {
        val b = FhirBundle.build(listOf(person), Instant.EPOCH)
        assertEquals("Bundle", b.str("resourceType")); assertEquals("collection", b.str("type"))
        val types = resources(b).map { it.str("resourceType") }
        assertEquals(listOf("Patient", "Condition", "AllergyIntolerance", "MedicationStatement", "Encounter", "Observation", "Observation", "Immunization"), types)
    }

    @Test fun `vitals use LOINC and UCUM`() {
        val obs = resources(FhirBundle.build(listOf(person))).filter { it.str("resourceType") == "Observation" }
        val temp = obs.first()
        assertEquals("8310-5", temp["code"]!!.jsonObject["coding"]!!.jsonArray[0].jsonObject.str("code"))
        assertEquals("[degF]", temp["valueQuantity"]!!.jsonObject.str("code"))
        val bp = obs[1]
        assertEquals("85354-9", bp["code"]!!.jsonObject["coding"]!!.jsonArray[0].jsonObject.str("code"))
        assertEquals(2, bp["component"]!!.jsonArray.size)
    }

    @Test fun `references point at the patient and html is escaped`() {
        val rs = resources(FhirBundle.build(listOf(person)))
        val pid = "urn:uuid:" + rs.first().str("id")
        rs.drop(1).forEach { r ->
            val subject = (r["subject"] ?: r["patient"])!!.jsonObject.str("reference")
            assertEquals(pid, subject)
        }
        val enc = rs.first { it.str("resourceType") == "Encounter" }
        assertTrue(enc["text"]!!.jsonObject.str("div").contains("Fever &lt;3 days"))
        assertEquals("1990-02-03", rs.first().str("birthDate"))
    }
}
