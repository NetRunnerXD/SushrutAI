package ai.sushrut.conversation

import ai.sushrut.clinical.SymptomExtractor
import java.time.LocalDateTime
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** Cases taken from real logged voice chats where the rules misread what was said. */
class GuidedReplayTest {
    private val now = LocalDateTime.of(2026, 12, 13, 10, 0)
    private fun names(t: String) = SymptomExtractor.extract(t, now).symptoms.map { it.name }

    @Test fun ageIsNeverADuration() {
        val ex = SymptomExtractor.extract("I am 20 years old and my feet are swollen", now)
        assertTrue(ex.symptoms.toString(), ex.symptoms.none { it.temporal.durationDays == 7300.0 })
        assertNull(SymptomExtractor.extract("I'm 20 years old.", now).symptoms.firstOrNull()?.temporal?.durationDays)
    }

    @Test fun urinaryComplaintsAreRead() {
        val n = names("I have difficulty urinating and my urine is foamy. My feet are swollen.")
        assertTrue(n.toString(), "difficulty urinating" in n)
        assertTrue(n.toString(), "foamy urine" in n)
        assertTrue(n.toString(), "swelling" in n)
    }

    @Test fun markdownIsStripped() {
        assertEquals("This can be linked to chronic kidney disease.", Persona.spoken("This can be linked to **chronic kidney disease**."))
    }

    @Test fun contextFillerIsDropped() {
        val out = Persona.spoken("Hearing that it is impacting your daily routine is important context. How long has the swelling been there?")
        assertFalse(out, out.contains("context"))
        assertTrue(out, out.endsWith("?"))
    }

    @Test fun guidedReplyEndsWithEngineQuestion() {
        val q = "Have you noticed any blood in your urine?"
        val out = Persona.guided("Thank you for sharing. Foamy urine can be a sign of protein loss. **Do you** have pain?", q)
        assertEquals("Foamy urine can be a sign of protein loss. $q", out)
        assertEquals(q, Persona.guided("I understand that this is hard.", q))
    }

    @Test fun understandingKeepsGoodRestatement() {
        val r = Understanding.parse("""{"restated":"Difficulty urinating for 2 weeks. Foamy urine. Age 20 years old.","age":20}""",
            "peeing is hard for two weeks, pee looks bubbly, I am 20", null, now)
        assertNotNull(r); assertEquals(20, r!!.age)
    }

    @Test fun understandingRejectsInventedWarningSymptom() {
        assertNull(Understanding.parse("""{"restated":"Leg pain. Chest pain.","age":null}""", "my leg hurts", null, now))
        assertNull(Understanding.parse("not json", "my leg hurts", null, now))
    }

    @Test fun answerToQuestionMayNameIt() {
        val r = Understanding.parse("""{"restated":"No fever.","age":null}""", "no", "Do you have a fever?", now)
        assertNotNull(r)
    }

    @Test fun denialCoversWholeList() {
        val t = "No, I am not experiencing chest pain, fast heartbeat, or shortness of breath."
        assertFalse(ai.sushrut.clinical.RedFlags.check(t).rules.isNotEmpty())
        assertTrue(ai.sushrut.clinical.RedFlags.check("No, I have chest pain").rules.isNotEmpty())
        assertTrue(ai.sushrut.clinical.RedFlags.check("I never had chest pain like this before").rules.isNotEmpty())
    }

    @Test fun listedDenialIsNotAWarning() {
        val q = "Are you feeling any chest pain, fast heartbeat, or shortness of breath along with this?"
        val c = ai.sushrut.clinical.QuestionTopics::confirmed
        assertTrue(c(q, "I am not experiencing any chest pain, fast heartbeat, or shortness of breath along with my fatigue.").isEmpty())
        assertTrue(c(q, "No chest pain, fast heartbeat, or shortness of breath.").isEmpty())
        assertTrue("breathlessness" in c(q, "No chest pain, but I do get shortness of breath."))
        val v = "Does your vision go dark or have you felt like you might faint?"
        assertTrue("vision change" in c(v, "No, I did not feel like I might faint, but my vision did get dark."))
    }

    @Test fun rewriteMayNotDenyWhatWasSaid() {
        assertNull(Understanding.parse("""{"restated":"No dizziness.","age":null}""",
            "No I haven't discussed these dizzy spells with the doctor yet.", "Have you told your doctor about this?", now, setOf("dizziness")))
    }
}
