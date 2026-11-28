package ai.sushrut.ai

import ai.sushrut.voice.Pcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTalkTest {
    @Test fun instructionRequiresTheCheckedToolAndTheEmergencyLine() {
        val text = LiveTalk.instruction("bn", elderly = true, context = "Patient: মাথা ব্যথা")
        assertTrue(text.contains("answer_health_question"))
        assertTrue(text.contains("speak only the text"))
        assertTrue(text.contains("108"))
        assertTrue(text.contains("Bengali"))
        assertTrue(text.contains("ELDERLY"))
        assertTrue(text.contains("মাথা ব্যথা"))
        assertFalse(LiveTalk.instruction("en", elderly = false, context = "").contains("ELDERLY"))
    }

    @Test fun selfEchoNeedsARealOverlap() {
        assertFalse(LiveTalk.isSelfEcho("হ্যাঁ", "আপনার মাথা ব্যথা কবে থেকে"))
        assertTrue(LiveTalk.isSelfEcho(
            "your headache started three days ago",
            "Your headache started three days ago. Does it throb?",
        ))
        assertFalse(LiveTalk.isSelfEcho("I also feel sick in the morning", "Does the headache throb?"))
    }

    @Test fun sampleRateParsesTheMimeAndDefaultsTo24k() {
        assertEquals(24000, LiveTalk.sampleRate("audio/pcm;rate=24000"))
        assertEquals(24000, LiveTalk.sampleRate("audio/pcm"))
    }

    @Test fun pcm16RoundTripKeepsTheSamples() {
        val samples = shortArrayOf(0, 1, -1, 32767, -32768)
        assertEquals(samples.toList(), Pcm.fromPcm16le(Pcm.pcm16le(samples)).toList())
    }

    /** Real close reasons from Google, seen with tools/live_probe.py. */
    @org.junit.Test fun `live refusals are explained in plain words`() {
        val format = "Channel was closed by the server. Details: * BidiGenerateContentRequest.setup.model: unexpected model name format\n"
        org.junit.Assert.assertTrue(LiveTalk.plainReason(format).startsWith("the Live voice model set in Settings isn't a valid model"))
        val missing = "Channel was closed by the server. Details: models/gemini-9.9-live is not found for API version v1main, or is not supported for bidiGenerateContent."
        org.junit.Assert.assertTrue(LiveTalk.plainReason(missing).startsWith("the Live voice model"))
        assertEquals("Gemini's usage limit is used up for now", LiveTalk.plainReason("Details: You exceeded your current quota"))
        assertEquals("something else", LiveTalk.plainReason("Channel was closed by the server. Details: something else"))
    }

    @Test fun toolArgsAreRepairedNotDropped() {
        val j = kotlinx.serialization.json.Json
        fun args(raw: String) = j.parseToJsonElement(raw).let { it as kotlinx.serialization.json.JsonObject }
        // Proper arrays
        val ok = LiveTalk.toolArgs(args("""{"possible_conditions":["Migraine"," Tension headache "],"self_care":["Rest"],"watch_for":[]}"""))
        assertEquals(listOf("Migraine", "Tension headache"), ok.lists["possible_conditions"])
        assertEquals(emptyList<String>(), ok.lists["watch_for"])
        // One string instead of an array, objects instead of strings, and alias keys
        val messy = LiveTalk.toolArgs(args("""{"conditions":"Migraine, Sinusitis","tips":[{"name":"Rest"},{"text":"Drink water"}],"red_flags":"Stiff neck; Fainting"}"""))
        assertEquals(listOf("Migraine", "Sinusitis"), messy.lists["possible_conditions"])
        assertEquals(listOf("Rest", "Drink water"), messy.lists["self_care"])
        assertEquals(listOf("Stiff neck", "Fainting"), messy.lists["watch_for"])
        assertEquals("my head hurts", LiveTalk.toolArgs(args("""{"question":" my head hurts "}""")).question)
    }

    @Test fun nativeInstructionMakesToolsAndAppQuestionsMandatory() {
        val t = LiveTalk.nativeInstruction("en", elderly = false, context = "")
        assertTrue(t.contains("ALWAYS call ${LiveTalk.FACTS_TOOL}"))
        assertTrue(t.contains("ALWAYS call ${LiveTalk.CARDS_TOOL}"))
        assertTrue(t.contains("Never invent your own questions"))
        assertTrue(t.contains("APP CONTEXT"))
        assertTrue(t.contains("already told, do not mention them again"))
    }
}
