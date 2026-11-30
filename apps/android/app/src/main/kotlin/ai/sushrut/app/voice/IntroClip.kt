package ai.sushrut.app.voice

import ai.sushrut.app.R
import ai.sushrut.voice.ConversationAudio
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.coroutines.coroutineContext

/**
 * Sushrut AI's recorded introduction (Gemini Live voice, recorded by tools/gen_intro_tts.py): the same words as
 * [ai.sushrut.conversation.Persona.intro], with each word's start time and the loudness every [frameMs], so the
 * caption and the orb follow the real voice.
 */
@Serializable
data class IntroClip(
    val lang: String,
    val text: String,
    val voice: String = "",
    val model: String = "",
    val durationMs: Int,
    val frameMs: Int = 30,
    /** Start (ms) of each whitespace-separated word of [text]. */
    val words: List<Int>,
    /** Loudness 0..100 per [frameMs]. */
    val envelope: List<Int>,
) {
    private val parts by lazy { text.trim().split(Regex("\\s+")) }

    /** The caption at [ms] into the clip: the words started so far. */
    fun captionAt(ms: Int): String {
        val n = words.count { it <= ms }.coerceIn(1, parts.size)
        return parts.subList(0, n).joinToString(" ")
    }

    /** The orb's level (0..1) at [ms]. */
    fun levelAt(ms: Int): Float = envelope.getOrNull(ms / frameMs.coerceAtLeast(1))?.let { it / 100f } ?: 0f

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): IntroClip = json.decodeFromString(serializer(), text)
    }
}

/** The bundled clips, by language. A language without one falls back to the phone's own voice. */
class IntroClips(private val context: Context) {
    private val cache = HashMap<String, IntroClip?>()

    fun clip(lang: String): IntroClip? = synchronized(cache) {
        cache.getOrPut(lang) {
            if (raw(lang) == null) null
            else runCatching { IntroClip.parse(context.assets.open("intro/$lang.json").bufferedReader().use { it.readText() }) }
                .onFailure { android.util.Log.w("SushrutVoice", "intro clip for $lang unreadable", it) }.getOrNull()
        }
    }

    fun raw(lang: String): Int? = RAW[lang]

    companion object {
        /** Referenced by name so resource shrinking keeps them. */
        val RAW = mapOf(
            "en" to R.raw.intro_en, "bn" to R.raw.intro_bn, "hi" to R.raw.intro_hi, "ta" to R.raw.intro_ta,
            "te" to R.raw.intro_te, "mr" to R.raw.intro_mr, "gu" to R.raw.intro_gu, "kn" to R.raw.intro_kn,
            "ml" to R.raw.intro_ml, "or" to R.raw.intro_or, "pa" to R.raw.intro_pa, "as" to R.raw.intro_as,
        )
    }
}

/**
 * Plays one clip on the conversation's route (the loudspeaker: media before Live's call audio starts, the
 * speaker-routed voice-call stream after), reporting the position every frame. [stop] ends it early.
 */
class ClipPlayer(private val context: Context) {
    @Volatile private var mp: MediaPlayer? = null
    @Volatile var playing = false; private set

    /** True when the clip played to the end; false when stopped or it couldn't play. */
    suspend fun play(res: Int, onFrame: (Int) -> Unit): Boolean {
        val p = withContext(Dispatchers.IO) {
            runCatching {
                MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(ConversationAudio.usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    context.resources.openRawResourceFd(res).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                    prepare()
                }
            }.onFailure { android.util.Log.w("SushrutVoice", "intro clip could not play", it) }.getOrNull()
        } ?: return false
        mp = p
        var finished = false
        try {
            playing = true
            p.start()
            var started = false
            var idle = 0
            while (coroutineContext.isActive && mp === p) {
                val pos = runCatching { p.currentPosition }.getOrDefault(0)
                val on = runCatching { p.isPlaying }.getOrDefault(false)
                if (on) started = true
                if (started && !on) { finished = true; break }
                if (!started && runCatching { pos }.getOrDefault(0) == 0 && ++idle > 70) break   // never started (~2 s)
                onFrame(pos)
                delay(30)
            }
        } finally {
            playing = false
            if (mp === p) mp = null
            runCatching { p.stop() }; p.release()
        }
        return finished
    }

    fun stop() { val p = mp; mp = null; playing = false; runCatching { p?.pause() } }
}
