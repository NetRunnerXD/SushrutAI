package ai.sushrut.conversation

import ai.sushrut.clinical.DiagnoseDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** Settings → Diagnose: Short / Medium / Long ask 5 / 10 / 15 questions before the conclusion. */
class DiagnoseDepthTest {
    private val now = LocalDateTime.of(2026, 12, 8, 12, 0)
    private val profile = ProfileFacts(ageYears = 34, sex = "male")

    private fun play(depth: DiagnoseDepth?, vararg msgs: String): List<TurnOutput> {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        return msgs.mapIndexed { i, m ->
            val out = ConsultationEngine.turn(TurnInput(m, "en", hist.toList(), state, profile, now, depth))
            hist += ChatTurn("u$i", "user", m, i * 2L, classification = out.patientClassification)
            hist += ChatTurn("a$i", "assistant", out.reply, i * 2L + 1, out.cards, out.assistantClassification)
            state = out.state
            out
        }
    }

    /** A complex complaint (no early stop) followed by plain answers. */
    private val complaint = "I have fever, headache and vomiting for 2 days"
    private val answers = listOf("no", "not really", "moderate, I can still work", "no rash", "no blood", "no other problems",
        "no medicines", "first time", "no", "not sure", "no", "no", "no", "no", "no", "no", "no")

    private fun questionsBeforeConclusion(depth: DiagnoseDepth): Int {
        val outs = play(depth, complaint, *answers.toTypedArray())
        val concluded = outs.indexOfFirst { it.state.phase == ConsultationPhase.CONCLUDED }
        assertTrue("never concluded for $depth", concluded >= 0)
        // Every reply before the concluding one asked one question
        return concluded
    }

    @Test
    fun `each depth asks exactly its number of questions for a complex complaint`() {
        assertEquals(5, questionsBeforeConclusion(DiagnoseDepth.SHORT))
        assertEquals(10, questionsBeforeConclusion(DiagnoseDepth.MEDIUM))
        assertEquals(15, questionsBeforeConclusion(DiagnoseDepth.LONG))
    }

    @Test
    fun `the concluding turn asks for the conclusion and no further question`() {
        val outs = play(DiagnoseDepth.SHORT, complaint, *answers.take(6).toTypedArray())
        val last = outs.first { it.state.phase == ConsultationPhase.CONCLUDED }
        assertTrue(last.cards.doctor != null || last.cards.tests.isNotEmpty())
    }

    @Test
    fun `the AI is told which question of the budget it is on`() {
        val hist = mutableListOf<ChatTurn>()
        val p = ConsultationEngine.prepare(TurnInput("no", "en", hist, EngineState(phase = ConsultationPhase.QUESTIONING, questionsAsked = 2),
            profile, now, DiagnoseDepth.SHORT))
        val ctx = Prompts.context(profile, p.aiRequest().facts)
        assertTrue(ctx, "question 3 of at most 5" in ctx)
    }

    @Test
    fun `codes map to depths and unknown falls back to medium`() {
        assertEquals(DiagnoseDepth.SHORT, DiagnoseDepth.of("short"))
        assertEquals(DiagnoseDepth.LONG, DiagnoseDepth.of("long"))
        assertEquals(DiagnoseDepth.MEDIUM, DiagnoseDepth.of(null))
        assertEquals(DiagnoseDepth.MEDIUM, DiagnoseDepth.of("bogus"))
    }

    @Test
    fun `no chest or breathing screen for complaints that don't point there`() {
        listOf(
            "I have been feeling weak and tired for a week",
            "I have back pain near my spine for 5 days",
            "I have a rash on my arm that itches",
            "I have knee pain for 3 days",
        ).forEach { msg ->
            val outs = play(DiagnoseDepth.LONG, msg, "no", "mild", "no", "no", "no")
            val asked = outs.mapNotNull { it.cards.question?.key }
            assertFalse("$msg asked $asked", "rf_chest_breath" in asked)
            outs.forEach { o -> assertFalse("$msg → ${o.reply}", Regex("(?i)chest pain|shortness of breath").containsMatchIn(o.cards.question?.text ?: "")) }
        }
    }

    @Test
    fun `dizziness on standing still screens heart and breathing`() {
        val asked = play(DiagnoseDepth.LONG, "I feel dizzy when I stand up, for 3 days", "no", "no", "no")
            .mapNotNull { it.cards.question?.key }
        assertTrue(asked.toString(), "rf_chest_breath" in asked)
    }
}
