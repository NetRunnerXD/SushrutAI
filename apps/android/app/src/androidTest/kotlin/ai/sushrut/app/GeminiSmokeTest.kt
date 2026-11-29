package ai.sushrut.app

import ai.sushrut.ai.FirebaseAiProvider
import ai.sushrut.conversation.AiEvent
import ai.sushrut.conversation.AiRequest
import ai.sushrut.conversation.DeviceFacts
import ai.sushrut.conversation.ProfileFacts
import ai.sushrut.data.AppSettings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Live check of the Gemini route through Firebase (needs google-services.json and a registered App Check debug
 * token for this device). Not part of the regular suite — run it by class name. Timings go to logcat (tag GeminiSmoke).
 */
@RunWith(AndroidJUnit4::class)
class GeminiSmokeTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    /** `-e model <name>` overrides the default model for this run. */
    private val model = InstrumentationRegistry.getArguments().getString("model") ?: AppSettings.DEFAULT_GEMINI_MODEL
    private fun log(s: String) = Log.i("GeminiSmoke", s)

    @Test fun plainCall() = runBlocking {
        val t0 = System.currentTimeMillis()
        val r = withTimeoutOrNull(120_000) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(model,
                generationConfig = com.google.firebase.ai.type.generationConfig {
                    thinkingConfig = com.google.firebase.ai.type.thinkingConfig { thinkingBudget = FirebaseAiProvider.THINKING_BUDGET }
                }).generateContent("Reply with the single word: ready")
        }
        log("plain $model: ${System.currentTimeMillis() - t0} ms → ${r?.text?.take(80)}")
        assertTrue("no plain answer in 120 s", r != null)
    }

    /** Two plain calls back to back in one process: separates one-time costs (App Check token) from per-request time. */
    @Test fun twoCalls() = runBlocking {
        val m = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(model)
        repeat(2) { i ->
            val t0 = System.currentTimeMillis()
            val r = withTimeoutOrNull(150_000) { m.generateContent("Reply with the single word: ready") }
            log("call ${i + 1} $model: ${System.currentTimeMillis() - t0} ms → ${r?.text?.take(40)}")
        }
    }

    @Test fun streamedCall() = runBlocking {
        val t0 = System.currentTimeMillis(); var first = -1L; var chunks = 0
        withTimeoutOrNull(120_000) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(model)
                .generateContentStream("Count from 1 to 20, one number per line.").collect {
                    chunks++; if (first < 0) first = System.currentTimeMillis() - t0
                }
        }
        log("stream $model: first chunk ${first} ms, $chunks chunks, total ${System.currentTimeMillis() - t0} ms")
        assertTrue("no streamed chunk", chunks > 0)
    }

    @Test fun appProvider() = runBlocking {
        val p = FirebaseAiProvider(ctx, model)
        val req = AiRequest("I have had a sore throat and mild fever since yesterday", "en", emptyList(), ProfileFacts(ageYears = 34),
            DeviceFacts(listOf("sore throat (1 day)", "fever (1 day)"), "Physician (MD General Medicine)", "within a week", listOf("Pulse Oximetry"), null), true)
        val t0 = System.currentTimeMillis(); var drafts = 0; var last: AiEvent? = null; var firstDraft = -1L
        withTimeoutOrNull(180_000) {
            p.answer(req).collect { ev ->
                if (ev is AiEvent.Draft) { drafts++; if (firstDraft < 0) firstDraft = System.currentTimeMillis() - t0 } else last = ev
            }
        }
        log("provider: first draft $firstDraft ms, $drafts drafts, total ${System.currentTimeMillis() - t0} ms, result $last")
        assertTrue("provider gave no answer: $last", last is AiEvent.Answer)
    }
}
