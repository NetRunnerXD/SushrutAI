package ai.sushrut.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class ReadingsTest {
    private fun t(vararg hm: Int) = hm.toList().chunked(2).map { LocalTime.of(it[0], it[1]) }

    @Test fun `indian dose patterns`() {
        assertEquals(t(8, 0, 20, 0), Readings.times("1-0-1"))
        assertEquals(t(8, 0), Readings.times("1 - 0 - 0 after food"))
        assertEquals(t(8, 0, 14, 0, 20, 0), Readings.times("1-1-1"))
        assertEquals(t(20, 0), Readings.times("0-0-1"))
        assertEquals(t(8, 0, 22, 0), Readings.times("1-0-0-1"))
        assertEquals(t(8, 0, 20, 0), Readings.times("½-0-½"))
    }

    @Test fun `abbreviations and words`() {
        assertEquals(t(8, 0, 20, 0), Readings.times("BD"))
        assertEquals(t(8, 0, 14, 0, 20, 0), Readings.times("TDS x 5 days"))
        assertEquals(t(8, 0), Readings.times("OD"))
        assertEquals(t(22, 0), Readings.times("HS"))
        assertEquals(t(8, 0, 20, 0), Readings.times("twice a day"))
        assertTrue(Readings.times("SOS if pain").isEmpty())
        assertTrue(Readings.times("").isEmpty())
    }

    @Test fun `ranges and flags`() {
        assertEquals(13.0 to 17.0, Readings.range("13.0 - 17.0"))
        assertEquals(3.5 to 5.0, Readings.range("3.5–5.0 mmol/L"))
        assertEquals(null to 200.0, Readings.range("<200"))
        assertEquals(40.0 to null, Readings.range("> 40"))
        assertEquals(null to null, Readings.range("see note"))
        val r = Readings.normalise(LabReading(results = listOf(
            LabValue("Haemoglobin", "10.2", "g/dL", refText = "13.0 - 17.0"),
            LabValue("Cholesterol", "245", "mg/dL", refText = "<200"),
            LabValue("Platelets", "1,50,000", refText = "150000-450000"),
            LabValue("Sodium", "140", refText = "135-145"),
            LabValue("TSH", "8", flag = "h"),
            LabValue("", "1"),
        )))
        assertEquals(listOf("L", "H", null, null, "H"), r.results.map { it.flag })
        assertEquals(3, r.abnormal.size)
    }

    @Test fun `numbers in values`() {
        assertEquals(12.5, Readings.number("12.5 (calc)")!!, 0.0)
        assertEquals(1200.0, Readings.number("1,200")!!, 0.0)
        assertNull(Readings.number("Negative"))
    }

    @Test fun `allergy match`() {
        val p = PrescriptionReading(medicines = listOf(RxMedicine("Amoxicillin 500"), RxMedicine("Paracetamol")))
        assertEquals(listOf("Amoxicillin 500" to "amoxicillin"), Readings.allergyAlerts(p, listOf("amoxicillin", "sulfa")))
    }
}
