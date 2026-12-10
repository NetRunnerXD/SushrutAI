package ai.sushrut.conversation

import ai.sushrut.clinical.DiagnoseDepth
import ai.sushrut.clinical.QuestionLoop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** From a real live consultation: a question asked twice, and a spoken specialist that the card contradicted. */
class LiveConsistencyTest {
    private val now = LocalDateTime.of(2026, 12, 8, 12, 0)
    private val profile = ProfileFacts(ageYears = 20, sex = "male")

    private val q = "এই মাথাব্যথা কি হঠাৎ খুব তীব্রভাবে শুরু হয়েছে, বা চোখে ঝাপসা বা দুটো করে দেখছেন?"

    @Test
    fun `a reply cut off while asking the question counts as asking it`() {
        val cut = "আগে ওই লক্ষণগুলো না থাকা ভালো কথা। তবে আমার আরও একটা প্রশ্ন আছে। এই মাথাব্যথা কি হঠাৎ"
        assertTrue(QuestionLoop.replyAsks(cut, q))
        assertTrue(QuestionLoop.replyAsks("Got it. Is the pain worse in the morning?", "Does anything make it better?"))
        assertTrue(QuestionLoop.replyAsks("Thanks. Did the headache start suddenly", "Did this headache start suddenly and very severely?"))
        // A finished statement with no question still gets the app's question
        assertFalse(QuestionLoop.replyAsks("That is reassuring to hear.", q))
        assertFalse(QuestionLoop.replyAsks("Got it, thank you for sharing that.", "Have you been able to drink enough water?"))
    }

    @Test
    fun `the saved reply does not keep the half question in front of the full one`() {
        val cut = "আগে ওই লক্ষণগুলো না থাকা ভালো কথা। এই মাথাব্যথা কি হঠাৎ"
        val (final, asked) = QuestionLoop.ensureQuestionTurn(cut, "bn", priorityQuestion = q)
        assertEquals(q, asked)
        assertEquals(1, Regex("এই মাথাব্যথা কি হঠাৎ").findAll(final).count())
        assertTrue(final.startsWith("আগে ওই লক্ষণগুলো না থাকা ভালো কথা।"))
    }

    @Test
    fun `the specialist named aloud is recognised in English, Bengali and Hindi`() {
        assertEquals("Infectious Disease", SpokenSpecialist.find("আপনি একজন ফিজিশিয়ান বা ইনফেকশাস ডিজিজ স্পেশালিস্টের পরামর্শ নিন।"))
        assertEquals("Neurology", SpokenSpecialist.find("Please see a neurologist within a week."))
        assertEquals("ENT", SpokenSpecialist.find("You should consult an ENT Specialist Otorhinolaryngologist within the next week."))
        assertEquals("Cardiology", SpokenSpecialist.find("कृपया एक हृदय रोग विशेषज्ञ को दिखाएँ।"))
        assertEquals("General Medicine", SpokenSpecialist.find("Please see a general physician."))
        assertNull(SpokenSpecialist.find("The patient should rest and drink water."))   // "ent" inside "patient" is not ENT
        assertEquals("Dentistry", SpokenSpecialist.find("Please see a dentist."))
    }

    @Test
    fun `with fever the headache screen doesn't re-ask the stiff neck and fever`() {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        val asked = listOf("I have had a headache for two days and I had a fever last week", "no", "no", "no", "no").map { m ->
            val out = ConsultationEngine.turn(TurnInput(m, "en", hist.toList(), state, profile, now, DiagnoseDepth.MEDIUM))
            hist += ChatTurn("u${hist.size}", "user", m, hist.size.toLong(), classification = out.patientClassification)
            hist += ChatTurn("a${hist.size}", "assistant", out.reply, hist.size.toLong(), out.cards, out.assistantClassification)
            state = out.state
            out.cards.question
        }.filterNotNull()
        val neuro = asked.firstOrNull { it.key == "rf_headache_neuro" }
        assertTrue("asked: ${asked.map { it.key }}", neuro != null); neuro!!
        assertFalse(neuro.text, "neck" in neuro.text.lowercase())
        assertFalse(neuro.text, "fever" in neuro.text.lowercase())
    }

    @Test
    fun `a live conclusion's doctor card follows the specialist the voice named`() {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        val msgs = listOf("I have had a headache for two days and I had a fever of 102 last week", "no", "it started slowly",
            "it throbs on my forehead", "I am 20", "no", "no", "no", "no", "no", "no", "no")
        val spoken = "This may be linked to a viral fever or sinusitis. Please see an infectious disease specialist within a week, " +
            "rest well and drink plenty of water."
        var doctor: String? = null
        for (m in msgs) {
            val p = ConsultationEngine.prepare(TurnInput(m, "en", hist.toList(), state, profile, now, DiagnoseDepth.SHORT))
            val concluding = p.aiRequest().facts.allowDiagnosisAndCards
            val out = ConsultationEngine.compose(p, ModelAnswer(
                reply = if (concluding) spoken else "Thanks for telling me.",
                conditions = if (concluding) listOf(ConditionDto("Viral fever"), ConditionDto("Sinusitis")) else emptyList(),
                provider = "live", readyToConclude = concluding), concise = true)
            hist += ChatTurn("u${hist.size}", "user", m, hist.size.toLong(), classification = out.patientClassification)
            hist += ChatTurn("a${hist.size}", "assistant", out.reply, hist.size.toLong(), out.cards, out.assistantClassification)
            state = out.state
            if (concluding) {
                doctor = out.cards.doctor?.title
                assertFalse(out.reply, "neurologist" in out.reply.lowercase())
                break
            }
        }
        assertTrue("doctor card: $doctor", doctor?.contains("Infectious", ignoreCase = true) == true)
    }
}
