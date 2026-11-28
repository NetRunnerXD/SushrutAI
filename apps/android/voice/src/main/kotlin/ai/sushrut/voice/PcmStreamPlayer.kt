package ai.sushrut.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.LinkedBlockingQueue

/**
 * Plays a stream of 16-bit mono PCM (Gemini Live speaks at 24 kHz). [stop] drops everything immediately,
 * which is the barge-in. Usage is assistant speech, the same as the turn-based player: voice-communication
 * usage routes this to the earpiece on many phones, so the reply is silent unless the phone is at the ear.
 *
 * Threading: [write] and [stop] never block. Gemini sends audio faster than real time, and a blocking
 * AudioTrack write on the caller's thread (the main thread) froze the app ("not responding") while a reply
 * was being spoken. A dedicated audio thread owns the writes; it feeds the track in 20 ms slices so a
 * barge-in is noticed between slices.
 */
class PcmStreamPlayer {
    private class Chunk(val samples: ShortArray, val rate: Int, val gen: Int)

    private val queue = LinkedBlockingQueue<Chunk>()
    private val lock = Any()
    private var track: AudioTrack? = null     // guarded by lock
    private var rate = 0                       // guarded by lock
    private var written = 0L                   // frames given to the track since it started; guarded by lock
    private var busy = false                   // the audio thread is inside a write; guarded by lock
    @Volatile private var gen = 0              // bumped by stop(): chunks from before it are dropped
    @Volatile private var closed = false
    @Volatile private var lastWriteAt = 0L
    private var thread: Thread? = null

    @Volatile var playing = false
        private set

    /** Raw loudness of the audio most recently received — the echo reference for barge-in. */
    @Volatile var rms = 0f
        private set

    /** Level (0–1) of the audio most recently received. Drives the orb while the reply is spoken. */
    @Volatile var level = 0f
        private set

    /** Queues audio to play; returns at once. */
    fun write(pcmLe: ByteArray, sampleRate: Int) {
        if (pcmLe.size < 2 || sampleRate <= 0 || closed) return
        val samples = Pcm.fromPcm16le(pcmLe)
        rms = Pcm.rms(samples)
        level = Pcm.level(rms)
        lastWriteAt = System.nanoTime()
        playing = true
        queue.offer(Chunk(samples, sampleRate, gen))
        startThread()
    }

    /** True when everything queued has been played, within about 200 ms. */
    fun drained(): Boolean {
        if (!playing) return true
        if (queue.isNotEmpty()) return false
        return synchronized(lock) {
            val t = track ?: return@synchronized !busy
            !busy && written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < rate / 5
        }
    }

    /** Silences at once and forgets everything queued. The player can be used again afterwards. */
    fun stop() {
        gen++
        queue.clear()
        playing = false
        level = 0f
        synchronized(lock) {
            val t = track ?: return
            runCatching { t.pause(); t.flush() }   // frees a write that is waiting for room; nothing more is heard
            if (!busy) releaseLocked()              // otherwise the audio thread releases it after its slice
        }
    }

    /** Stops and ends the audio thread (end of the conversation). */
    fun close() {
        closed = true
        stop()
        thread?.interrupt()
        thread = null
    }

    private fun startThread() = synchronized(this) {
        if (thread?.isAlive == true) return
        thread = Thread(::run, "sushrut-live-audio").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
    }

    private fun run() {
        try {
            while (!closed) {
                val c = queue.poll(40, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (c == null) {
                    // A reply that has played out is no longer "playing": the flag used to stay up, so the microphone
                    // kept being held back from Live (the person's next words never reached it) and the orb froze
                    // on the last level
                    if (playing && System.nanoTime() - lastWriteAt > 150_000_000L && queue.isEmpty() && playedOut()) {
                        playing = false; level = 0f; rms = 0f
                    }
                    continue
                }
                if (c.gen != gen) continue
                val slice = maxOf(c.rate / 50, 1)       // 20 ms
                var off = 0
                while (off < c.samples.size) {
                    val t = synchronized(lock) {
                        if (c.gen != gen) null else ensureLocked(c.rate)?.also { busy = true }
                    } ?: break
                    val n = t.write(c.samples, off, minOf(slice, c.samples.size - off), AudioTrack.WRITE_BLOCKING)
                    synchronized(lock) {
                        busy = false
                        if (n > 0) written += n
                        if (c.gen != gen) releaseLocked()     // a barge-in happened during the write
                    }
                    if (n <= 0) break
                    off += n
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            synchronized(lock) { busy = false; releaseLocked() }
        }
    }

    private fun playedOut(): Boolean = synchronized(lock) {
        val t = track ?: return@synchronized !busy
        !busy && written - (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < maxOf(rate / 50, 1)
    }

    private fun releaseLocked() {
        track?.let { runCatching { it.pause(); it.flush(); it.stop() }; it.release() }
        track = null
        rate = 0
        written = 0
    }

    private fun ensureLocked(sampleRate: Int): AudioTrack? {
        track?.let { t ->
            if (rate == sampleRate) {
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                return t
            }
            releaseLocked()
        }
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(ConversationAudio.usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, sampleRate * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (t.state != AudioTrack.STATE_INITIALIZED) {
            t.release()
            return null
        }
        t.play()
        track = t
        rate = sampleRate
        written = 0
        return t
    }
}
