package ai.sushrut.clinical

import ai.sushrut.clinical.GoldenParityTest.Companion.REF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Follow-up questions fit what the patient said: no belly-pain question for trouble swallowing, and so on. */
class InterviewRelevanceTest {
    /** The keys and texts of the questions asked over [steps] turns, each asked key fed back in. */
    private fun interview(text: String, lang: String = "en", memory: InterviewMemory = InterviewMemory(), steps: Int = 8): List<FollowUpQuestion> {
        val e = SymptomExtractor.extract(text, REF)
        val s = ClinicalSafety.evaluate(text, lang, extraction = e)
        val asked = mutableSetOf<String>()
        val out = mutableListOf<FollowUpQuestion>()
        repeat(steps) {
            val res = InterviewEngine.nextQuestion(text, e, s, memory, alreadyAsked = asked, lang = lang, isSymptomTurn = e.symptoms.isNotEmpty())
            val q = res.question ?: return out
            out += q
            asked += q.key
        }
        return out
    }

    private fun keys(text: String, lang: String = "en", memory: InterviewMemory = InterviewMemory()) = interview(text, lang, memory).map { it.key }

    @Test
    fun `trouble swallowing is recognised as a complaint`() {
        for (t in listOf("I have difficulty swallowing food", "difficultly swallowing food", "food gets stuck in my throat",
                "it hurts to swallow", "खाना निगलने में दिक्कत हो रही है", "খাবার গিলতে কষ্ট হচ্ছে", "nigalne me dikkat hai")) {
            assertTrue(t, SymptomExtractor.extract(t, REF).symptoms.any { it.name == "difficulty swallowing" })
        }
        // Swallowing something harmful is poisoning, not a swallowing complaint
        assertTrue(SymptomExtractor.extract("My child swallowed kerosene 10 minutes ago", REF).symptoms.none { it.name == "difficulty swallowing" })
    }

    @Test
    fun `trouble swallowing gets swallowing questions, never where-in-the-belly`() {
        for ((t, lang) in listOf(
            "I have difficulty swallowing food, it doesn't go down to my stomach" to "en",
            "खाना निगलने में दिक्कत हो रही है, पेट तक नहीं जाता" to "hi",
            "খাবার গিলতে কষ্ট হচ্ছে, পেটে যাচ্ছে না" to "bn",
        )) {
            val k = keys(t, lang)
            assertEquals(t, "rf_dysphagia_alarm", k.first())
            assertTrue(t, "dysphagia_solids_liquids" in k)
            assertFalse(t, "gi_location_meals" in k)
            assertFalse(t, "rf_gi_dehydration_bleed" in k)
        }
    }

    @Test
    fun `the general questions name the complaint`() {
        val q = interview("I have difficulty swallowing food").first { it.key == "onset_duration" }
        assertEquals("Roughly when did the trouble swallowing first start, and was it sudden or gradual?", q.question)
        val hi = interview("खाना निगलने में दिक्कत हो रही है", "hi").first { it.key == "onset_duration" }
        assertTrue(hi.question, hi.question.startsWith("निगलने में दिक्कत की शिकायत"))
        // Three or more symptoms: the question stays general rather than naming only one of them
        val many = interview("fever, cough and headache").firstOrNull { it.key == "onset_duration" }
        if (many != null) assertEquals("Roughly when did this problem first start, and was it sudden or gradual?", many.question)
    }

    @Test
    fun `vomiting or loose motions alone get a how-often question, not where-in-the-belly`() {
        val v = keys("vomiting since morning")
        assertFalse("gi_location_meals" in v)
        assertTrue("gi_frequency_fluids" in v)
        assertTrue("rf_gi_dehydration_bleed" in v)
        val d = interview("loose motions since yesterday").first { it.key == "gi_frequency_fluids" }
        assertTrue(d.question, d.question.startsWith("How many loose motions"))
        // Belly pain still gets the where-and-meals question
        assertTrue("gi_location_meals" in keys("stomach pain since 2 days"))
    }

    @Test
    fun `words inside other words do not start a stomach interview`() {
        assertFalse("rf_gi_dehydration_bleed" in keys("fever for 2 days and my appetite is low"))
        assertFalse("gi_location_meals" in keys("fever for 2 days and my appetite is low"))
    }

    @Test
    fun `pregnancy is asked only for women of childbearing age with belly pain or vomiting`() {
        val woman = InterviewMemory(profileAge = true, profileSex = true, ageYears = 28, sex = "female")
        assertTrue("pregnancy_possible" in keys("vomiting since morning", memory = woman))
        assertTrue("pregnancy_possible" in keys("stomach pain since 2 days", memory = woman))
        assertFalse("pregnancy_possible" in keys("cough since 3 days", memory = woman))
        assertFalse("pregnancy_possible" in keys("vomiting since morning", memory = woman.copy(ageYears = 60)))
        assertFalse("pregnancy_possible" in keys("vomiting since morning", memory = woman.copy(sex = "male")))
        assertFalse("pregnancy_possible" in keys("vomiting since morning"))   // age and sex unknown: never guessed
        assertFalse("pregnancy_possible" in keys("vomiting since morning, I am pregnant", memory = woman))
    }

    @Test
    fun `children are not asked about smoking`() {
        val child = InterviewMemory(profileAge = true, profileSex = true, ageYears = 10, sex = "male")
        assertFalse("profile_gap_smoking" in keys("cough for 3 days", memory = child))
        val adult = child.copy(ageYears = 40)
        assertTrue("profile_gap_smoking" in keys("cough for 3 days", memory = adult))
    }

    @Test
    fun `swallowing poison is still an emergency`() {
        val t = "My child swallowed kerosene 10 minutes ago"
        val e = SymptomExtractor.extract(t, REF)
        val res = InterviewEngine.nextQuestion(t, e, ClinicalSafety.evaluate(t, "en", extraction = e))
        assertNotNull(res.outcome)
        assertEquals("URGENT_ESCALATION", res.outcome)
    }
}
