package ai.sushrut.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentParsingTest {
    @Test fun `gemini prescription`() {
        val o = DocumentParsing.obj("""```json
            {"doctor":"Dr. A. Sen","date":"12/11/2026","medicines":[
              {"name":"Tab Augmentin","strength":"625 mg","form":"tablet","frequency":"1-0-1","timing":"after food","duration_days":5,"unsure":false},
              {"name":"Pan D","frequency":"OD","timing":"before breakfast","unsure":true},
              {"name":"","frequency":"BD","unsure":false}],
             "diagnosis":["URTI"],"tests":["CBC"],"advice":["Plenty of fluids"]}```""")!!
        val p = DocumentParsing.geminiPrescription(o)
        assertEquals("Dr. A. Sen", p.doctor)
        assertEquals(listOf("Tab Augmentin", "Pan D"), p.medicines.map { it.name })   // nameless rows dropped
        assertEquals(5, p.medicines[0].durationDays)
        assertTrue(p.medicines[1].unsure)
        assertEquals(listOf("CBC"), p.tests)
    }

    @Test fun `gemini lab gets flags from ranges`() {
        val o = DocumentParsing.obj("""{"lab":"City Lab","results":[
            {"test":"Haemoglobin","value":"9.8","unit":"g/dL","reference_range":"12.0 - 15.0","flag":"N"},
            {"test":"TSH","value":"6.2","unit":"µIU/mL","reference_range":"0.4-4.0"},
            {"test":"Glucose (F)","value":"92","unit":"mg/dL","reference_range":"70-100","flag":"N"}]}""")!!
        val r = DocumentParsing.geminiLab(o)
        assertEquals(listOf("L", "H", null), r.results.map { it.flag })
        assertEquals(12.0, r.results[0].refLow!!, 0.0)
    }

    @Test fun `server shapes`() {
        val rx = DocumentParsing.serverPrescription(DocumentParsing.obj("""{"id":"x","status":"parsed","doctor":{"name":"Dr B"},
            "medications":[{"raw":"Dolo 650 1-1-1 x3d","name":"Dolo 650","strength":"650 mg","frequency_raw":"1-1-1","frequency":{"per_day":3},
              "timing":null,"duration_days":3,"needs_review":true}],
            "diagnosis":[],"tests":["Dengue NS1"],"alerts":[{"level":"high","type":"allergy","text":"Contains paracetamol"}]}""")!!)
        assertEquals("1-1-1", rx.medicines[0].frequency)
        assertEquals("", rx.medicines[0].timing)
        assertTrue(rx.medicines[0].unsure)
        assertEquals(listOf("Contains paracetamol"), rx.alerts)

        val lab = DocumentParsing.serverLab(DocumentParsing.obj("""{"results":[
            {"test_name":"hemoglobin","display":"Haemoglobin","value":10.1,"value_text":"10.1","unit":"g/dL","ref_low":13.0,"ref_high":17.0,"flag":"L"},
            {"test_name":"sodium","display":"Sodium","value":139,"value_text":"139","unit":"mmol/L","ref_low":135,"ref_high":145,"flag":null}]}""")!!)
        assertEquals(listOf("Haemoglobin", "Sodium"), lab.results.map { it.test })
        assertEquals("L", lab.results[0].flag); assertNull(lab.results[1].flag)
    }

    @Test fun `junk is not a reading`() {
        assertNull(DocumentParsing.obj("Sorry, I can't read that"))
    }
}
