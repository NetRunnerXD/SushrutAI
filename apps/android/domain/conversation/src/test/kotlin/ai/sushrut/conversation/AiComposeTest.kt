package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The AI writes words; the device keeps safety, routing, the one closing question and the guard. */
class AiComposeTest {
    private val now = LocalDateTime.of(2026, 11, 28, 12, 0)
    private fun prep(text: String, hist: List<ChatTurn> = emptyList(), state: EngineState = EngineState()) =
        ConsultationEngine.prepare(TurnInput(text, "en", hist, state, ProfileFacts(), now))

    private val answer = ModelAnswer(
        reply = "I'm sorry you've been feeling dizzy. Dizziness on standing often matches low blood pressure on standing (orthostatic hypotension) or dehydration.\n\nDrink fluids and stand up slowly. Does it happen every time you stand?",
        conditions = listOf(ConditionDto("Orthostatic hypotension"), ConditionDto("Dehydration"), ConditionDto("Anaemia")),
        selfCare = listOf("Stand up slowly", "Drink water and ORS"), watchFor = listOf("Fainting"), provider = "firebase", model = "gemini",
    )

    @Test fun `model reply is used, but the interview question replaces the model's own question`() {
        val p = prep("I have been feeling dizzy for 3 days, mostly when I stand up")
        val o = ConsultationEngine.compose(p, answer)
        // No filler opener, and a follow-up turn is at most two sentences ending in the interview's question
        assertFalse(o.reply, o.reply.startsWith("I'm sorry"))
        assertTrue(o.reply, o.reply.split(Regex("(?<=[.!?])\\s+")).size <= 2)
        assertFalse("model's trailing question dropped", o.reply.contains("Does it happen every time you stand?"))
        assertEquals(p.aiRequest().facts.nextQuestion, o.cards.question!!.text)
        assertTrue(o.reply.trimEnd().endsWith(o.cards.question!!.text))
        assertEquals(1, Regex("\\?").findAll(o.reply.substringAfterLast("\n")).count())
        assertEquals("firebase", o.cards.answeredBy)
    }

    @Test fun `during questioning phase, action cards are hidden and tracked internally`() {
        val o = ConsultationEngine.compose(prep("I have been feeling dizzy for 3 days"), answer)
        assertEquals(ConsultationPhase.QUESTIONING, o.state.phase)
        assertTrue(o.cards.conditions.isEmpty())
        assertTrue(o.cards.selfCare.isEmpty())
        assertNull(o.cards.doctor)
        assertTrue(o.cards.tests.isEmpty())
        assertTrue(o.cards.prohibitedFood.isEmpty())
        assertEquals(listOf("Orthostatic hypotension", "Dehydration", "Anaemia"), o.state.lastConditions.map { it.name })
    }

    @Test fun `trend is computed internally across questioning turns and revealed at conclusion`() {
        val first = ConsultationEngine.compose(prep("I have been feeling dizzy for 3 days"), answer)
        val hist = listOf(ChatTurn("u", "user", "I have been feeling dizzy for 3 days", 0, classification = first.patientClassification),
            ChatTurn("a", "assistant", first.reply, 1, first.cards, first.assistantClassification))
        val second = ConsultationEngine.compose(prep("I also feel very weak", hist, first.state),
            answer.copy(conditions = listOf(ConditionDto("Anaemia"), ConditionDto("Orthostatic hypotension"))))
        assertEquals(mapOf("Anaemia" to "up", "Orthostatic hypotension" to "down", "Dehydration" to "down"),
            second.state.lastConditions.associate { it.name to it.trend })
        assertEquals("less_likely", second.state.lastConditions.single { it.name == "Dehydration" }.status)
        assertTrue("still hidden in UI during questioning", second.cards.conditions.isEmpty())
    }

    @Test fun `banned phrases are removed from the model's words`() {
        val bad = answer.copy(reply = "You definitely have migraine. Rest in a dark room. Take 500 mg paracetamol now.")
        val o = ConsultationEngine.compose(prep("I have a headache since yesterday"), bad)
        assertFalse(o.reply, o.reply.contains("definitely"))
        assertFalse(o.reply, o.reply.contains("500 mg"))
        assertTrue(o.reply.contains("Rest in a dark room."))
    }

    @Test fun `emergencies show SOS warning card without blocking AI response`() {
        val p = prep("I have crushing chest pain going to my left arm and I'm sweating")
        assertTrue(p.wantsAi)
        val o = ConsultationEngine.compose(p, answer)
        assertTrue(o.emergency)
        assertNotNull(o.cards.emergency)
        assertTrue(o.reply, o.reply.isNotBlank() && !o.reply.startsWith("I'm sorry"))
        assertTrue(o.cards.selfCare.isEmpty())
    }

    @Test fun `ai failure note is carried and the device answers`() {
        val o = ConsultationEngine.compose(prep("I have fever for 2 days"), null, aiNote = "offline")
        assertEquals("device", o.cards.answeredBy)
        assertEquals("offline", o.cards.aiNote)
        assertTrue(o.reply.trimEnd().endsWith("?"))
    }

    @Test fun `device facts and prompt context reach the model`() {
        val r = prep("I have been feeling dizzy for 3 days").aiRequest()
        assertEquals(listOf("dizziness (3 days)"), r.facts.symptoms)
        val ctx = Prompts.context(ProfileFacts(ageYears = 52, medications = listOf("amlodipine")), r.facts)
        assertTrue(ctx, ctx.contains("Age: 52") && ctx.contains("amlodipine") && ctx.contains("QUESTIONING"))
        assertFalse("doctor hidden in prompt during questioning", ctx.contains("Neurologist"))
        assertTrue(Prompts.system("bn", true).contains("Bengali"))
    }

    @Test fun `draft reply is read from partial streamed json`() {
        assertEquals("Hello \"there\"\nhow", Prompts.draftReply("{\"reply\": \"Hello \\\"there\\\"\\nhow"))
        assertNull(Prompts.draftReply("{\"possible"))
    }
}
