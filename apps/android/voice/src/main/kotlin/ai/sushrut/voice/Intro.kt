package ai.sushrut.voice

/**
 * The spoken introduction while Gemini Live connects ("Hi, I'm Sushrut AI …"): once per conversation, never again
 * on a reconnect or a restart after a settings change.
 */
class IntroOnce {
    @Volatile private var done = false

    /** True the first time only: the caller plays the introduction. */
    @Synchronized fun claim(): Boolean = if (done) false else { done = true; true }

    /** Whether the introduction was already played (Live is then told not to greet again). */
    val played: Boolean get() = done

    /** A new conversation: the next voice start introduces again. */
    @Synchronized fun reset() { done = false }

    companion object {
        /** The live-caption id of the introduction (never saved as a turn). */
        const val CAPTION_ID = "intro"

        /** The caption growing word by word: "Hi,", "Hi, I'm", … the whole text last. */
        fun captions(text: String): List<String> {
            val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return words.indices.map { i -> words.subList(0, i + 1).joinToString(" ") }
        }

        /** About how long each word takes to say, so the caption keeps pace with the voice. */
        fun wordMs(rate: Float): Long = (330 / rate.coerceIn(0.5f, 2f)).toLong()
    }
}

/** What the person said while Live was still connecting: the last [maxMs] of microphone frames, oldest first. */
class MicBacklog(private val maxMs: Int = 8_000) {
    private val frames = ArrayDeque<ShortArray>()

    @Synchronized fun add(frame: ShortArray) {
        frames.addLast(frame.copyOf())
        while (frames.size * FRAME_MS > maxMs) frames.removeFirst()
    }

    /** Keeps only the most recent [ms] (while the introduction plays, only a short lead-in for an interruption). */
    @Synchronized fun keepLast(ms: Int) { while (frames.size * FRAME_MS > ms) frames.removeFirst() }

    @Synchronized fun drain(): List<ShortArray> = frames.toList().also { frames.clear() }

    val durationMs: Int @Synchronized get() = frames.size * FRAME_MS
}
