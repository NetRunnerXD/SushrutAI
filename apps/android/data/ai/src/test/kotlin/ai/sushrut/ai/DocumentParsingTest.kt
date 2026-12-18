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
        assertEquals(listOf("Augmentin", "Pan D"), p.medicines.map { it.name })   // nameless rows dropped, "Tab" prefix off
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

    @Test fun `misread lab values are marked for a second look`() {
        val o = DocumentParsing.obj("""{"tests":[
            {"name":"Sodium","result":"14","unit":"mmol/L","reference_range":"135-145"},
            {"name":"Serum Creatinine","result":"88","unit":"mg/dL","reference_range":"0.7-1.3"},
            {"name":"Potassium","result":"4.1","unit":"mmol/L","reference_range":"3.5-5.1"}]}""")!!
        assertEquals(listOf("implausible", "unit", ""), DocumentParsing.geminiLab(o).results.map { it.check })
        val server = DocumentParsing.serverLab(DocumentParsing.obj("""{"results":[
            {"test_name":"Sodium","value_text":"14","unit":"mmol/L","check":"implausible"}]}""")!!)
        assertEquals("implausible", server.results[0].check)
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

    @Test fun `gemini prescription in the server's schema`() {
        val p = DocumentParsing.geminiPrescription(DocumentParsing.obj("""{"is_prescription":true,"doctor_name":"Dr. R. Das",
            "clinic":"Care Clinic","date":"03/12/2026","diagnosis":["Viral fever"],"medicines":[
              {"as_written":"Tab Dolo 650 1-0-1 x 5 days after food","name":"Tab. Dolo 650","form":"tablet","strength":"650 mg",
               "frequency":"1-0-1","timing":"after food","duration":"x 5 days","legibility":"clear"},
              {"as_written":"Cap Pan D OD bf 2 wks","name":"Pan D","frequency":"OD","timing":"before breakfast","duration":"2 wks","legibility":"partly"},
              {"as_written":"Dolo 650 SOS","name":"Dolo 650","frequency":"SOS","legibility":"clear"},
              {"as_written":"Drink plenty of water","name":"Drink plenty of water","legibility":"clear"}],
            "tests":["CBC"],"advice":["Rest"],"follow_up":"Review after 5 days"}""")!!)
        assertEquals("Dr. R. Das", p.doctor)
        assertEquals(listOf("Dolo 650", "Pan D"), p.medicines.map { it.name })   // duplicate and advice lines dropped
        assertEquals(listOf(5, 14), p.medicines.map { it.durationDays })
        assertEquals(listOf(false, true), p.medicines.map { it.unsure })       // "partly" read: check it
        assertEquals(listOf("Rest", "Review after 5 days"), p.advice)
    }

    @Test fun `read medicines are checked against the catalogue`() {
        val index = ai.sushrut.clinical.MedicineMatcher.Index(ai.sushrut.clinical.MedicineMatcher.entriesFromTsv(
            "ja-1\tPan 40\tpantoprazole:40\tTAB\tbrand\n" +
            "ja-2\tRantac 150\tranitidine:150\tTAB\tbrand\n" +
            "ja-3\tZifi 200\tcefixime:200\tTAB\tbrand\n"))
        val read = DocumentParsing.geminiPrescription(DocumentParsing.obj("""{"is_prescription":true,"medicines":[
              {"as_written":"Tab Pan 40 OD","name":"Pan 40","legibility":"clear"},
              {"as_written":"Tab Rantac D BD","name":"Rantac D","legibility":"clear"},
              {"as_written":"Tab Zxlfi 200 BD","name":"Zxlfi 200","legibility":"unclear","other_readings":["Zifi 200"]},
              {"as_written":"Tab Qwertozol","name":"Qwertozol","legibility":"clear"}]}""")!!)
        assertEquals(listOf("Zifi 200"), read.medicines[2].otherReadings)
        val p = DocumentParsing.matchMedicines(read, index)
        assertEquals(listOf("accept", "confirm", "accept", "unknown"), p.medicines.map { it.matchBand })
        assertEquals("Pan 40", p.medicines[0].matchedName)
        assertEquals(listOf("Rantac 150"), p.medicines[1].choices)      // Rantac D is not Rantac 150: asked, not linked
        assertEquals("ja-1", p.medicines[0].productId)                 // linked: its id (for prices) and its salt
        assertEquals("Pantoprazole 40 mg", p.medicines[0].salts)
        assertEquals(listOf("ja-2"), p.medicines[1].choiceIds)
        assertEquals(listOf("Ranitidine 150 mg"), p.medicines[1].choiceSalts)
        assertEquals("", p.medicines[1].productId)
        assertEquals("Zxlfi 200", p.medicines[2].name)                  // the written name is kept
        assertEquals(listOf(false, true, true, true), p.medicines.map { it.unsure })
        assertEquals(read, DocumentParsing.matchMedicines(read, null))  // no catalogue on the phone: unchanged
    }

    @Test fun `not a prescription reads as empty`() {
        val p = DocumentParsing.geminiPrescription(DocumentParsing.obj("""{"is_prescription":false,"medicines":[{"name":"Crocin","legibility":"clear"}]}""")!!)
        assertTrue(p.medicines.isEmpty())
    }

    @Test fun `gemini lab in the server's schema - range decides the flag`() {
        val r = DocumentParsing.geminiLab(DocumentParsing.obj("""{"is_lab_report":true,"report_date":"01/12/2026","tests":[
            {"name":"* Haemoglobin","result":"10.2","unit":"g/dL","reference_range":"13.0 - 17.0","flag":"none"},
            {"name":"Platelet count","result":"1,52,000","unit":"/cumm","reference_range":"1,50,000 - 4,50,000","flag":"L"},
            {"name":"HbA1c","result":"7.1","unit":"%","reference_range":"","flag":"H"},
            {"name":"Urine colour","result":"Pale yellow","unit":"","reference_range":"","flag":"none"},
            {"name":"#","result":"5","unit":"","reference_range":"","flag":"none"}]}""")!!)
        assertEquals("01/12/2026", r.date)
        assertEquals(listOf("Haemoglobin", "Platelet count", "HbA1c", "Urine colour"), r.results.map { it.test })
        // printed L ignored where a range is printed and the value is inside it; printed H kept where there is no range
        assertEquals(listOf("L", null, "H", null), r.results.map { it.flag })
    }

    @Test fun `x-ray findings below the cutoff and devices are not shown`() {
        val im = DocumentParsing.geminiImage(DocumentParsing.obj("""{"modality":"chest_xray","body_part":"chest","view":"PA",
            "image_quality":"good","review":"…","summary":"A chest X-ray.","findings":[
              {"label":"right lower zone consolidation","category":"lung_opacity","plain":"A cloudy patch in the right lung",
               "location":"right lower lung","confidence":92,"box_2d":[560,120,780,400],"urgent":false},
              {"label":"cardiomegaly","category":"cardiomegaly","plain":"Large heart","location":"centre","confidence":70,"box_2d":[400,300,700,700],"urgent":false},
              {"label":"ECG lead","category":"device","plain":"A lead","location":"chest","confidence":99,"box_2d":[10,10,50,50],"urgent":false},
              {"label":"pneumothorax","category":"pneumothorax","plain":"Air around the lung","location":"left upper","confidence":97,"box_2d":[0,0,1000,1000],"urgent":true}]}""")!!)
        assertTrue(im.supported)
        assertEquals(listOf(97, 92), im.findings.map { it.confidence })
        assertEquals(listOf("likely", "possible"), im.findings.map { it.band })
        assertNull(im.findings[0].box)                       // a box over the whole film is not a real box
        assertEquals(listOf(560, 120, 780, 400), im.findings[1].box)
        assertTrue(im.findings[0].urgent)
    }

    @Test fun `a document is not a medical image`() {
        val im = DocumentParsing.geminiImage(DocumentParsing.obj("""{"modality":"prescription","image_quality":"good","findings":[],"summary":"A prescription."}""")!!)
        assertTrue(!im.supported)
    }

    @Test fun `server image shape`() {
        val im = DocumentParsing.serverImage(DocumentParsing.obj("""{"modality":"other_xray","supported":true,"description":"A wrist X-ray.",
            "body_part":"left wrist","image_quality":"limited","findings":[{"key":"fracture","text":"A break near the wrist",
            "label":"distal radius fracture","location":"left wrist","confidence":93,"band":"possible","urgent":true,"box_2d":[300,200,500,450]}]}""")!!)
        assertEquals("A wrist X-ray.", im.summary)
        assertEquals("fracture", im.findings[0].category)
        assertEquals(listOf(300, 200, 500, 450), im.findings[0].box)
        assertTrue(!DocumentParsing.serverImage(DocumentParsing.obj("""{"modality":"photo","supported":false,"message":"Not a medical image"}""")!!).supported)
    }

    @Test fun `durations`() {
        assertEquals(5, DocumentParsing.days("x 5d")); assertEquals(14, DocumentParsing.days("2 weeks"))
        assertEquals(30, DocumentParsing.days("1 month")); assertNull(DocumentParsing.days("SOS"))
    }

    @Test fun `junk is not a reading`() {
        assertNull(DocumentParsing.obj("Sorry, I can't read that"))
    }
}
