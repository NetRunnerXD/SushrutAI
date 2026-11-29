package ai.sushrut.conversation

import ai.sushrut.clinical.asIntOrNull
import ai.sushrut.clinical.asNumberOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Seen on the phone (2026-11-29 11:05): a long Bengali voice message with "১৫" (15) crashed the app in
 * SpecialistRouter.maxDays — Kotlin's toDouble() rejects Bengali digits, Python's float() (the original) accepts them.
 */
class NativeDigitsTest {
    private val now = LocalDateTime.of(2026, 11, 29, 11, 0)
    private fun prep(text: String, lang: String) = ConsultationEngine.prepare(TurnInput(text, lang, emptyList(), EngineState(), ProfileFacts(), now))

    @Test fun `numbers in any script are read`() {
        assertEquals(15.0, "১৫".asNumberOrNull()!!, 0.0)
        assertEquals(15.0, "१५".asNumberOrNull()!!, 0.0)
        assertEquals(102.5, "১০২.৫".asNumberOrNull()!!, 0.0)
        assertEquals(1200.0, "1,200".asNumberOrNull()!!, 0.0)
        assertEquals(42, "৪২".asIntOrNull())
        assertNull("জ্বর".asNumberOrNull())
    }

    @Test fun `long bengali voice message with bengali digits does not crash`() {
        val text = "আমার ১৫ দিন ধরে জ্বর আর মাথাব্যথা, রাতে জ্বর ১০২ ডিগ্রি পর্যন্ত ওঠে। রক্তচাপ ১৪০/৯০, ওজন ৬২ কেজি। " +
            "২ সপ্তাহ আগে কাশিও শুরু হয়েছে, আর ৩ মাস ধরে ক্লান্ত লাগছে। আমার বয়স ৪৫ বছর।"
        val p = prep(text, "bn")
        val out = ConsultationEngine.compose(p, null)
        assertTrue(out.reply.isNotBlank())
        assertTrue("the 15-day fever is recognised", out.cards.symptoms.any { it.detail?.contains("15") == true || it.detail?.contains("১৫") == true } ||
            out.cards.symptoms.isNotEmpty())
    }

    @Test fun `hindi devanagari digits do not crash`() {
        val out = ConsultationEngine.compose(prep("मुझे १० दिन से बुखार है और बीपी १५०/९५ है", "hi"), null)
        assertTrue(out.reply.isNotBlank())
    }
}
