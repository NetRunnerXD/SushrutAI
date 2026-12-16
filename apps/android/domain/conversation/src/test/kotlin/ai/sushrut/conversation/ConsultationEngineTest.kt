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
    fun `symptom turn enters questioning phase with no action cards and asks a prioritised question`() {
        val o = play("en", "I have been feeling dizzy for 3 days").last()
        assertEquals(ConsultationPhase.QUESTIONING, o.state.phase)
        assertNull(o.cards.doctor)
        assertTrue(o.cards.conditions.isEmpty())
        assertTrue(o.cards.tests.isEmpty())
        assertTrue(o.cards.prohibitedFood.isEmpty())
        assertTrue(o.cards.symptoms.isEmpty())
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
    fun `emergency turn shows the emergency warning card without blocking response`() {
        val o = play("en", "I have crushing chest pain going to my left arm and I'm sweating").last()
        assertTrue(o.emergency)
        assertNotNull(o.cards.emergency)
        assertTrue("108" in o.cards.emergency!!.callNumbers)
        assertNotNull(o.cards.question)
    }

    @Test
    fun `bengali consultation replies in bengali`() {
        val o = play("bn", "আমার কয়েকদিন ধরে মাথা ঘুরছে।").last()
        // Bengali words, and no "thank you" filler
        assertTrue(o.reply, Regex("[\\u0980-\\u09FF]").containsMatchIn(o.reply) && !o.reply.contains("ধন্যবাদ"))
        assertNotNull(o.cards.question)
    }

    @Test
    fun `age answer becomes a profile suggestion, not a saved fact`() {
        val outs = play("en", "I have a headache since yesterday", "yes", "no", "45", profile = ProfileFacts(sex = "female"))
        val asked = outs.map { it.cards.question?.key }
        val i = asked.indexOf("profile_gap_age")
        if (i >= 0 && i + 1 < outs.size) assertTrue(outs[i + 1].suggestions.toString(), ProfileSuggestion("age", "45") in outs[i + 1].suggestions)
    }

    @Test
    fun `staged consultation concludes after 10-15 questions with cards and prohibited food, then dampens retriggering`() {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        val model = ModelAnswer(
            reply = "Based on your answers, this matches bronchitis.",
            conditions = listOf(
                ConditionDto("Bronchitis", likelihood = "high", supporting = listOf("cough", "wheezing")),
                ConditionDto("Asthma", likelihood = "low"),
            ),
            selfCare = listOf("Warm steam inhalation", "Stay hydrated"),
            watchFor = listOf("Shortness of breath at rest"),
            prohibitedFood = listOf("Very cold drinks", "Deep-fried oily foods"),
            provider = "firebase",
            readyToConclude = true,
        )
        // Turns 1..4: must stay in QUESTIONING and hide all action cards
        val answers = listOf(
            "cough for 3 weeks with wheezing at night", "dry cough", "moderate, disturbs sleep",
            "worse in cold air"
        )
        answers.forEachIndexed { i, m ->
            val p = ConsultationEngine.prepare(TurnInput(m, "en", hist.toList(), state, now = now))
            val o = ConsultationEngine.compose(p, model.copy(reply = "Thanks. Any more details?"))
            assertEquals("turn ${i + 1} stays questioning", ConsultationPhase.QUESTIONING, o.state.phase)
            assertNull("turn ${i + 1} hides doctor", o.cards.doctor)
            assertTrue("turn ${i + 1} hides conditions", o.cards.conditions.isEmpty())
            assertTrue("turn ${i + 1} hides prohibitedFood", o.cards.prohibitedFood.isEmpty())
            assertNotNull("turn ${i + 1} asks question", o.cards.question)
            hist += ChatTurn("u$i", "user", m, 0, classification = o.patientClassification)
            hist += ChatTurn("a$i", "assistant", o.reply, 0, o.cards, o.assistantClassification)
            state = o.state
        }
        // Adaptive window (5..14): CA-IG-DCS concludes as soon as readiness >= 0.72 and modelReadyToConclude == true
        var concluded: TurnOutput? = null
        for (i in 4 until 14) {
            val p = ConsultationEngine.prepare(TurnInput("no other symptoms", "en", hist.toList(), state, now = now))
            val o = ConsultationEngine.compose(p, model)
            hist += ChatTurn("u$i", "user", "no other symptoms", 0, classification = o.patientClassification)
            hist += ChatTurn("a$i", "assistant", o.reply, 0, o.cards, o.assistantClassification)
            state = o.state
            if (o.state.phase == ConsultationPhase.CONCLUDED) {
                concluded = o
                break
            }
        }
        assertNotNull("concluded within adaptive window", concluded)
        assertNotNull(concluded!!.cards.doctor)
        assertTrue(concluded.cards.conditions.isNotEmpty())
        assertTrue(concluded.cards.tests.isNotEmpty())
        assertEquals(listOf("Very cold drinks", "Deep-fried oily foods"), concluded.cards.prohibitedFood)
        assertNull("no question after conclusion", concluded.cards.question)

        // Post-conclusion general follow-up: stays in POST_CONCLUSION, no question asked
        val followP = ConsultationEngine.prepare(TurnInput("Can I drink warm water?", "en", hist.toList(), state, now = now))
        val followO = ConsultationEngine.compose(followP, ModelAnswer("Yes, warm water is soothing.", provider = "firebase"))
        assertEquals(ConsultationPhase.POST_CONCLUSION, followO.state.phase)
        assertNull(followO.cards.question)
        assertNull(followO.cards.doctor)

        // Heavy new acute symptom prompt: retriggers QUESTIONING
        val retriggerP = ConsultationEngine.prepare(TurnInput("Now I suddenly have severe stomach pain and vomiting", "en", hist.toList(), followO.state, now = now))
        val retriggerO = ConsultationEngine.compose(retriggerP, ModelAnswer("I'm sorry to hear that. When did the stomach pain start?", provider = "firebase"))
        assertEquals(ConsultationPhase.QUESTIONING, retriggerO.state.phase)
        assertEquals(1, retriggerO.state.questionsAsked)
        assertNotNull(retriggerO.cards.question)
    }

    @Test
    fun `summary lists symptoms, doctor and tests`() {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        val msgs = listOf("cough for 3 weeks with wheezing at night") + List(14) { "no" }
        msgs.forEachIndexed { i, m ->
            val o = ConsultationEngine.turn(TurnInput(m, "en", hist.toList(), state, now = now))
            hist += ChatTurn("u$i", "user", m, 0, classification = o.patientClassification)
            hist += ChatTurn("a$i", "assistant", o.reply, 0, o.cards, o.assistantClassification); state = o.state
        }
        val s = ConsultationEngine.summarize(hist, "en")
        assertEquals("cough", s.symptoms.first().name)
        assertNotNull(s.doctor)
        assertTrue(!s.text.contains("diagnosis"))
    }

    @Test
    fun `no thanks during questioning does not end the conversation`() {
        val outs = play("en", "I have a headache for 2 days", "No, thanks")
        val second = outs.last()
        assertEquals(ConsultationPhase.QUESTIONING, second.state.phase)
        assertNotNull(second.cards.question)
    }

    @Test
    fun `feeling thirsty and urinating frequently triggers diagnostic questioning`() {
        val p = ConsultationEngine.prepare(
            TurnInput("I have been unusually thirsty and urinating frequently for the past few weeks, is something wrong with me?", "en", emptyList(), EngineState(), now = now)
        )
        assertEquals(ConsultationPhase.QUESTIONING, p.phaseForTurn)
        val o = ConsultationEngine.compose(p, ModelAnswer("Let's check a few details. Do you feel burning when you urinate?", provider = "firebase"))
        assertEquals(ConsultationPhase.QUESTIONING, o.state.phase)
        assertNotNull(o.cards.question)
    }

    @Test
    fun `uti diagnosis with negated back pain routes to urologist not orthopaedics`() {
        val hist = listOf(
            ChatTurn("u0", "user", "I am urinating frequently", 0),
            ChatTurn("a0", "assistant", "Any back pain?", 1),
            ChatTurn("u1", "user", "No back pain", 2),
        )
        val state = EngineState(phase = ConsultationPhase.QUESTIONING, questionsAsked = 13)
        val p = ConsultationEngine.prepare(TurnInput("Just mild burning", "en", hist, state, now = now))
        val model = ModelAnswer(
            reply = "Your symptoms fit a urinary tract infection.",
            conditions = listOf(ConditionDto("Urinary Tract Infection (UTI)", likelihood = "high")),
            prohibitedFood = listOf("Caffeine", "Spicy foods"),
            readyToConclude = true,
            specialist = "Urologist",
            provider = "firebase",
        )
        val o = ConsultationEngine.compose(p, model)
        assertEquals(ConsultationPhase.CONCLUDED, o.state.phase)
        assertEquals("Urologist", o.cards.doctor?.doctorTitle)
    }

    @Test
    fun `unusual personal complaint phrasing triggers questioning and conclusion maps all specialties`() {
        val p = ConsultationEngine.prepare(
            TurnInput("I've been experiencing blurred vision and eye strain for the past few days", "en", emptyList(), EngineState(), now = now)
        )
        assertEquals(ConsultationPhase.QUESTIONING, p.phaseForTurn)
        val o = ConsultationEngine.compose(p, ModelAnswer("When did the blurred vision start?", provider = "firebase"))
        assertNotNull(o.cards.question)

        // Conclusion with Gynaecologist specialist & PCOS condition maps cleanly via all-27-specialty resolver
        val p2 = ConsultationEngine.prepare(
            TurnInput("irregular cycles", "en", emptyList(), EngineState(phase = ConsultationPhase.QUESTIONING, questionsAsked = 13), now = now)
        )
        val o2 = ConsultationEngine.compose(p2, ModelAnswer(
            reply = "This matches PCOS.",
            conditions = listOf(ConditionDto("Polycystic Ovary Syndrome (PCOS)", likelihood = "high")),
            specialist = "Gynaecologist",
            readyToConclude = true,
            provider = "firebase",
        ))
        assertEquals(ConsultationPhase.CONCLUDED, o2.state.phase)
        assertEquals("Gynaecologist", o2.cards.doctor?.doctorTitle)
    }
}
