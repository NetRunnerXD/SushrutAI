package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingPromptsTest {
    @Test fun completedArrayWaitsForTheClosingBracket() {
        val partial = """{"reply":"Hi","possible_conditions":[{"name":"Migraine [common]","likelihood":"high"},{"name":"Tens"""
        assertNull(Prompts.completedArray(partial, "possible_conditions"))
        val done = partial + """ion"}],"self_care":["Rest"""
        assertEquals("""[{"name":"Migraine [common]","likelihood":"high"},{"name":"Tension"}]""", Prompts.completedArray(done, "possible_conditions"))
        assertNull(Prompts.completedArray(done, "self_care"))
        assertNull(Prompts.completedArray(done, "watch_for"))
    }

    @Test fun shortenKeepsShortRepliesWhole() {
        val r = "Rest in a dark room. Sip water."
        assertEquals(r to null, Prompts.shorten(r))
    }

    @Test fun shortenMovesTheOverflowToMore() {
        val s = "This sentence has exactly ten words in it, see here."
        val reply = List(10) { s }.joinToString(" ")
        val (kept, more) = Prompts.shorten(reply, maxWords = 30)
        assertEquals(3, kept.split(". ").size)
        assertTrue(more!!.startsWith("This sentence"))
        assertEquals(reply, "$kept $more")
    }
}
