package ai.sushrut.ai

import ai.sushrut.clinical.MedicineMatcher
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The medicine catalogue the phone checks read prescriptions against (MedicineMatcher, same answers as the server).
 *
 * Where it comes from, first found wins:
 *  1. a copy saved on the phone, refreshed from the SushrutAI server (GET /medicines/match-index) once a week when
 *     a server address is set in Settings;
 *  2. a catalogue bundled with the app as the asset `medicine_index.tsv`, if a build ships one.
 * With neither, prescriptions read as before: nothing is linked and nothing is offered.
 */
object MedicineCatalogue {
    private const val FILE = "medicine_match_index.tsv"
    private const val ASSET = "medicine_index.tsv"
    private const val MAX_AGE_MS = 7L * 24 * 3600 * 1000
    private val lock = Mutex()
    @Volatile private var cached: MedicineMatcher.Index? = null
    @Volatile private var loadedAt = 0L

    suspend fun index(ctx: Context, fetch: suspend () -> ServerResult<String>?): MedicineMatcher.Index? = lock.withLock {
        withContext(Dispatchers.IO) {
            val file = File(ctx.filesDir, FILE)
            val stale = !file.exists() || System.currentTimeMillis() - file.lastModified() > MAX_AGE_MS
            if (stale) {
                val got = runCatching { fetch() }.getOrNull()
                if (got is ServerResult.Ok && MedicineMatcher.entriesFromTsv(got.value).isNotEmpty()) {
                    val tmp = File(ctx.filesDir, "$FILE.tmp")
                    tmp.writeText(got.value)
                    tmp.renameTo(file)
                    cached = null
                }
            }
            cached?.takeIf { !file.exists() || loadedAt >= file.lastModified() }?.let { return@withContext it }
            val text = when {
                file.exists() -> file.readText()
                else -> runCatching { ctx.assets.open(ASSET).bufferedReader().use { it.readText() } }.getOrNull()
            } ?: return@withContext null
            MedicineMatcher.Index(MedicineMatcher.entriesFromTsv(text)).takeIf { it.size > 0 }?.also {
                cached = it
                loadedAt = System.currentTimeMillis()
            }
        }
    }
}
