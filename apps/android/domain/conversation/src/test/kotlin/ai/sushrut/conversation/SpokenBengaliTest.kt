package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real Bengali voice transcripts that found no symptom, so the consultation never started its questions. */
class SpokenBengaliTest {
    private fun prep(text: String) = ConsultationEngine.prepare(TurnInput(text, "bn", emptyList(), EngineState(), ProfileFacts()))

    @Test
    fun `spoken spellings of a headache, poor appetite and poor sleep start the questions`() {
        val p = prep("আমার বিগত দিন ধরে আমার খুবই মাথা ব্যাথা করছে এবং আমার রাতে খাবার দাবার খেতে ইচ্ছা করছে না। " +
            "আমার সকালবেলা খুব মাথা যন্ত্রণা করছে, রাতে ঘুমাতে পারছি না। তো আমার কি সমস্যা হয়েছে?")
        assertEquals(setOf("headache", "loss of appetite", "insomnia"), p.ext.symptoms.map { it.name }.toSet())
        assertEquals(ConsultationPhase.QUESTIONING, p.aiRequest().facts.phase)
        assertNotNull(LiveTriage.turn(p, null, "direct").question)
        listOf("আমার মাথায় যন্ত্রণা হচ্ছে।", "মাথা ধরেছে সকাল থেকে", "সর মেং বহুত দর্দ").take(2).forEach {
            assertTrue(it, prep(it).ext.symptoms.any { s -> s.name == "headache" })
        }
        assertTrue(prep("রাতে ঘুম আসছে না, খেতে ইচ্ছে করছে না।").hasComplaint)
    }

    @Test
    fun `my body feels strange is a vague opener that gets the opening question`() {
        listOf("আমার শরীরটা যেন কেমন একটা করছে।", "আমার শরীরটা কেমন একটা লাগছে।", "আমার শরীরটা একটা করছে।").forEach {
            val p = prep(it)
            assertNotNull(it, p.opening)
            assertNotNull(it, LiveTriage.turn(p, null, "direct").question)
        }
    }
}
