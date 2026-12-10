package ai.sushrut.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue

/** Where the player's PCM goes. The real one is an [AudioTrack]; tests use a fake to drive many turns on the JVM. */
interface PcmSink {
    val rate: Int
    val usage: Int
    /** True while the sink is started (AudioTrack PLAYSTATE_PLAYING) and usable. */
    val isPlaying: Boolean
    /** False once the sink is released or broken; the player then makes a new one. */
    val isAlive: Boolean
    /** Frames the sink has played so far. */
    val headFrames: Long
    fun play()
    /** Blocking write; frames written, or a negative error (e.g. AudioTrack.ERROR_DEAD_OBJECT after a route change). */
    fun write(samples: ShortArray, off: Int, n: Int): Int
    /** Silence at once and drop what is buffered. */
    fun pauseAndFlush()
    fun release()
}

fun interface PcmSinkFactory {
    fun open(rate: Int, usage: Int): PcmSink?
}

/**
 * Plays a stream of 16-bit mono PCM (Gemini Live speaks at 24 kHz). [stop] drops everything immediately,
 * which is the barge-in.
 *
 * Threading: [write] and [stop] never block. Gemini sends audio faster than real time, and a blocking
 * AudioTrack write on the caller's thread (the main thread) froze the app ("not responding") while a reply
 * was being spoken. A dedicated audio thread owns the writes; it feeds the sink in 20 ms slices so a
 * barge-in is noticed between slices.
 *
 * Self-healing (v5.2): before every slice the sink is checked. A sink that was released, has died (a write
 * returned an error, as AudioTrack does after the audio route or mode changes), was built for another rate or
 * usage, or is not playing, is restarted or replaced, and the slice is retried once on the new sink. In v5.1
 * a dead track stayed in place and every later write failed, so all later replies were silent.
 */
class PcmStreamPlayer(
    private val context: android.content.Context? = null,
    private val sinks: PcmSinkFactory = PcmSinkFactory { rate, usage -> AudioTrackSink.open(context, rate, usage) },
    private val usageNow: () -> Int = { ConversationAudio.usage },
) {
    private companion object { const val TAG = "SushrutAudio" }
    private class Chunk(val samples: ShortArray, val rate: Int, val gen: Int)

    private val queue = LinkedBlockingQueue<Chunk>()
    private val lock = Any()
    private var sink: PcmSink? = null          // guarded by lock
    private var written = 0L                   // frames given to the sink since it started; guarded by lock
    private var busy = false                   // the audio thread is inside a write; guarded by lock
    @Volatile private var gen = 0              // bumped by stop(): chunks from before it are dropped
    @Volatile private var closed = false
    @Volatile private var lastWriteAt = 0L
    private var thread: Thread? = null

    /** Frames written to any sink since the player was made (for logs and tests). */
    @Volatile var framesTotal = 0L
        private set
    /** Sinks opened so far (a rebuild after a dead track or route change counts). */
    @Volatile var sinksOpened = 0
        private set

    @Volatile var playing = false
        private set

    /** Raw loudness of the audio being played right now — the echo reference for barge-in. */
    @Volatile var rms = 0f
        private set

    /** Level (0–1) of the audio most recently received. Drives the orb while the reply is spoken. */
    @Volatile var level = 0f
        private set

    /** Queues audio to play; returns at once. */
    fun write(pcmLe: ByteArray, sampleRate: Int) {
        if (pcmLe.size < 2 || sampleRate <= 0 || closed) return
        write(Pcm.fromPcm16le(pcmLe), sampleRate)
    }

    fun write(samples: ShortArray, sampleRate: Int) {
        if (samples.isEmpty() || sampleRate <= 0 || closed) return
        // rms/level follow what is being played (set per slice in play()), not what was just received: Live
        // sends a whole answer in a second or two, so the last chunk's loudness said nothing about the speaker now
        lastWriteAt = System.nanoTime()
        playing = true
        queue.offer(Chunk(samples, sampleRate, gen))
        startThread()
    }

    /** One line for the turn logs: the sink's state and what has been written. */
    fun describe(): String = synchronized(lock) {
        val s = sink
        "track=${if (s == null) "none" else "${if (s.isAlive) "alive" else "DEAD"}/${if (s.isPlaying) "playing" else "NOT-playing"}@${s.rate}"}" +
            ", queued=${queue.size}, written=$written, total=$framesTotal, sinks=$sinksOpened"
    }

    /** True when everything queued has been played, within about 200 ms. */
    fun drained(): Boolean {
        if (!playing) return true
        if (queue.isNotEmpty()) return false
        return synchronized(lock) {
            val t = sink ?: return@synchronized !busy
            !busy && (!t.isAlive || written - t.headFrames < t.rate / 5)
        }
    }

    /** Silences at once and forgets everything queued. The player can be used again afterwards. */
    fun stop() {
        gen++
        queue.clear()
        playing = false
        level = 0f; rms = 0f
        synchronized(lock) {
            val t = sink ?: return
            Log.i(TAG, "stop (barge-in/interrupt): dropping queued audio")
            runCatching { t.pauseAndFlush() }   // frees a write that is waiting for room; nothing more is heard
            if (!busy) releaseLocked()          // otherwise the audio thread releases it after its slice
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
                    // A reply that has played out is no longer "playing" (only the flag goes down; nothing is cut)
                    if (playing && System.nanoTime() - lastWriteAt > 150_000_000L && queue.isEmpty() && playedOut()) {
                        playing = false; level = 0f; rms = 0f
                        Log.i(TAG, "reply played out (${describe()})")
                    }
                    continue
                }
                if (c.gen != gen) continue
                play(c)
            }
        } catch (_: InterruptedException) {
        } finally {
            synchronized(lock) { busy = false; releaseLocked() }
        }
    }

    private fun play(c: Chunk) {
        val slice = maxOf(c.rate / 50, 1)       // 20 ms
        var off = 0
        var retries = 0
        while (off < c.samples.size) {
            val t = synchronized(lock) {
                if (c.gen != gen) null else ensureLocked(c.rate)?.also { busy = true }
            } ?: return
            val len = minOf(slice, c.samples.size - off)
            val r = Pcm.rms(c.samples.copyOfRange(off, off + len))
            // The echo reference decays rather than dropping: the room and the track buffer keep the sound a little longer
            rms = maxOf(r, rms * 0.85f); level = Pcm.level(rms)
            val n = runCatching { t.write(c.samples, off, len) }.getOrElse { -1 }
            synchronized(lock) {
                busy = false
                if (n > 0) { written += n; framesTotal += n }
                if (c.gen != gen) releaseLocked()     // a barge-in happened during the write
            }
            if (n <= 0) {
                if (c.gen != gen) return
                // A dead or broken track: replace it and try this slice again (once per slice)
                Log.w(TAG, "write returned $n; rebuilding the track (${describe()})")
                synchronized(lock) { releaseLocked() }
                if (++retries > 2) { Log.w(TAG, "track keeps failing; dropping the rest of this chunk"); return }
                continue
            }
            retries = 0
            off += n
        }
    }

    private fun playedOut(): Boolean = synchronized(lock) {
        val t = sink ?: return@synchronized !busy
        !busy && (!t.isAlive || written - t.headFrames < maxOf(t.rate / 50, 1))
    }

    private fun releaseLocked() {
        sink?.let { runCatching { it.pauseAndFlush() }; runCatching { it.release() } }
        sink = null
        written = 0
    }

    /** The sink to write to now: the current one if it is healthy, restarted if it stopped, otherwise a new one. */
    private fun ensureLocked(sampleRate: Int): PcmSink? {
        sink?.let { t ->
            if (t.isAlive && t.rate == sampleRate && t.usage == usageNow()) {
                if (!t.isPlaying) {
                    Log.i(TAG, "track was not playing; starting it (${describe()})")
                    if (runCatching { t.play() }.isSuccess && t.isPlaying) return t
                    Log.w(TAG, "track would not start; rebuilding it")
                } else return t
            } else Log.i(TAG, "replacing the track: alive=${t.isAlive}, rate ${t.rate}→$sampleRate, usage ${t.usage}→${usageNow()}")
            releaseLocked()
        }
        val t = sinks.open(sampleRate, usageNow()) ?: return null
        runCatching { t.play() }
        sinksOpened++
        sink = t
        written = 0
        Log.i(TAG, "track #$sinksOpened up (${describe()})")
        return t
    }
}

/** The real sink: a streaming AudioTrack with the conversation's usage. */
class AudioTrackSink private constructor(private val t: AudioTrack, override val rate: Int, override val usage: Int) : PcmSink {
    @Volatile private var released = false
    @Volatile private var dead = false
    override val isPlaying: Boolean get() = !released && runCatching { t.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)
    override val isAlive: Boolean get() = !released && !dead && t.state == AudioTrack.STATE_INITIALIZED
    override val headFrames: Long get() = if (released) 0 else t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
    override fun play() { t.play() }
    override fun write(samples: ShortArray, off: Int, n: Int): Int {
        val r = t.write(samples, off, n, AudioTrack.WRITE_BLOCKING)
        if (r == AudioTrack.ERROR_DEAD_OBJECT || r == AudioTrack.ERROR_INVALID_OPERATION || r == AudioTrack.ERROR) dead = true
        return r
    }
    override fun pauseAndFlush() { if (!released) runCatching { t.pause(); t.flush() } }
    override fun release() {
        if (released) return
        released = true
        runCatching { t.stop() }; t.release()
    }

    companion object {
        private const val TAG = "SushrutAudio"

        fun open(context: android.content.Context?, sampleRate: Int, usage: Int): PcmSink? {
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) { Log.w(TAG, "no AudioTrack buffer size for $sampleRate Hz"); return null }
            val t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min, sampleRate * 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrElse { Log.w(TAG, "AudioTrack could not be built: ${it.message}"); return null }
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                Log.w(TAG, "AudioTrack failed to initialise ($sampleRate Hz, usage $usage)")
                t.release()
                return null
            }
            // Start as soon as ~60 ms are queued (the default threshold can be the whole 1 s buffer)
            if (Build.VERSION.SDK_INT >= 31) runCatching { t.setStartThresholdInFrames(maxOf(sampleRate * 6 / 100, 1)) }
            t.setVolume(AudioTrack.getMaxVolume())
            val am = context?.getSystemService(AudioManager::class.java)
            val stream = if (usage == AudioAttributes.USAGE_VOICE_COMMUNICATION) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
            val vol = am?.getStreamVolume(stream); val max = am?.getStreamMaxVolume(stream)
            Log.i(TAG, "AudioTrack: $sampleRate Hz mono PCM16, usage=$usage, buffer=${t.bufferSizeInFrames} frames, mode=${am?.mode}, " +
                "volume=$vol/$max, route=${ConversationAudio.route}")
            if (vol == 0) Log.w(TAG, "the reply stream's volume is 0: nothing will be heard")
            // The real device is often known only after play(): check whenever the track's route changes
            t.addOnRoutingChangedListener({ r ->
                val type = r.routedDevice?.type
                Log.i(TAG, "reply track routed to device type $type (${ConversationAudio.route})")
                ConversationAudio.ensureNotEarpiece(type)
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            return AudioTrackSink(t, sampleRate, usage)
        }
    }
}
