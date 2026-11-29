package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Reported on the phone: a nutrition question got "when did it start?", and knee pain after a stomach ache got
 * "where exactly is the belly discomfort?". Questions must follow what the person actually said.
 */
class RelevantQuestionsTest {
    private val now = LocalDateTime.of(2026, 11, 29, 11, 0)

    private fun run(vararg texts: String, lang: String = "en"): TurnOutput {
        var hist = emptyList<ChatTurn>(); var state = EngineState(); var out: TurnOutput? = null
        for (t in texts) {
            val o = ConsultationEngine.compose(ConsultationEngine.prepare(TurnInput(t, lang, hist, state, ProfileFacts(), now)), null)
            hist = hist + ChatTurn("u${hist.size}", "user", t, 0) + ChatTurn("a${hist.size}", "assistant", o.reply, 0, o.cards)
            state = o.state; out = o
        }
        return out!!
    }

    @Test fun `a general health question gets no symptom question`() {
        for (q in listOf("What should I eat to get better nutrition?", "How much protein do I need in a day?")) {
            val o = run(q)
            assertNull(q, o.cards.question)
            assertFalse(q, o.reply.contains("health problem would you like"))
            assertFalse(q, o.reply.contains("first start"))
        }
    }

    @Test fun `pain phrased naturally is recognised and routed`() {
        for (q in listOf("I have pain in my knee", "my knee hurts when I climb stairs", "my shoulder is aching", "pain in my lower back for 3 days")) {
            val o = run(q)
            assertTrue(q, o.cards.symptoms.isNotEmpty())
            assertTrue(q, o.cards.doctor?.title?.contains("Orthopaedic") == true)
            assertFalse(q, o.cards.question?.text.orEmpty().contains("belly"))
        }
        assertTrue(run("আমার হাঁটুতে ব্যথা ৫ দিন ধরে", lang = "bn").cards.symptoms.isNotEmpty())
        assertTrue(run("मेरे घुटने में दर्द है", lang = "hi").cards.symptoms.isNotEmpty())
    }

    @Test fun `a new complaint takes over the questions`() {
        val o = run("I have a stomach ache", "Actually now I have pain in my knee")
        val q = o.cards.question!!.text
        assertFalse(q, q.contains("belly") || q.contains("eating"))
        assertEquals("msk_trauma_radiation", o.cards.question!!.key)
        assertTrue("the stomach ache is still on record", o.cards.symptoms.any { it.name == "abdominal pain" })
    }

    @Test fun `normaliser rewrites in place and keeps durations attached`() {
        assertEquals("I have knee pain for 2 weeks", BodyPain.normalise("I have pain in my knee for 2 weeks"))
        assertEquals("knee pain when I climb stairs", BodyPain.normalise("my knee hurts when I climb stairs"))
        assertEquals("unrelated text stays", BodyPain.normalise("unrelated text stays"))
    }
}
