package ai.sushrut.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntroTest {
    @Test fun introPlaysOncePerConversation() {
        val intro = IntroOnce()
        assertFalse(intro.played)
        assertTrue(intro.claim())
        assertTrue(intro.played)
        // A reconnect or a restart after a settings change doesn't introduce again
        assertFalse(intro.claim()); assertFalse(intro.claim())
        intro.reset()
        assertTrue(intro.claim())
    }

    @Test fun captionGrowsWordByWord() {
        val c = IntroOnce.captions("Hi, I'm Sushrut AI.")
        assertEquals(listOf("Hi,", "Hi, I'm", "Hi, I'm Sushrut", "Hi, I'm Sushrut AI."), c)
        assertTrue(IntroOnce.wordMs(2f) < IntroOnce.wordMs(0.9f))
    }

    @Test fun backlogKeepsTheLatestSpeech() {
        val b = MicBacklog(300)
        repeat(20) { i -> b.add(ShortArray(FRAME_SAMPLES) { i.toShort() }) }
        assertEquals(300, b.durationMs)
        b.keepLast(90)
        val left = b.drain()
        assertEquals(3, left.size)
        assertEquals(19.toShort(), left.last()[0])
        assertEquals(0, b.durationMs)
    }
}
