package ai.sushrut.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/** A source of 30 ms, 16 kHz mono PCM16 frames. */
interface MicSource {
    fun frames(): Flow<ShortArray>
}

/**
 * The phone microphone, tuned for conversation: VOICE_COMMUNICATION input (the platform's echo cancellation path)
 * plus AcousticEchoCanceler / NoiseSuppressor when the device has them. Recording stops when the flow is cancelled.
 */
class AndroidMic : MicSource {
    @SuppressLint("MissingPermission")  // the caller checks RECORD_AUDIO before starting voice
    override fun frames(): Flow<ShortArray> = flow {
        val min = AudioRecord.getMinBufferSize(MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MIC_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME_SAMPLES * 2 * 8))
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
        val aec = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
        val ns = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
        try {
            rec.startRecording()
            while (coroutineContext.isActive) {
                val buf = ShortArray(FRAME_SAMPLES)
                var got = 0
                while (got < FRAME_SAMPLES) {
                    val n = rec.read(buf, got, FRAME_SAMPLES - got)
                    if (n <= 0) error("microphone read failed ($n)")
                    got += n
                }
                emit(buf)
            }
        } finally {
            runCatching { rec.stop() }; rec.release(); aec?.release(); ns?.release()
        }
    }.flowOn(Dispatchers.IO)
}

/**
 * Debug/testing input: plays a WAV file as if it were spoken into the microphone (real-time pace), then silence.
 * Used on emulators, which have no usable microphone. Never used in release builds.
 */
class WavFileMic(private val file: File, private val leadInMs: Int = 1500) : MicSource {
    override fun frames(): Flow<ShortArray> = flow {
        val pcm = Pcm.parseWav(file.readBytes())?.let(Pcm::toMic) ?: ShortArray(0)
        val lead = ShortArray(MIC_RATE * leadInMs / 1000)
        val all = lead + pcm
        var i = 0
        while (coroutineContext.isActive) {
            val f = ShortArray(FRAME_SAMPLES)
            if (i < all.size) { all.copyInto(f, 0, i, minOf(all.size, i + FRAME_SAMPLES)); i += FRAME_SAMPLES }
            emit(f)
            kotlinx.coroutines.delay(FRAME_MS.toLong())
        }
    }
}

/** Speaks a reply; [speak] suspends until it finished or was stopped (returns false when stopped). */
interface Speaker {
    val isSpeaking: Boolean
    suspend fun speak(text: String, lang: String, rate: Float): Boolean
    fun stop()
    fun release() {}
}

/** Plays WAV audio (server text-to-speech) through AudioTrack, interruptible, at the chosen speaking speed. */
class WavPlayer {
    @Volatile private var track: AudioTrack? = null
    @Volatile var playing = false; private set
    /** Level (0–1) of the audio being played right now — drives the orb while the reply is spoken. */
    @Volatile var level = 0f; private set

    suspend fun play(wav: ByteArray, rate: Float): Boolean = withContext(Dispatchers.IO) {
        val w = Pcm.parseWav(wav) ?: return@withContext true
        val chMask = if (w.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(ConversationAudio.usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(w.rate).setChannelMask(chMask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(w.rate, chMask, AudioFormat.ENCODING_PCM_16BIT), w.rate / 5 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        track = t; playing = true
        try {
            if (rate != 1f) runCatching { t.playbackParams = PlaybackParams().setSpeed(rate) }
            t.play()
            // Short gain ramp so a reply never starts with a click
            val s = w.samples.copyOf()
            val ramp = minOf(s.size, w.rate / 50 * w.channels)
            for (i in 0 until ramp) s[i] = (s[i] * i / ramp).toShort()
            var off = 0
            while (off < s.size && playing) {
                val len = minOf(1024, s.size - off)
                level = Pcm.level(Pcm.rms(s.copyOfRange(off, off + len)))
                val n = t.write(s, off, len)
                if (n <= 0) break
                off += n
            }
            // Wait for the buffered tail to drain (or a stop)
            val frames = s.size / w.channels
            while (playing && t.playbackHeadPosition < frames && t.playState == AudioTrack.PLAYSTATE_PLAYING) kotlinx.coroutines.delay(20)
            playing
        } finally {
            playing = false; level = 0f
            runCatching { t.pause(); t.flush(); t.stop() }; t.release(); track = null
        }
    }

    /** Barge-in: silence immediately and drop whatever was still buffered. */
    fun stop() { playing = false; track?.let { runCatching { it.pause(); it.flush() } } }
}

/** Android's own text-to-speech (works offline for installed voices). */
class DeviceSpeaker(context: Context) : Speaker {
    @Volatile private var ready: Boolean? = null
    private val tts = TextToSpeech(context.applicationContext) { status -> ready = status == TextToSpeech.SUCCESS }
    @Volatile override var isSpeaking = false; private set

    val available: Boolean get() = ready == true

    override suspend fun speak(text: String, lang: String, rate: Float): Boolean {
        var waited = 0
        while (ready == null && waited < 3000) { kotlinx.coroutines.delay(50); waited += 50 }
        if (ready != true) return true
        tts.language = Locale(lang.takeIf { it.length == 2 } ?: "en", "IN")
        tts.setSpeechRate(rate)
        // Same route as the other replies, so the echo canceller removes it from the microphone
        tts.setAudioAttributes(AudioAttributes.Builder().setUsage(ConversationAudio.usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        val id = UUID.randomUUID().toString()
        isSpeaking = true
        return suspendCancellableCoroutine { cont ->
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (utteranceId == id) { isSpeaking = false; if (cont.isActive) cont.resume(true) } }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { if (utteranceId == id) { isSpeaking = false; if (cont.isActive) cont.resume(true) } }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) { isSpeaking = false; if (cont.isActive) cont.resume(false) } }
            })
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
            cont.invokeOnCancellation { tts.stop(); isSpeaking = false }
        }
    }

    override fun stop() { tts.stop(); isSpeaking = false }
    override fun release() { tts.shutdown() }
}

/**
 * Takes audio focus while the assistant speaks.
 *
 * v5.1 bug (from Sounak's phone log: `dispatching onAudioFocusChange(-2)` to the app during both Live sessions):
 * every AUDIOFOCUS_LOSS_TRANSIENT paused the whole conversation. Pausing closes the audio gate, stops playback and
 * ignores the microphone, and nothing resumed it when focus came back, so after the first transient loss (any app or
 * system sound asking for focus for a moment) every later reply was silent. Now only a real phone call (or a
 * permanent loss to another player) pauses; the session resumes by itself when focus returns after a call; any other
 * transient loss is logged and ignored, and focus is asked for again with the next reply.
 */
class Focus(context: Context, private val onLost: () -> Unit, private val onRegained: () -> Unit = {}) {
    private companion object { const val TAG = "SushrutAudio" }
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var pausedForCall = false
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        val mode = am.mode
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                android.util.Log.w(TAG, "audio focus lost for good (mode=$mode): pausing")
                onLost()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (inCall(mode)) {
                android.util.Log.w(TAG, "audio focus lost to a phone call (mode=$mode): pausing until it ends")
                pausedForCall = true
                onLost()
            } else {
                android.util.Log.i(TAG, "audio focus lost for a moment (mode=$mode, not a call): conversation continues")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> android.util.Log.i(TAG, "audio focus: another app ducks us briefly")
            AudioManager.AUDIOFOCUS_GAIN -> {
                android.util.Log.i(TAG, "audio focus back (pausedForCall=$pausedForCall)")
                if (pausedForCall) { pausedForCall = false; onRegained() }
            }
        }
    }
    private val req = if (Build.VERSION.SDK_INT >= 26) AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(ConversationAudio.usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener(listener).build() else null

    fun acquire(): Boolean = req?.let { am.requestAudioFocus(it) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED } ?: true
    fun release() { pausedForCall = false; req?.let { am.abandonAudioFocusRequest(it) } }

    /** A cellular call is ringing or active (our own conversation uses MODE_IN_COMMUNICATION, never these). */
    private fun inCall(mode: Int) = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_RINGTONE ||
        (Build.VERSION.SDK_INT >= 33 && mode == AudioManager.MODE_CALL_REDIRECT)
}
