package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatFixesTest {
    private val now = java.time.LocalDateTime.of(2026, 12, 13, 10, 0)

    private fun firstTurn(text: String) = ConsultationEngine.turn(TurnInput(text, "en", emptyList(), EngineState(), ProfileFacts(), now))

    private fun duration(text: String) = ai.sushrut.clinical.SymptomExtractor.extract(text, now).symptoms.first().duration.orEmpty()

    @Test fun `a corrected or longer duration wins over the first one said`() {
        assertTrue(duration("I have been feeling weak for two days, likely for the past few weeks.").contains("week"))
        assertTrue(duration("Headache for 2 days, but on and off for a month.").contains("month"))
        assertEquals("3 days", duration("Headache for 3 days."))
        assertTrue(duration("Fever for 3 days. Actually it's been 2 weeks.").contains("2 weeks"))
    }

    @Test fun `spoken comments on the answer are dropped from captions in every form`() {
        listOf(
            "It is reassuring that you do not have those concerning symptoms. Is this affecting one side of your body?",
            "Symmetrical weakness helps narrow down the potential causes. When did it first begin?",
            "A gradual onset over weeks requires careful attention to ongoing changes. Have you seen any blood in vomit?",
            "The absence of digestive bleeding helps focus on other potential causes. Where exactly is the discomfort?",
            "Thank you for sharing that. Does eating make it worse?",
        ).forEach { s -> assertEquals(s, 1, Regex("[.!?]").findAll(Persona.spoken(s)).count()) }
        // Substance stays: a cause, a doctor, a timing
        val kept = "Pain after meals could point to gastritis. Rest helps recovery. Please see a General Physician this week."
        assertEquals(kept, Persona.spoken(kept))
        // An unfinished sentence is never cut while the voice is still saying it
        assertEquals("That helps narrow", Persona.spoken("That helps narrow"))
    }

    private fun specialty(text: String): String {
        val ex = ai.sushrut.clinical.SymptomExtractor.extract(text, now)
        val saf = ai.sushrut.clinical.ClinicalSafety.evaluate(text, "en", extraction = ex)
        return ai.sushrut.clinical.SpecialistRouter.route(text, ex, saf).primarySpecialty
    }

    @Test fun `sleep trouble with physical symptoms goes to a physician first`() {
        assertNotEquals("Psychiatry", specialty("For a few weeks I've been feeling weak, I have difficulty walking, a stomach pain and I can't sleep, insomnia."))
        assertNotEquals("Psychiatry", specialty("I have fever and body ache and insomnia for a week."))
        assertEquals("Psychiatry", specialty("I feel depressed and anxious and have insomnia for weeks."))
    }

    @Test fun `ending phrases are closers whatever the classifier says`() {
        assertTrue(Persona.isCloser("Okay, thank you."))
        assertTrue(Persona.isCloser("ok bye"))
        assertFalse(Persona.isCloser("No, I'm not."))
    }
}
