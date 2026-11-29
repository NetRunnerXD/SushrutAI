package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ConsultationEngineTest {
    private val now = LocalDateTime.of(2026, 11, 28, 12, 0)

    /** Plays a scripted consultation, carrying history and state like the ViewModel does. */
    private fun play(lang: String, vararg msgs: String, profile: ProfileFacts = ProfileFacts()): List<TurnOutput> {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        return msgs.mapIndexed { i, m ->
            val out = ConsultationEngine.turn(TurnInput(m, lang, hist.toList(), state, profile, now))
            hist += ChatTurn("u$i", "user", m, i * 2L, classification = out.patientClassification)
            hist += ChatTurn("a$i", "assistant", out.reply, i * 2L + 1, out.cards, out.assistantClassification)
            state = out.state
            out
        }
    }

    @Test
    fun `every non-closing reply ends with exactly one question`() {
        val outs = play("en", "hello", "I have been feeling dizzy for 3 days", "mostly when I stand up", "no, no chest pain")
        outs.forEach { o ->
            assertTrue(o.reply, o.reply.trimEnd().endsWith("?"))
            assertEquals(o.reply, 1, Regex("\\?").findAll(o.reply.substringAfterLast("\n")).count())
        }
    }

    @Test
    fun `symptom turn routes to a specialist, suggests tests and asks a prioritised question`() {
        val o = play("en", "I have been feeling dizzy for 3 days").last()
        assertNotNull(o.cards.doctor)
        assertEquals("dizziness", o.cards.symptoms.single().name)
        assertNotNull(o.cards.question)
        assertEquals("SYMPTOM_REPORTING", o.patientClassification.primaryCategory)
    }

    @Test
    fun `questions are not repeated across turns`() {
        val outs = play("en", "I have fever for 2 days", "yes", "no", "not sure", "maybe")
        val keys = outs.mapNotNull { it.cards.question?.key }
        assertEquals(keys, keys.distinct())
    }

    @Test
    fun `emergency turn shows the emergency card and no follow-up question`() {
        val o = play("en", "I have crushing chest pain going to my left arm and I'm sweating").last()
        assertTrue(o.emergency)
        assertTrue("108" in o.cards.emergency!!.callNumbers)
        assertNull(o.cards.question)
        assertEquals("emergency", o.cards.doctor?.tier)
    }

    @Test
    fun `bengali consultation replies in bengali`() {
        val o = play("bn", "আমার কয়েকদিন ধরে মাথা ঘুরছে।").last()
        assertEquals("মাথা ঘোরা", o.cards.symptoms.single().label)
        assertTrue(o.reply, o.reply.contains("ধন্যবাদ"))
    }

    @Test
    fun `age answer becomes a profile suggestion, not a saved fact`() {
        val outs = play("en", "I have a headache since yesterday", "yes", "no", "45", profile = ProfileFacts(sex = "female"))
        val asked = outs.map { it.cards.question?.key }
        val i = asked.indexOf("profile_gap_age")
        if (i >= 0 && i + 1 < outs.size) assertTrue(outs[i + 1].suggestions.toString(), ProfileSuggestion("age", "45") in outs[i + 1].suggestions)
    }

    @Test
    fun `summary lists symptoms, doctor and tests`() {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        listOf("cough for 3 weeks with wheezing at night", "dry cough").forEachIndexed { i, m ->
            val o = ConsultationEngine.turn(TurnInput(m, "en", hist.toList(), state, now = now))
            hist += ChatTurn("u$i", "user", m, 0, classification = o.patientClassification)
            hist += ChatTurn("a$i", "assistant", o.reply, 0, o.cards, o.assistantClassification); state = o.state
        }
        val s = ConsultationEngine.summarize(hist, "en")
        assertEquals("cough", s.symptoms.first().name)
        assertNotNull(s.doctor)
        assertTrue(s.text.contains("not a diagnosis"))
    }
}
