package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The doctor and tests are told once, and again only when they materially change. */
class RoutingRepeatTest {
    private val now = LocalDateTime.of(2026, 11, 28, 12, 0)
    private fun prep(text: String, hist: List<ChatTurn> = emptyList(), state: EngineState = EngineState()) =
        ConsultationEngine.prepare(TurnInput(text, "en", hist, state, ProfileFacts(), now))
    private fun hist(vararg o: Pair<String, TurnOutput>) = o.flatMapIndexed { i, (said, out) ->
        listOf(ChatTurn("u$i", "user", said, i * 2L, classification = out.patientClassification),
            ChatTurn("a$i", "assistant", out.reply, i * 2L + 1, out.cards, out.assistantClassification))
    }

    private val first = "I have been feeling dizzy for 3 days, mostly when I stand up"
    private val second = "It also happens when I turn my head quickly"

    @Test fun `device-written replies do not name doctor during questioning, and name doctor at conclusion`() {
        val p1 = prep(first)
        val doctor = p1.routing!!.doctorTitle
        val o1 = ConsultationEngine.compose(p1, null)
        assertFalse(o1.reply, o1.reply.contains(doctor))
        assertNull(o1.cards.doctor)
        // Simulate reaching turn 15 (max questions -> conclusion)
        val concludingState = o1.state.copy(questionsAsked = 14)
        val pEnd = prep(second, hist(first to o1), concludingState)
        val oEnd = ConsultationEngine.compose(pEnd, null)
        assertEquals(ConsultationPhase.CONCLUDED, oEnd.state.phase)
        assertNotNull(oEnd.cards.doctor)
        assertTrue(oEnd.reply, oEnd.reply.contains(doctor))
    }

    @Test fun `a model that leaks doctor during questioning loses those sentences`() {
        val p1 = prep(first)
        val doctor = p1.routing!!.doctorTitle
        val test = p1.tests.firstOrNull()?.name
        val leak = "That can happen with inner-ear balance problems. Please see a $doctor within the next week." +
            (test?.let { " Tests like $it can help." } ?: "") + " Move slowly when you turn."
        val o1 = ConsultationEngine.compose(p1, ModelAnswer(leak, provider = "firebase"), concise = true)
        assertFalse(o1.reply, o1.reply.contains(doctor))
        test?.let { assertFalse(o1.reply, o1.reply.contains(it)) }
        assertTrue(o1.reply, o1.reply.contains("Move slowly"))
    }

    @Test fun `a more urgent or different doctor is news again`() {
        val d = DoctorCard("ENT", "ENT Specialist", "ENT", "MS ENT", "specialist", "Specialist", "routine", "within a week", "high", "why")
        assertTrue(CardDiff.doctorNews(d.copy(urgency = "priority"), d))
        assertTrue(CardDiff.doctorNews(d.copy(doctorTitle = "Neurologist"), d))
        assertFalse(CardDiff.doctorNews(d, d))
        assertFalse(CardDiff.doctorNews(d.copy(urgency = "routine"), d.copy(urgency = "priority")))
    }

    @Test fun `asking which doctor after conclusion gets the answer`() {
        val p1 = prep(first)
        val doctor = p1.routing!!.doctorTitle
        val o1 = ConsultationEngine.compose(p1, null)
        val p2 = prep("Which doctor should I see?", hist(first to o1), o1.state.copy(phase = ConsultationPhase.CONCLUDED))
        val o2 = ConsultationEngine.compose(p2, ModelAnswer("You should see a $doctor for this.", provider = "firebase"), concise = true)
        assertTrue(o2.reply, o2.reply.contains(doctor))
    }
}
