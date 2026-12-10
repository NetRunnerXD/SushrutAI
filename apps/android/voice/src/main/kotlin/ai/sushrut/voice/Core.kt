package ai.sushrut.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** 16 kHz mono PCM16 — what the mic records and what the server's speech-to-text expects. */
const val MIC_RATE = 16_000
const val FRAME_MS = 30
const val FRAME_SAMPLES = MIC_RATE * FRAME_MS / 1000

object Pcm {
    /** Root-mean-square of a frame, 0..1 (full-scale sine ≈ 0.707). */
    fun rms(frame: ShortArray, n: Int = frame.size): Float {
        if (n == 0) return 0f
        var sum = 0.0
        for (i in 0 until n) { val v = frame[i] / 32768.0; sum += v * v }
        return sqrt(sum / n).toFloat()
    }

    /** Level for the orb / waveform (the web client's scaling: rms × 6, capped at 1). */
    fun level(rms: Float): Float = (rms * 6f).coerceIn(0f, 1f)

    /** Little-endian PCM16, the layout Gemini Live expects for microphone audio. */
    fun pcm16le(samples: ShortArray): ByteArray {
        val out = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { out.putShort(it) }
        return out.array()
    }

    /** Inverse of [pcm16le]. A trailing odd byte is dropped. */
    fun fromPcm16le(bytes: ByteArray): ShortArray {
        val n = bytes.size / 2
        val out = ShortArray(n)
        val buf = ByteBuffer.wrap(bytes, 0, n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) out[i] = buf.short
        return out
    }

    fun wav(samples: ShortArray, rate: Int = MIC_RATE): ByteArray {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort(it) }
        val out = ByteArrayOutputStream()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(samples.size * 2)
        out.write(h.array()); out.write(data.array())
        return out.toByteArray()
    }

    data class Wav(val rate: Int, val channels: Int, val samples: ShortArray)

    /** Parses a PCM16 WAV (any rate/channels), walking the chunks so extra headers (LIST …) are skipped. */
    fun parseWav(bytes: ByteArray): Wav? {
        if (bytes.size < 44 || String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 0; var ch = 1; var bits = 16
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4); val len = b.getInt(pos + 4)
            if (id == "fmt ") { ch = b.getShort(pos + 10).toInt(); rate = b.getInt(pos + 12); bits = b.getShort(pos + 22).toInt() }
            if (id == "data") {
                if (bits != 16 || rate == 0) return null
                val n = minOf(len, bytes.size - pos - 8) / 2
                val s = ShortArray(n) { b.getShort(pos + 8 + it * 2) }
                return Wav(rate, ch, s)
            }
            pos += 8 + len + (len and 1)
        }
        return null
    }

    /** Mono 16 kHz from any PCM16 WAV (channel average + linear resampling) — for the debug test microphone. */
    fun toMic(w: Wav): ShortArray {
        val mono = if (w.channels == 1) w.samples else ShortArray(w.samples.size / w.channels) { i ->
            (0 until w.channels).sumOf { w.samples[i * w.channels + it].toInt() }.div(w.channels).toShort()
        }
        if (w.rate == MIC_RATE) return mono
        val outN = (mono.size.toLong() * MIC_RATE / w.rate).toInt()
        return ShortArray(outN) { i ->
            val src = i.toDouble() * w.rate / MIC_RATE
            val a = src.toInt().coerceAtMost(mono.size - 1); val f = src - a
            val bIdx = (a + 1).coerceAtMost(mono.size - 1)
            (mono[a] * (1 - f) + mono[bIdx] * f).toInt().toShort()
        }
    }
}

/**
 * Voice-activity detection ported from the web client (`lib/voice.ts` + `GeminiLive.tsx`):
 * adaptive noise floor, a stricter gate while the assistant is speaking (and its first 200 ms ignored so the
 * speaker's own onset can't trigger), sustained loudness before a barge-in, and end-of-turn after a pause.
 */
data class VadConfig(
    val startMs: Int = 180,           // loud this long → speech started
    val bargeInMs: Int = 450,         // loud this long while the assistant speaks → interrupt it (echo is never this steady and loud)
    val bargeCooldownMs: Int = 1200,
    val endPauseMs: Int = 2000,       // quiet this long after speech → the patient finished their turn
    val minSpeechMs: Int = 300,       // shorter blips (a cough, a tap) are not a turn
    val ttsOnsetIgnoreMs: Int = 200,
    val preRollMs: Int = 800,
    /** Kept while the assistant talks: an interruption's first words ("Wait, stop —") come before it is detected. */
    val bargePreRollMs: Int = 2000,
    /** Quiet gaps shorter than this (between syllables / short words) don't restart the barge-in count. */
    val bargeGapMs: Int = 150,
    val maxTurnMs: Int = 60_000,
) {
    companion object {
        val GENERAL = VadConfig()
        /** Softer voices and longer thinking pauses: lower gate via [Vad.elderly], longer pause and barge-in. */
        val ELDERLY = VadConfig(bargeInMs = 550, endPauseMs = 3000)
    }
}

sealed interface VadEvent {
    data object SpeechStarted : VadEvent
    /** A complete patient utterance (pre-roll included), 16 kHz mono PCM16. */
    class Utterance(val pcm: ShortArray) : VadEvent
    data object BargeIn : VadEvent
}

class Vad(private val cfg: VadConfig = VadConfig.GENERAL, private val elderly: Boolean = false) {
    private var noise = 0.01f
    private var loudMs = 0
    private var quietMs = 0
    private var voicedMs = 0
    private var inSpeech = false
    private var speakingFor = -1             // ms since the assistant started speaking, -1 = not speaking
    private var bargeGap = 0
    private var lastBargeAt = -1_000_000L
    private var clock = 0L
    private val preRoll = ArrayDeque<ShortArray>()
    private val turn = ArrayList<ShortArray>()

    /** Mic loudness ÷ reply loudness while only the reply is heard; starts pessimistic (as loud as the reply). */
    var coupling = 1f; private set
    var lastRms = 0f; private set

    private companion object { const val MIN_ECHO_FACTOR = 0.2f }

    fun reset() { loudMs = 0; quietMs = 0; bargeGap = 0; voicedMs = 0; inSpeech = false; preRoll.clear(); turn.clear() }

    /**
     * Feed one frame. [assistantSpeaking]: the reply is being played right now (echo-aware gate).
     * [echoRms]: loudness of the reply being played; the mic must be clearly above [echoFactor] × it to count as
     * the person talking (0.3 when the call-route echo canceller is active, ~1 when the reply bypasses it).
     */
    fun process(frame: ShortArray, assistantSpeaking: Boolean, echoRms: Float = 0f, echoFactor: Float = 0f): VadEvent? {
        clock += FRAME_MS
        val rms = Pcm.rms(frame); lastRms = rms
        speakingFor = if (assistantSpeaking) (if (speakingFor < 0) 0 else speakingFor + FRAME_MS) else -1
        val scale = if (elderly) 0.7f else 1f
        // How much of the reply the mic actually picks up (mic ÷ reply loudness), learnt from the reply's quiet-listener
        // frames. [echoFactor] is the worst case; a phone that hears little of its own speaker needs much less, so a
        // normal voice can interrupt instead of having to out-shout the reply.
        val factor = if (echoRms > 0.002f) minOf(echoFactor, maxOf(coupling * 3f, MIN_ECHO_FACTOR)) else echoFactor
        val gate = if (assistantSpeaking) maxOf(0.045f * scale, noise * 4.5f, echoRms * factor) else maxOf(0.02f * scale, noise * 3f)
        val loud = (!assistantSpeaking || speakingFor > cfg.ttsOnsetIgnoreMs) && rms > gate
        if (assistantSpeaking && !loud && echoRms > 0.002f && speakingFor > cfg.ttsOnsetIgnoreMs)
            coupling = coupling * 0.95f + minOf(rms / echoRms, 2f) * 0.05f
        if (!loud && !assistantSpeaking && !inSpeech) noise = noise * 0.98f + rms * 0.02f

        if (assistantSpeaking) {
            // While the reply plays, only listen for a deliberate interruption. Speech dips between syllables and
            // short words ("Wait, stop —"), so gaps up to bargeGapMs don't restart the count; a longer quiet does.
            if (loud) { loudMs += FRAME_MS; bargeGap = 0 }
            else { bargeGap += FRAME_MS; if (bargeGap > cfg.bargeGapMs) loudMs = 0 }
            keepPreRoll(frame, cfg.bargePreRollMs)
            if (loudMs >= cfg.bargeInMs && clock - lastBargeAt >= cfg.bargeCooldownMs) {
                lastBargeAt = clock; loudMs = 0
                // The interruption is the start of the patient's next turn: keep what was already said
                inSpeech = true; voicedMs = cfg.bargeInMs; quietMs = 0
                turn.clear(); turn.addAll(preRoll)
                return VadEvent.BargeIn
            }
            return null
        }

        if (!inSpeech) {
            keepPreRoll(frame, cfg.preRollMs)
            if (loud) loudMs += FRAME_MS else { if (quietMs > 300) loudMs = 0; quietMs += FRAME_MS }
            if (loud) quietMs = 0
            if (loudMs >= cfg.startMs) {
                inSpeech = true; voicedMs = loudMs; quietMs = 0
                turn.clear(); turn.addAll(preRoll)
                return VadEvent.SpeechStarted
            }
            return null
        }

        turn += frame.copyOf()
        if (loud) { voicedMs += FRAME_MS; quietMs = 0 } else quietMs += FRAME_MS
        val turnMs = turn.size * FRAME_MS
        if (quietMs >= cfg.endPauseMs || turnMs >= cfg.maxTurnMs) {
            val enough = voicedMs >= cfg.minSpeechMs
            val pcm = if (enough) concat(turn) else null
            inSpeech = false; loudMs = 0; quietMs = 0; voicedMs = 0; turn.clear(); preRoll.clear()
            return pcm?.let { VadEvent.Utterance(it) }
        }
        return null
    }

    val listeningToSpeech: Boolean get() = inSpeech

    private fun keepPreRoll(frame: ShortArray, ms: Int) {
        preRoll.addLast(frame.copyOf())
        while (preRoll.size * FRAME_MS > ms) preRoll.removeFirst()
    }

    private fun concat(frames: List<ShortArray>): ShortArray {
        val out = ShortArray(frames.sumOf { it.size }); var i = 0
        frames.forEach { it.copyInto(out, i); i += it.size }
        return out
    }
}

/** The voice conversation's states (plan §Voice): a pure reducer so every transition is unit-tested. */
enum class VoiceState { IDLE, LISTENING, SPEECH_DETECTED, TRANSCRIBING, UNDERSTANDING, SPEAKING, INTERRUPTED, PAUSED, ERROR }

sealed interface VoiceEvent {
    data object Start : VoiceEvent
    data object SpeechStarted : VoiceEvent
    data object UtteranceReady : VoiceEvent
    data class Transcribed(val text: String) : VoiceEvent
    data object ReplyReady : VoiceEvent
    data object PlaybackDone : VoiceEvent
    data object BargeIn : VoiceEvent
    data object Pause : VoiceEvent
    data object Resume : VoiceEvent
    data class Failed(val why: String) : VoiceEvent
    data object Stop : VoiceEvent
}

object VoiceMachine {
    fun reduce(s: VoiceState, e: VoiceEvent): VoiceState = when (e) {
        VoiceEvent.Stop -> VoiceState.IDLE
        is VoiceEvent.Failed -> VoiceState.ERROR
        VoiceEvent.Pause -> if (s == VoiceState.IDLE) s else VoiceState.PAUSED
        VoiceEvent.Resume, VoiceEvent.Start -> if (s in setOf(VoiceState.IDLE, VoiceState.PAUSED, VoiceState.ERROR)) VoiceState.LISTENING else s
        VoiceEvent.SpeechStarted -> if (s == VoiceState.LISTENING) VoiceState.SPEECH_DETECTED else s
        VoiceEvent.UtteranceReady -> if (s in setOf(VoiceState.LISTENING, VoiceState.SPEECH_DETECTED, VoiceState.INTERRUPTED)) VoiceState.TRANSCRIBING else s
        is VoiceEvent.Transcribed -> if (s == VoiceState.TRANSCRIBING) (if (e.text.isBlank()) VoiceState.LISTENING else VoiceState.UNDERSTANDING) else s
        VoiceEvent.ReplyReady -> if (s == VoiceState.UNDERSTANDING) VoiceState.SPEAKING else s
        VoiceEvent.PlaybackDone -> if (s == VoiceState.SPEAKING) VoiceState.LISTENING else s
        // A barge-in only means something while the reply is playing
        VoiceEvent.BargeIn -> if (s == VoiceState.SPEAKING) VoiceState.INTERRUPTED else s
    }
}

/** Text that is read aloud: no **markup**, no bullet symbols. */
fun speakable(text: String): String = text.replace("**", "").replace(Regex("(?m)^\\s*[•*-]\\s+"), "").trim()
