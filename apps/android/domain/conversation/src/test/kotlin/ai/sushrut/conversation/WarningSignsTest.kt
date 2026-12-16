package ai.sushrut.conversation

import ai.sushrut.clinical.QuestionTopics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WarningSignsTest {
    private val now = java.time.LocalDateTime.of(2026, 12, 13, 10, 0)

    /** Plays a chat where each answer is chosen from the question just asked. */
    private fun chat(first: String, answer: (String) -> String, turns: Int = 8): List<TurnOutput> {
        val hist = mutableListOf<ChatTurn>()
        var state = EngineState()
        var said = first
        val outs = mutableListOf<TurnOutput>()
        repeat(turns) { i ->
            val out = ConsultationEngine.turn(TurnInput(said, "en", hist.toList(), state, ProfileFacts(), now))
            hist += ChatTurn("u$i", "user", said, i * 2L, classification = out.patientClassification)
            hist += ChatTurn("a$i", "assistant", out.reply, i * 2L + 1, out.cards, out.assistantClassification)
            state = out.state
            outs += out
            val q = out.cards.question ?: return outs
            said = answer(q.key.orEmpty())
        }
        return outs
    }

    @Test fun `answers confirm only the signs they name without a negation`() {
        val q = "Did this headache start suddenly and very severely, or come with blurred or double vision?"
        assertEquals(setOf("sudden severe headache"),
            QuestionTopics.confirmed(q, "It came suddenly, but I don't see anything blurred or with a double vision."))
        assertEquals(emptySet<String>(), QuestionTopics.confirmed(q, "No, nothing like that."))
        val d = "Along with the trouble swallowing, have you lost weight without trying, vomited blood, or is it getting steadily worse?"
        assertEquals(setOf("worsening"),
            QuestionTopics.confirmed(d, "No, I have yes, I have it's getting steadily worse, but I haven't vomited anything."))
        // A bare "yes" to a list of several signs says too little; to a single sign it confirms it
        assertEquals(emptySet<String>(), QuestionTopics.confirmed("Any stiff neck or rash?", "yes"))
        assertEquals(setOf("fainting"), QuestionTopics.confirmed("Have you fainted?", "yes"))
        assertEquals(setOf("bleeding"), QuestionTopics.confirmed("জ্বরের সাথে কি মাড়ি থেকে রক্ত পড়ছে?", "হ্যাঁ, মাড়ি থেকে রক্ত পড়ছে"))
        assertEquals(emptySet<String>(), QuestionTopics.confirmed("জ্বরের সাথে কি মাড়ি থেকে রক্ত পড়ছে?", "না, মাড়ি থেকে রক্ত পড়ছে না"))
    }

    @Test fun `no question repeats signs an earlier question already asked about`() {
        for (opening in listOf(
            "I have fever and headache for the past few days and trouble swallowing",
            "I have a headache and fever since 3 days",
            "I have fever, vomiting and loose motions for 2 days",
            "I have chest pain and breathlessness when I walk",
        )) {
            val outs = chat(opening, { "No, nothing like that." })
            val asked = mutableSetOf<String>()
            for (o in outs) {
                val q = o.cards.question?.text ?: continue
                assertFalse("$opening: \"$q\" repeats $asked", QuestionTopics.covered(q, asked))
                asked += QuestionTopics.of(q)
            }
        }
    }

    @Test fun `a confirmed warning sign is said first and makes the visit urgent`() {
        val outs = chat("I have fever and headache for the past few days, I feel weak", { key ->
            if (key == "rf_headache_neuro") "It came suddenly, but no blurred vision" else "No, nothing like that."
        }, turns = 16)
        val i = outs.indexOfFirst { o -> o.reply.contains("warning sign") }
        assertTrue(outs.joinToString("\n") { it.reply }, i >= 0)
        val warned = outs[i]
        assertTrue(warned.reply, warned.reply.startsWith("Sudden severe headache is a warning sign, so please see a doctor today."))
        if (warned.cards.question != null) assertTrue(warned.reply, warned.reply.trimEnd().endsWith("?"))
        // The doctor card, whenever it comes, says today
        outs.mapNotNull { it.cards.doctor }.forEach { assertTrue(it.toString(), it.timing?.contains("today") == true) }
    }

    @Test fun `empty openers are dropped from follow-up turns`() {
        assertEquals("Have you measured your temperature?",
            Persona.tidy("That helps narrow things down. Have you measured your temperature?", questioning = true))
        assertEquals("Have you measured your temperature?",
            Persona.tidy("Progressive difficulty swallowing requires careful attention. Have you measured your temperature?", questioning = true))
        val kept = "Fever with a rash can point to dengue. Any bleeding from the gums?"
        assertEquals(kept, Persona.tidy(kept, questioning = true))
    }
}
