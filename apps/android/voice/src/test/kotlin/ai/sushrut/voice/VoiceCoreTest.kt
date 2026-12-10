package ai.sushrut.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class VoiceCoreTest {
    private val rnd = Random(7)
    private fun quiet() = ShortArray(FRAME_SAMPLES) { (rnd.nextInt(-60, 60)).toShort() }           // room noise ≈ 0.001
    private fun speech(amp: Double = 0.25) = ShortArray(FRAME_SAMPLES) { (sin(2 * PI * 220 * it / MIC_RATE) * amp * 32767).toInt().toShort() }

    /** Feeds [ms] of frames and returns the events. */
    private fun Vad.feed(ms: Int, speaking: Boolean = false, f: () -> ShortArray): List<VadEvent> =
        (0 until ms / FRAME_MS).mapNotNull { process(f(), speaking) }

    @Test fun `speech then a pause makes one utterance with pre-roll`() {
        val v = Vad()
        v.feed(1500) { quiet() }
        val ev = v.feed(1200) { speech() } + v.feed(2100) { quiet() }
        assertEquals(VadEvent.SpeechStarted, ev.first())
        val u = ev.filterIsInstance<VadEvent.Utterance>().single()
        val ms = u.pcm.size * 1000 / MIC_RATE
        // 1.2 s of speech + up to 800 ms pre-roll + the 2 s pause tail
        assertTrue("utterance $ms ms", ms in 3200..4100)
    }

    @Test fun `a short cough is not a turn`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        val ev = v.feed(240) { speech(0.4) } + v.feed(2500) { quiet() }
        assertTrue(ev.none { it is VadEvent.Utterance })
    }

    @Test fun `quiet room never triggers`() {
        val v = Vad()
        assertTrue(v.feed(10_000) { quiet() }.isEmpty())
    }

    @Test fun `elderly mode waits longer before ending the turn`() {
        val v = Vad(VadConfig.ELDERLY, elderly = true)
        v.feed(1000) { quiet() }
        val ev = v.feed(900) { speech(0.06) } + v.feed(2400) { quiet() }
        assertTrue("2.4 s pause is still the same turn", ev.none { it is VadEvent.Utterance })
        assertTrue(v.feed(900) { quiet() }.any { it is VadEvent.Utterance })
    }

    @Test fun `soft elderly voice is heard, the same voice is below the general gate`() {
        // The noise floor settles over a few seconds of room sound before the patient speaks
        val elder = Vad(VadConfig.ELDERLY, elderly = true).apply { feed(4000) { quiet() } }
        assertTrue(elder.feed(600) { speech(0.022) }.contains(VadEvent.SpeechStarted))
        val general = Vad().apply { feed(4000) { quiet() } }
        assertTrue(general.feed(600) { speech(0.022) }.isEmpty())
    }

    @Test fun `barge-in needs sustained loud speech while the assistant speaks`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        // Echo-level sound during the reply never interrupts
        assertTrue(v.feed(2000, speaking = true) { speech(0.04) }.isEmpty())
        // A loud 200 ms blip is not enough
        assertTrue(v.feed(210, speaking = true) { speech(0.3) }.isEmpty())
        v.feed(300, speaking = true) { quiet() }
        // Sustained talking interrupts once
        val ev = v.feed(600, speaking = true) { speech(0.3) }
        assertEquals(1, ev.count { it == VadEvent.BargeIn })
    }

    /** Seen on the phone: the readout itself, picked up by the mic, kept interrupting the reply. */
    @Test fun `the reply's own echo never interrupts, even when loud`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        // Echo as loud as the reply (no echo cancellation): rms ≈ 0.18 with the reply at ≈ 0.2
        val echo = (0 until 3000 / FRAME_MS).mapNotNull { v.process(speech(0.25), true, echoRms = 0.2f, echoFactor = 0.95f) }
        assertTrue(echo.isEmpty())
        // The person talking clearly over it still interrupts
        val talk = (0 until 900 / FRAME_MS).mapNotNull { v.process(speech(0.6), true, echoRms = 0.2f, echoFactor = 0.95f) }
        assertEquals(1, talk.count { it == VadEvent.BargeIn })
    }

    @Test fun `a normal voice interrupts a loud reply once the phone has learnt it hears little of its speaker`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        // Loud reply (≈0.2), but the mic only picks up a faint echo (≈0.02): the old fixed 1.1× gate needed 0.22
        val echo = (0 until 2000 / FRAME_MS).mapNotNull { v.process(speech(0.03), true, echoRms = 0.2f, echoFactor = 1.1f) }
        assertTrue(echo.isEmpty())
        // Speaking at an ordinary level (≈0.1) now interrupts
        val talk = (0 until 900 / FRAME_MS).mapNotNull { v.process(speech(0.14), true, echoRms = 0.2f, echoFactor = 1.1f) }
        assertEquals(1, talk.count { it == VadEvent.BargeIn })
    }

    @Test fun `choppy short words still interrupt (gaps between syllables don't reset the count)`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        v.feed(600, speaking = true) { quiet() }
        // "Wait, — stop" : 120 ms of voice, 60 ms dip, repeated
        val ev = (0 until 4).flatMap { v.feed(120, speaking = true) { speech(0.3) } + v.feed(60, speaking = true) { quiet() } }
        assertTrue(ev.contains(VadEvent.BargeIn))
    }

    @Test fun `the assistant's own onset cannot interrupt`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        assertTrue(v.feed(180, speaking = true) { speech(0.5) }.isEmpty())
    }

    @Test fun `after barge-in the patient's words become the next utterance`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        val ev = v.feed(800, speaking = true) { speech(0.3) } + v.feed(900) { speech(0.3) } + v.feed(2100) { quiet() }
        assertTrue(ev.contains(VadEvent.BargeIn))
        assertNotNull(ev.filterIsInstance<VadEvent.Utterance>().singleOrNull())
    }

    @Test fun `an interruption keeps its first words from before it was detected`() {
        val v = Vad()
        v.feed(1000) { quiet() }
        v.feed(900, speaking = true) { quiet() }
        // "Wait, stop —" starts quietly-ish under the echo gate, then the patient speaks up
        val ev = v.feed(1200, speaking = true) { speech(0.3) } + v.feed(600) { speech(0.3) } + v.feed(2100) { quiet() }
        assertTrue(ev.contains(VadEvent.BargeIn))
        val ms = ev.filterIsInstance<VadEvent.Utterance>().single().pcm.size * 1000 / MIC_RATE
        // 1.5 s kept from the reply period + 0.6 s after + the 2 s pause
        assertTrue("utterance $ms ms", ms >= 4000)
    }

    @Test fun `wav round trip and resampling to 16 kHz mono`() {
        val s = ShortArray(4800) { (it % 100 * 100).toShort() }
        val w = Pcm.parseWav(Pcm.wav(s, 24_000))!!
        assertEquals(24_000, w.rate)
        assertEquals(s.toList(), w.samples.toList())
        assertEquals(3200, Pcm.toMic(w).size)
        assertNull(Pcm.parseWav(ByteArray(10)))
    }

    @Test fun `state machine follows a full voice turn and an interruption`() {
        var s = VoiceState.IDLE
        fun go(e: VoiceEvent) { s = VoiceMachine.reduce(s, e) }
        go(VoiceEvent.Start); assertEquals(VoiceState.LISTENING, s)
        go(VoiceEvent.SpeechStarted); assertEquals(VoiceState.SPEECH_DETECTED, s)
        go(VoiceEvent.UtteranceReady); assertEquals(VoiceState.TRANSCRIBING, s)
        go(VoiceEvent.Transcribed("I have a headache")); assertEquals(VoiceState.UNDERSTANDING, s)
        go(VoiceEvent.ReplyReady); assertEquals(VoiceState.SPEAKING, s)
        go(VoiceEvent.BargeIn); assertEquals(VoiceState.INTERRUPTED, s)
        go(VoiceEvent.UtteranceReady); assertEquals(VoiceState.TRANSCRIBING, s)
        go(VoiceEvent.Transcribed("  ")); assertEquals("empty transcript → keep listening", VoiceState.LISTENING, s)
        go(VoiceEvent.BargeIn); assertEquals("barge-in only while speaking", VoiceState.LISTENING, s)
        go(VoiceEvent.Pause); assertEquals(VoiceState.PAUSED, s)
        go(VoiceEvent.SpeechStarted); assertEquals("paused ignores speech", VoiceState.PAUSED, s)
        go(VoiceEvent.Resume); assertEquals(VoiceState.LISTENING, s)
        go(VoiceEvent.Failed("x")); assertEquals(VoiceState.ERROR, s)
        go(VoiceEvent.Stop); assertEquals(VoiceState.IDLE, s)
    }

    @Test fun `markup is not read aloud`() {
        assertEquals("Drink water.\nRest", speakable("**Drink water.**\n• Rest"))
    }
}
