package ai.sushrut.data

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings > Debug log (debug builds only): every chat turn and engine state, in plain text, to logcat
 * (tag SushrutDebug) and to files/debug/<consultation>.log. Off by default; turning it off deletes the files.
 *
 *   adb logcat -s SushrutDebug
 *   adb exec-out run-as ai.sushrut.app cat files/debug/<consultation>.log
 */
object DebugLog {
    const val TAG = "SushrutDebug"
    private const val CHUNK = 3500  // logcat drops the rest of a longer line
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun dir(ctx: Context) = File(ctx.filesDir, "debug")

    fun write(ctx: Context, consultationId: String, kind: String, body: String) {
        val head = "[${consultationId.take(8)}] $kind"
        body.chunked(CHUNK).ifEmpty { listOf("") }.forEachIndexed { i, part ->
            Log.i(TAG, if (i == 0) "$head: $part" else "$head (cont): $part")
        }
        runCatching {
            val d = dir(ctx).apply { mkdirs() }
            File(d, "$consultationId.log").appendText("${clock.format(Date())} $kind: $body\n")
        }
    }

    fun clear(ctx: Context) { runCatching { dir(ctx).deleteRecursively() } }
}
