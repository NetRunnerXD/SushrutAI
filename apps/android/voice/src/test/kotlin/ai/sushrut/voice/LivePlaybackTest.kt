package ai.sushrut.voice

import android.media.AudioAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A Live conversation driven on the JVM across many turns: barge-ins, server interrupts (what a context note sent
 * mid-generation causes), route changes (call → media fallback rebuilds the track), a track that dies, a pause.
 * Every model turn must be accepted by the gate, reach a playing sink, and have all its frames written.
 */
class LivePlaybackTest {
    private val usages = intArrayOf(AudioAttributes.USAGE_VOICE_COMMUNICATION)   // the route's usage, switchable

    /** A fake AudioTrack: plays instantly, can be killed, records what it got. */
    private class FakeSink(override val rate: Int, override val usage: Int) : PcmSink {
        @Volatile var started = false
        @Volatile var released = false
        @Volatile var dead = false
        @Volatile var frames = 0L
        @Volatile var playingWhileWritten = true
        override val isPlaying get() = started && !released
        override val isAlive get() = !released && !dead
        override val headFrames get() = frames
        override fun play() { check(!released) { "play() on a released track" }; started = true }
        override fun write(samples: ShortArray, off: Int, n: Int): Int {
            if (released) return -6
            if (dead) return -6                 // AudioTrack.ERROR_DEAD_OBJECT
            if (!started) playingWhileWritten = false
            frames += n
            return n
        }
        override fun pauseAndFlush() { started = false }
        override fun release() { released = true; started = false }
    }

    private val sinks = CopyOnWriteArrayList<FakeSink>()
    private val player = PcmStreamPlayer(null, { rate, usage -> FakeSink(rate, usage).also { sinks += it } }, { usages[0] })
    private val gateFlag = AtomicBoolean(false)
    private val log = CopyOnWriteArrayList<String>()
    private val gate = LiveAudioGate(native = true, open = gateFlag) { log += it }
    private var paused = false
    private val turnFrames = HashMap<Int, Long>()
    private var played = 0

    private fun waitFor(what: String, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 3_000
        while (!cond()) { check(System.currentTimeMillis() < until) { "timed out: $what (${player.describe()})" }; Thread.sleep(5) }
    }

    /** Gemini streams one answer of [chunks] × 100 ms at 24 kHz; returns the frames the gate let through. */
    private fun answer(chunks: Int = 5, rate: Int = 24_000): Long {
        val before = player.framesTotal
        var accepted = 0L
        repeat(chunks) {
            val pcm = ShortArray(rate / 10) { i -> ((i % 50) * 300).toShort() }
            if (gate.accept(paused) { n -> turnFrames[n] = 0 }) { player.write(pcm, rate); accepted += pcm.size }
        }
        if (accepted > 0) {
            waitFor("frames written") { player.framesTotal - before >= accepted }
            turnFrames[gate.turns] = player.framesTotal - before
            assertTrue("the track plays while this turn is written", sinks.last().isPlaying && sinks.last().playingWhileWritten)
            played++
        }
        return accepted
    }

    @Test fun everyTurnIsHeardAcrossInterruptsRouteChangesAndDeadTracks() {
        // 1: plain question and answer
        gate.onHeard(); assertTrue(answer() > 0); gate.onTurnComplete()
        // 2: plain again (the two that worked on the phone)
        gate.onHeard(); assertTrue(answer() > 0); gate.onTurnComplete()
        // 3: the phone mis-detects the loudspeaker's echo as a barge-in mid-answer
        gate.onHeard(); assertTrue(answer(3) > 0)
        gate.onBargeIn(); player.stop()
        assertEquals("the rest of the talked-over answer is dropped", 0, answer(2))
        gate.onServerInterrupted()                   // server ends that generation
        // 4: the answer after the interruption must be heard (v5.1: silent from here on)
        assertTrue("answer after a barge-in plays", answer() > 0); gate.onTurnComplete()
        // 5: a context note mid-generation makes the server interrupt; the regenerated answer must play
        gate.onHeard(); assertTrue(answer(2) > 0)
        gate.onServerInterrupted(); player.stop()
        assertTrue("regenerated answer plays", answer() > 0); gate.onTurnComplete()
        // 6: the route falls back from call mode to media: the track is rebuilt with the new usage
        usages[0] = AudioAttributes.USAGE_MEDIA
        gate.onHeard(); assertTrue(answer() > 0); gate.onTurnComplete()
        assertEquals(AudioAttributes.USAGE_MEDIA, sinks.last().usage)
        // 7: the track dies (route change / audio server restart): the player rebuilds it and nothing is lost
        sinks.last().dead = true
        gate.onHeard(); assertTrue(answer() > 0); gate.onTurnComplete()
        // 8: someone stops the track (e.g. paused by the platform) without releasing it: it is restarted
        sinks.last().started = false
        gate.onHeard(); assertTrue(answer() > 0); gate.onTurnComplete()
        // 9: our own follow-up question after TurnComplete (no new words from the person)
        gate.onOwnTurn(); assertTrue(answer() > 0); gate.onTurnComplete()
        // 10: paused: nothing plays; resumed: the next answer plays without the person speaking first
        gate.onPause(); paused = true
        assertEquals(0, answer(2))
        paused = false; gate.onResume()
        assertTrue("answer after resume plays", answer() > 0); gate.onTurnComplete()
        // 11: a different sample rate mid-session rebuilds the track
        gate.onHeard(); assertTrue(answer(rate = 16_000) > 0); gate.onTurnComplete()
        assertEquals(16_000, sinks.last().rate)

        assertEquals("11 exchanges; 2 of them interrupted and answered again", 12, played)
        assertEquals(gate.turns, played)
        turnFrames.forEach { (turn, frames) -> assertTrue("turn $turn wrote frames", frames > 0) }
        assertTrue("old tracks are released when replaced", sinks.dropLast(1).all { it.released })
        player.close()
    }

    @Test fun gateClosedOnlyBetweenABargeInAndTheEndOfThatGeneration() {
        gate.onHeard()
        assertTrue(gate.accept(false))
        gate.onBargeIn()
        assertFalse(gate.accept(false))
        gate.onTurnComplete()
        assertTrue("next model turn opens the gate", gate.accept(false))
        assertEquals(2, gate.turns)
    }

    @Test fun nonNativeGateIsLeftToTheCaller() {
        val flag = AtomicBoolean(false)
        val g = LiveAudioGate(native = false, open = flag)
        assertFalse(g.accept(false))
        g.onTurnComplete(); assertFalse(g.accept(false))
        g.set(true); assertTrue(g.accept(false))
    }
}
