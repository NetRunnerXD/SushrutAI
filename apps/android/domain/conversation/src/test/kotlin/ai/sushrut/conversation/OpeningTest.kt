package ai.sushrut.conversation

import ai.sushrut.clinical.DiagnoseDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** A consultation that opens without a named symptom ("I'm not feeling well"). */
class OpeningTest {
    private val now = LocalDateTime.of(2026, 12, 8, 12, 0)
    private val profile = ProfileFacts(ageYears = 34, sex = "male")

    private fun play(lang: String, vararg msgs: String, depth: DiagnoseDepth = DiagnoseDepth.SHORT): List<TurnOutput> {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        return msgs.mapIndexed { i, m ->
            val out = ConsultationEngine.turn(TurnInput(m, lang, hist.toList(), state, profile, now, depth))
            hist += ChatTurn("u$i", "user", m, i * 2L, classification = out.patientClassification)
            hist += ChatTurn("a$i", "assistant", out.reply, i * 2L + 1, out.cards, out.assistantClassification)
            state = out.state
            out
        }
    }

    private val vagueEn = listOf("I am not feeling well", "I'm not feeling well today", "something is wrong with me",
        "I feel off since yesterday", "my body feels strange", "I feel unwell", "I need help", "I don't feel good")

    @Test
    fun `vague openers get the topic question with chips and no clinical question`() {
        vagueEn.forEach { m ->
            val o = play("en", m).single()
            assertEquals(m, "opening_topic", o.cards.question?.key)
            assertTrue(m, o.cards.question!!.quickReplies.containsAll(listOf("Fever", "Pain", "Sleep or mood", "Something else")))
            assertEquals(m, ConsultationPhase.IDLE, o.state.phase)
            assertEquals(m, 0, o.state.questionsAsked)
            assertFalse(m, Regex("(?i)blood pressure|medicine|chest pain|when did").containsMatchIn(o.reply))
        }
    }

    @Test
    fun `hindi and bengali openers are understood`() {
        listOf("hi" to "मेरी तबीयत ठीक नहीं है", "hi" to "tabiyat theek nahi lag rahi", "hi" to "कुछ अच्छा नहीं लग रहा",
            "bn" to "আমার শরীর ভালো লাগছে না", "bn" to "শরীরটা খারাপ", "bn" to "shorir bhalo nei").forEach { (lang, m) ->
            val o = play(lang, m).single()
            assertEquals(m, "opening_topic", o.cards.question?.key)
            assertEquals(m, ConsultationPhase.IDLE, o.state.phase)
        }
        assertTrue(play("hi", "मेरी तबीयत ठीक नहीं है").single().cards.question!!.quickReplies.contains("बुखार"))
        assertTrue(play("bn", "আমার শরীর ভালো লাগছে না").single().cards.question!!.quickReplies.contains("জ্বর"))
    }

    @Test
    fun `someone else who is unwell is asked about them`() {
        val o = play("en", "my mother isn't well").single()
        assertEquals("opening_topic", o.cards.question?.key)
        assertTrue(o.reply, "them" in o.reply)
    }

    @Test
    fun `tapping a topic starts the interview and the opening did not use the budget`() {
        val outs = play("en", "I am not feeling well", "Fever", "no", "no", "no", "no", "no", "no")
        assertEquals(ConsultationPhase.QUESTIONING, outs[1].state.phase)
        assertEquals(1, outs[1].state.questionsAsked)
        // Short = 5 questions after the opening, then the conclusion
        val concluded = outs.indexOfFirst { it.state.phase == ConsultationPhase.CONCLUDED }
        assertTrue(outs.map { it.state.phase }.toString(), concluded in 5..6)
    }

    @Test
    fun `pain asks where, and the answer starts the interview`() {
        val outs = play("en", "I'm not feeling well", "Pain", "Back pain")
        assertEquals("opening_pain_where", outs[1].cards.question?.key)
        assertTrue(outs[1].cards.question!!.quickReplies.contains("Headache"))
        assertEquals(0, outs[1].state.questionsAsked)
        assertEquals(ConsultationPhase.QUESTIONING, outs[2].state.phase)
    }

    @Test
    fun `no twice ends gently with no question`() {
        val outs = play("en", "I'm not feeling well", "no", "nothing really")
        assertEquals("opening_retry", outs[1].cards.question?.key)
        assertNull(outs[2].cards.question)
        assertFalse(outs[2].reply, outs[2].reply.trimEnd().endsWith("?"))
        assertEquals(ConsultationPhase.IDLE, outs[2].state.phase)
    }

    @Test
    fun `no after a greeting gets no made-up onset question`() {
        val o = play("en", "hi doctor", "no").last()
        assertFalse(o.reply, Regex("(?i)when did|first start").containsMatchIn(o.reply))
        assertNull(o.cards.question)
    }

    @Test
    fun `still vague after the topic question runs a body-system check that counts`() {
        val outs = play("en", "I am not feeling well", "not sure, just unwell", "no", "no")
        assertEquals(ConsultationPhase.QUESTIONING, outs[1].state.phase)
        val keys = outs.drop(1).mapNotNull { it.cards.question?.key }
        assertEquals(keys.toString(), listOf("sweep_fever", "sweep_pain"), keys.take(2))
        assertEquals(1, outs[1].state.questionsAsked)
    }

    @Test
    fun `a fever found by the check becomes the complaint`() {
        val outs = play("en", "I am not feeling well", "not sure", "yes I have fever since 2 days", "no")
        val keys = outs.mapNotNull { it.cards.question?.key }
        assertTrue(keys.toString(), "rf_fever_meningitis_dengue" in keys || "fever_measured_temp" in keys)
    }

    @Test
    fun `sleep or mood gets its own question`() {
        val outs = play("en", "I don't feel good", "Sleep or mood")
        assertEquals(ConsultationPhase.QUESTIONING, outs[1].state.phase)
        assertEquals("sleep_mood_detail", outs[1].cards.question?.key)
    }

    @Test
    fun `something else asks for their own words, not counted`() {
        val outs = play("en", "I feel unwell", "Something else", "my eyes are itchy and watering")
        assertEquals("opening_describe", outs[1].cards.question?.key)
        assertEquals(0, outs[1].state.questionsAsked)
        assertEquals(ConsultationPhase.QUESTIONING, outs[2].state.phase)
    }

    @Test
    fun `a warning sign in a vague opener still escalates at once`() {
        val o = play("en", "I'm not feeling well and I can't breathe properly").single()
        assertTrue(o.emergency)
        assertTrue(o.cards.question?.key != "opening_topic")
    }

    @Test
    fun `a named symptom skips the opening`() {
        val o = play("en", "I am not feeling well, I have a headache since morning").single()
        assertEquals(ConsultationPhase.QUESTIONING, o.state.phase)
        assertTrue(o.cards.question?.key?.startsWith("opening_") != true)
    }

    @Test
    fun `plain unwellness no longer opens with blood pressure medicines`() {
        val keys = play("en", "I am not feeling well", "not sure", "no", "no", "no").mapNotNull { it.cards.question?.key }
        assertFalse(keys.toString(), "ortho_bp_sugar_meds" in keys.take(4))
    }
}
