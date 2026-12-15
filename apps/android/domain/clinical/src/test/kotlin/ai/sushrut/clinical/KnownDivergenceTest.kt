package ai.sushrut.clinical

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins the cases where Kotlin is intentionally more correct than the Python source (see GoldenParityTest). */
class KnownDivergenceTest {
    @Test
    fun `bengali "beshi" (more) is not read as "besh" (fairly - moderate severity)`() {
        val e = SymptomExtractor.extract("মাথা ঘোরাটা সকালে বেশি হয়", GoldenParityTest.REF)
        assertEquals("dizziness", e.symptoms.single().name)
        assertEquals("unknown", e.symptoms.single().severity)
    }

    @Test
    fun `standalone besh still means moderate`() {
        val e = SymptomExtractor.extract("মাথা ঘোরাটা সকালে বেশ হয়", GoldenParityTest.REF)
        assertEquals("moderate", e.symptoms.single().severity)
    }

    @Test
    fun `hindi "meri maa" is detected as asking for the mother`() {
        val s = SubjectContext.detect("मेरी माँ का टीबी का इलाज शुरू हुआ है")
        assertEquals("mother", s.relation)
        assertEquals("female", s.gender)
    }

    @Test
    fun `hindi number word before hafte is read as a duration`() {
        // Python's \b fails after the vowel sign in "हफ्ते", so it misses "तीन हफ्ते" (3 weeks) and suggests no CBC.
        val got = Investigations.recommendForTurn("तीन हफ्ते से खांसी है, वज़न घट रहा है और शाम को बुखार आता है")
        // The fever tests (dengue, malaria, typhoid) come with it now; the CBC is what the duration adds
        org.junit.Assert.assertTrue(got.map { it.name }.toString(), "Complete Blood Count (CBC) & Haemoglobin" in got.map { it.name })
    }
}
