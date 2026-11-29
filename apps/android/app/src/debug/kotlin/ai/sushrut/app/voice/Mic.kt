package ai.sushrut.app.voice

import ai.sushrut.voice.AndroidMic
import ai.sushrut.voice.FRAME_MS
import ai.sushrut.voice.FRAME_SAMPLES
import ai.sushrut.voice.MicSource
import ai.sushrut.voice.Pcm
import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * Debug builds only — the test microphone for emulators (which have no usable mic).
 * If `test_mic.wav` exists in the app's external files folder when voice starts, the app listens to that folder
 * instead of the microphone: every `test_mic.wav` pushed there (now or later in the session) is "spoken" at real-time
 * pace, then consumed. Between files it hears quiet room noise. Pushing a file while the assistant is talking tests
 * barge-in:  adb push speech.wav /sdcard/Android/data/ai.sushrut.app/files/test_mic.wav
 */
fun micSource(context: Context): MicSource {
    val f = File(context.getExternalFilesDir(null), "test_mic.wav")
    return if (f.exists()) WatchingFileMic(f) else AndroidMic()
}

private class WatchingFileMic(private val file: File) : MicSource {
    override fun frames(): Flow<ShortArray> = flow {
        val rnd = Random(1)
        var queue = ShortArray(0)
        var pos = 0
        var sinceCheck = 0
        while (coroutineContext.isActive) {
            if ((sinceCheck++) % 10 == 0 && file.exists()) {
                // A short lead-in of room noise first, so the noise floor settles as it would on a real phone
                val pcm = Pcm.parseWav(file.readBytes())?.let(Pcm::toMic) ?: ShortArray(0)
                File(file.parentFile, "test_mic.used.wav").also { it.delete(); file.renameTo(it) }
                queue = queue.copyOfRange(minOf(pos, queue.size), queue.size) + pcm; pos = 0
            }
            val frame = ShortArray(FRAME_SAMPLES) { (rnd.nextInt(-60, 60)).toShort() }
            if (pos < queue.size) {
                val end = minOf(queue.size, pos + FRAME_SAMPLES)
                queue.copyInto(frame, 0, pos, end); pos = end
            }
            emit(frame)
            delay(FRAME_MS.toLong())
        }
    }
}
