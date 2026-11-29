package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test fun `device-written replies name the doctor once`() {
        val o1 = ConsultationEngine.compose(prep(first), null)
        val doctor = o1.cards.doctor!!.doctorTitle
        assertTrue(o1.reply, o1.reply.contains(doctor))
        val p2 = prep(second, hist(first to o1), o1.state)
        assertEquals(o1.cards.doctor!!.doctorTitle, p2.routing!!.doctorTitle)
        assertTrue(p2.routingAlreadySaid)
        val o2 = ConsultationEngine.compose(p2, null)
        assertFalse(o2.reply, o2.reply.contains(doctor))
        assertFalse(o2.reply, o2.reply.contains("Tests that may help"))
    }

    @Test fun `a model that restates the same doctor and tests loses those sentences, and no duplicate card shows`() {
        val o1 = ConsultationEngine.compose(prep(first), ModelAnswer("Dizziness on standing is often linked to low blood pressure. Drink fluids.",
            provider = "firebase"), concise = true)
        val doctor = o1.cards.doctor!!.doctorTitle
        val test = o1.cards.tests.firstOrNull()?.name
        val p2 = prep(second, hist(first to o1), o1.state)
        assertTrue(p2.aiRequest().facts.routingAlreadySaid)
        assertTrue(Prompts.context(ProfileFacts(), p2.aiRequest().facts).contains("ALREADY TOLD"))
        val repeat = "That can happen with inner-ear balance problems. Please see a $doctor within the next week." +
            (test?.let { " Tests like $it can help." } ?: "") + " Move slowly when you turn."
        val o2 = ConsultationEngine.compose(p2, ModelAnswer(repeat, provider = "firebase"), concise = true)
        assertFalse(o2.reply, o2.reply.contains(doctor))
        test?.let { assertFalse(o2.reply, o2.reply.contains(it)) }
        assertTrue(o2.reply, o2.reply.contains("Move slowly"))
        // Cards: the same doctor and tests are not news on the second turn
        val board = CardDiff.board(null, o1.cards)
        assertFalse(CardDiff.doctorNews(o2.cards.doctor, board?.doctor))
        assertFalse(CardDiff.testsNews(o2.cards.tests, board?.tests.orEmpty()))
    }

    @Test fun `a more urgent or different doctor is news again`() {
        val d = DoctorCard("ENT", "ENT Specialist", "ENT", "MS ENT", "specialist", "Specialist", "routine", "within a week", "high", "why")
        assertTrue(CardDiff.doctorNews(d.copy(urgency = "priority"), d))
        assertTrue(CardDiff.doctorNews(d.copy(doctorTitle = "Neurologist"), d))
        assertFalse(CardDiff.doctorNews(d, d))
        assertFalse(CardDiff.doctorNews(d.copy(urgency = "routine"), d.copy(urgency = "priority")))
    }

    @Test fun `asking which doctor gets the answer again`() {
        val o1 = ConsultationEngine.compose(prep(first), null)
        val p2 = prep("Which doctor should I see?", hist(first to o1), o1.state)
        val doctor = o1.cards.doctor!!.doctorTitle
        val o2 = ConsultationEngine.compose(p2, ModelAnswer("You should see a $doctor for this.", provider = "firebase"), concise = true)
        assertTrue(o2.reply, o2.reply.contains(doctor))
    }
}
