package ai.sushrut.app

import ai.sushrut.app.voice.IntroClip
import ai.sushrut.conversation.Languages
import ai.sushrut.conversation.Persona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every app language has its recorded introduction, saying exactly the words shown and used as the hello reply. */
class IntroClipTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    @Test fun `every language has a clip that matches the caption`() {
        for (lang in Languages.SUPPORTED) {
            val audio = File(main, "res/raw/intro_$lang.m4a")
            assertTrue("$lang audio", audio.isFile && audio.length() in 20_000..400_000)
            val clip = IntroClip.parse(File(main, "assets/intro/$lang.json").readText())
            assertEquals("$lang text", Persona.intro(lang), clip.text)
            val words = clip.text.split(Regex("\\s+"))
            assertEquals("$lang word timings", words.size, clip.words.size)
            assertEquals(0, clip.words.first())
            assertTrue("$lang timings rise", clip.words.zipWithNext().all { (a, b) -> b > a })
            assertTrue("$lang last word inside the clip", clip.words.last() < clip.durationMs)
            assertTrue("$lang envelope", clip.envelope.size * clip.frameMs in (clip.durationMs - 60)..(clip.durationMs + 60))
            assertTrue("$lang length", clip.durationMs in 5_000..25_000)
        }
    }

    @Test fun `caption and level follow the position`() {
        val c = IntroClip("en", "Hello! I'm Sushrut AI.", durationMs = 2000, words = listOf(0, 500, 900, 1400), envelope = listOf(0, 50, 100))
        assertEquals("Hello!", c.captionAt(0))
        assertEquals("Hello! I'm Sushrut", c.captionAt(1000))
        assertEquals("Hello! I'm Sushrut AI.", c.captionAt(5000))
        assertEquals(0.5f, c.levelAt(40))
        assertEquals(0f, c.levelAt(9999))
    }
}
