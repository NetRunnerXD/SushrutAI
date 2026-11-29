package ai.sushrut.app

import ai.sushrut.voice.PcmStreamPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sin

/**
 * The live reply froze the app ("not responding") because audio arriving faster than real time was written
 * with a blocking AudioTrack write on the main thread. Writes and barge-in must now return at once.
 */
@RunWith(AndroidJUnit4::class)
class PcmStreamPlayerTest {
    private val rate = 24_000

    /** 100 ms of a quiet tone, 16-bit little-endian. */
    private fun chunk(): ByteArray {
        val n = rate / 10
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (sin(2 * PI * 440 * i / rate) * 800).toInt()
            out[2 * i] = (v and 0xFF).toByte(); out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    @Test fun tenSecondsOfAudioOnTheMainThreadNeverBlocks() {
        val player = PcmStreamPlayer()
        var writeMs = 0L
        var stopMs = 0L
        var drainedWhilePlaying = true
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val c = chunk()
            val t0 = System.nanoTime()
            repeat(100) { player.write(c, rate) }          // 10 s of audio, delivered in a burst
            writeMs = (System.nanoTime() - t0) / 1_000_000
        }
        Thread.sleep(1_500)                                  // the audio thread is now feeding a full track
        drainedWhilePlaying = player.drained()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val t0 = System.nanoTime()
            player.stop()                                    // barge-in while a write is waiting for room
            stopMs = (System.nanoTime() - t0) / 1_000_000
        }
        assertTrue("writes took $writeMs ms on the main thread", writeMs < 300)
        assertFalse("reported drained with ~8 s still queued", drainedWhilePlaying)
        assertTrue("stop took $stopMs ms", stopMs < 300)
        assertTrue(player.drained())

        // Usable again after a barge-in, then closed
        InstrumentationRegistry.getInstrumentation().runOnMainSync { player.write(chunk(), rate) }
        Thread.sleep(600)
        assertTrue("short reply should finish", player.drained() || player.playing)
        player.close()
    }
}
