package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Live talk's cards and follow-ups come from the phone when the model's tools don't. */
class LiveTriageTest {
    private val now = LocalDateTime.of(2026, 11, 28, 12, 0)
    private fun prep(text: String, hist: List<ChatTurn> = emptyList(), state: EngineState = EngineState()) =
        ConsultationEngine.prepare(TurnInput(text, "en", hist, state, ProfileFacts(), now))

    private val spoken = "I'm sorry about the headache. A headache like this can be linked to a migraine or a tension headache. " +
        "Rest in a dark, quiet room and drink plenty of water. If you get a stiff neck or a very high fever, go to a hospital. " +
        "When did it start?"

    @Test fun `transcript gives conditions, home care and warning signs`() {
        val l = LiveTriage.fromTranscript(spoken)
        assertEquals(listOf("Migraine", "Tension headache"), l.conditions)
        assertTrue(l.selfCare.toString(), l.selfCare.any { "dark, quiet room" in it })
        assertTrue(l.watchFor.toString(), l.watchFor.single().contains("stiff neck"))
        assertFalse("the question is not a card", (l.selfCare + l.watchFor).any { it.contains("When did it start") })
    }

    @Test fun `model lists win, the transcript fills what the model skipped`() {
        val tool = LiveTriage.Lists(conditions = listOf("Cluster headache"))
        val m = LiveTriage.merge(tool, LiveTriage.fromTranscript(spoken))
        assertEquals(listOf("Cluster headache"), m.conditions)
        assertTrue(m.selfCare.isNotEmpty() && m.watchFor.isNotEmpty())
        assertEquals(LiveTriage.fromTranscript(spoken), LiveTriage.merge(null, LiveTriage.fromTranscript(spoken)))
    }

    @Test fun `a list sent as one string is split, not dropped`() {
        assertEquals(listOf("Rest", "Drink water", "ORS"), LiveTriage.splitItems("1. Rest\n2. Drink water; ORS"))
        assertEquals(listOf("Migraine", "Tension headache"), LiveTriage.splitItems("Migraine, Tension headache"))
    }

    @Test fun `small talk gives no cards`() {
        assertTrue(LiveTriage.fromTranscript("Hello! How can I help you today?").isEmpty)
    }

    @Test fun `live follow-up is the interview's question, never one already asked, and cards stay hidden during questioning`() {
        val t1 = LiveTriage.turn(prep("I have a headache"), null)
        val q1 = t1.question!!
        assertTrue(t1.note, t1.note.contains(q1))
        assertTrue(t1.note, t1.note.contains("Do not reply"))
        assertTrue("action cards stay hidden during questioning", t1.cards.symptoms.isEmpty() && t1.cards.doctor == null)
        // The exchange is saved as text mode saves it, then the person answers
        val o1 = ConsultationEngine.compose(prep("I have a headache"), ModelAnswer("Sorry to hear that. $q1", provider = "live"), concise = true)
        val hist = listOf(ChatTurn("u1", "user", "I have a headache", 0, classification = o1.patientClassification),
            ChatTurn("a1", "assistant", o1.reply, 1, o1.cards, o1.assistantClassification))
        val t2 = LiveTriage.turn(prep("It started two days ago, mostly on the right side", hist, o1.state), o1.cards)
        assertNotEquals(q1, t2.question)
        assertTrue(t2.note, t2.note.contains("never ask these again"))
        assertTrue(t2.note, t2.note.contains(q1))
        assertTrue(t2.note, t2.note.contains("headache", ignoreCase = true))
    }

    @Test fun `a general question asks nothing about symptoms`() {
        val t = LiveTriage.turn(prep("Is it good to eat eggs every day?"), null)
        assertTrue(t.note, t.note.contains("ask nothing about symptoms"))
    }

    @Test fun `an emergency flags emergency without blocking follow-up`() {
        val t = LiveTriage.turn(prep("I have crushing chest pain and I am sweating"), null)
        assertTrue(t.emergency)
        assertNotNull(t.cards.emergency)
        assertNotNull(t.question)
    }
}
