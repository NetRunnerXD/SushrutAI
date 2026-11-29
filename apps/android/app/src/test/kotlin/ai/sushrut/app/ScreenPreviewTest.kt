package ai.sushrut.app

import ai.sushrut.app.navigation.BottomBar
import ai.sushrut.app.navigation.Tab
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.consultation.ChatHeader
import ai.sushrut.app.ui.consultation.EmptyState
import ai.sushrut.app.ui.consultation.VoiceDock
import ai.sushrut.app.ui.consultation.VoiceDockActions
import ai.sushrut.app.ui.home.HomeContent
import ai.sushrut.app.ui.home.HomeState
import ai.sushrut.app.ui.settings.AppearanceSection
import ai.sushrut.app.voice.VoiceUi
import ai.sushrut.data.AppSettings
import ai.sushrut.data.PaletteChoice
import ai.sushrut.data.Profile
import ai.sushrut.designsystem.AppPalette
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.OrbStyle
import ai.sushrut.designsystem.OrbTestClock
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutTheme
import ai.sushrut.designsystem.ThemeMode
import ai.sushrut.designsystem.VoiceOrb
import ai.sushrut.voice.VoiceState
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.sin

/**
 * Renders the v5 preview PNGs (and orb video frames) from the real composables, on a 434 dp wide phone at 450 dpi
 * with a status bar and a 3-button navigation bar drawn around the app. Runs only when PREVIEW_OUT is set:
 *   PREVIEW_OUT=/path ./gradlew :app:testDebugUnitTest --tests '*ScreenPreviewTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w434dp-h964dp-450dpi")
class ScreenPreviewTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val out: File? = System.getenv("PREVIEW_OUT")?.let { File(it).apply { mkdirs() } }

    /** Draws the activity's view tree into a bitmap (captureToImage waits for a hardware redraw Robolectric never does). */
    private fun grab(): Bitmap {
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        return bmp
    }

    /** Lets the orb clock and the frame clock run together for [seconds] from [t0], so eased values settle. */
    private fun settle(t0: Float, seconds: Float = 2f) {
        var t = t0 - seconds
        repeat((seconds * 30).toInt()) { t += 1f / 30f; OrbTestClock.time = t; rule.mainClock.advanceTimeBy(33) }
    }

    private fun save(name: String) {
        val bmp = grab()
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Composable
    private fun Phone(palette: AppPalette, mode: ThemeMode = ThemeMode.SYSTEM, orb: OrbStyle = OrbStyle.NEURAL, content: @Composable ColumnScope.() -> Unit) {
        SushrutTheme(mode = mode, palette = palette, orbStyle = orb) {
            val c = Sushrut.colors
            Column(Modifier.fillMaxSize().background(c.background)) {
                // Status bar: time and icons
                Box(Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 22.dp)) {
                    Text("5:02", style = Sushrut.type.labelMedium, color = c.text, modifier = Modifier.align(Alignment.CenterStart))
                    Canvas(Modifier.align(Alignment.CenterEnd).size(54.dp, 14.dp)) {
                        val u = size.height
                        for (i in 0 until 4) drawRect(c.text, Offset(i * u * 0.32f, u * (0.75f - i * 0.22f)), Size(u * 0.22f, u * (0.25f + i * 0.22f)))
                        drawRoundRect(c.text, Offset(size.width - u * 1.9f, u * 0.15f), Size(u * 1.7f, u * 0.75f), CornerRadius(u * 0.18f), style = Stroke(u * 0.1f))
                        drawRoundRect(c.text, Offset(size.width - u * 1.8f, u * 0.25f), Size(u * 1.2f, u * 0.55f), CornerRadius(u * 0.1f))
                    }
                }
                Column(Modifier.weight(1f).fillMaxWidth(), content = content)
                // 3-button navigation bar (back, home, recents) over the app's background, as with edge-to-edge
                Canvas(Modifier.fillMaxWidth().height(48.dp)) {
                    val y = size.height / 2; val col = c.text.copy(alpha = 0.7f); val s = 7.dp.toPx(); val st = Stroke(1.6.dp.toPx())
                    val xs = listOf(size.width * 0.25f, size.width * 0.5f, size.width * 0.75f)
                    val back = androidx.compose.ui.graphics.Path().apply { moveTo(xs[0] + s * 0.8f, y - s); lineTo(xs[0] - s * 0.8f, y); lineTo(xs[0] + s * 0.8f, y + s); close() }
                    drawPath(back, col, style = st)
                    drawCircle(col, s, Offset(xs[1], y), style = st)
                    drawRoundRect(col, Offset(xs[2] - s * 0.85f, y - s * 0.85f), Size(s * 1.7f, s * 1.7f), CornerRadius(s * 0.25f), style = st)
                }
            }
        }
    }

    private val sample = HomeState(
        settings = AppSettings(onboarded = true), profile = Profile(name = "Sounak"),
        nextDose = "Vitamin D3" to LocalDate.now().atTime(20, 0), checkedInToday = false,
    )

    private fun home(p: AppPalette, file: String) {
        OrbTestClock.time = 2.2f
        var palette by mutableStateOf(p)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Phone(palette) {
                Box(Modifier.fillMaxSize()) {
                    HomeContent(sample, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
                    BottomBar(Tab.TODAY, {}, {}, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        settle(2.2f, 2.5f)
        save(file)
    }

    @Test fun homeOriginal() { assumeTrue(out != null); home(AppPalette.ORIGINAL, "home-p1-original.png") }
    @Test fun homeMidnight() { assumeTrue(out != null); home(AppPalette.MIDNIGHT, "home-p2-midnight.png") }
    @Test fun homeOcean() { assumeTrue(out != null); home(AppPalette.OCEAN, "home-p4-ocean.png") }
    @Test fun homeWellness() { assumeTrue(out != null); home(AppPalette.WELLNESS, "home-wellness.png") }

    @Test fun onboardingLanguage() {
        assumeTrue(out != null)
        rule.setContent {
            Phone(AppPalette.MIDNIGHT) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)) {
                    ai.sushrut.app.ui.onboarding.LanguageStep("bn") {}
                }
            }
        }
        settle(1f)
        save("onboarding-language.png")
    }

    @Test fun appearance() {
        assumeTrue(out != null)
        OrbTestClock.time = 2.9f
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Phone(AppPalette.ORIGINAL) {
                ScreenScaffold("Settings", {}) {
                    AppearanceSection(AppSettings(palette = PaletteChoice.ORIGINAL)) {}
                }
            }
        }
        settle(2.9f)
        save("settings-appearance.png")
    }

    @Test fun appearanceOrb() {
        assumeTrue(out != null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Phone(AppPalette.ORIGINAL) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(1_150)).padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Settings", style = Sushrut.type.displaySmall, color = Sushrut.colors.text)
                    AppearanceSection(AppSettings(palette = PaletteChoice.ORIGINAL)) {}
                    Box(Modifier.height(260.dp))
                }
            }
        }
        settle(2.9f)
        save("settings-appearance-orb.png")
    }

    private fun live(state: VoiceState, orb: OrbState, user: String, reply: String, file: String, t: Float) {
        OrbTestClock.time = t
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Phone(AppPalette.ORIGINAL) {
                ChatHeader(if (orb == OrbState.SPEAKING) R.string.chat_status_speaking else R.string.chat_status_listening, orb, { 0.5f }, false,
                    {}, {}, {}, null, null)
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EmptyState(true, orb, { if (orb == OrbState.SPEAKING) 0.62f else 0.4f }, {}, {})
                }
                VoiceDock(VoiceUi(state = state, live = true, liveUser = user, liveReply = reply), { 0.5f },
                    { List(28) { i -> (0.25f + 0.6f * abs(sin(i * 0.7f))) } }, VoiceDockActions({}, {}, {}, {}, {}))
            }
        }
        settle(t)
        save(file)
    }

    @Test fun liveListening() { assumeTrue(out != null); live(VoiceState.LISTENING, OrbState.LISTENING, "I've had a headache since this morning", "", "live-neural-listening.png", 2.9f) }
    @Test fun liveSpeaking() { assumeTrue(out != null); live(VoiceState.SPEAKING, OrbState.SPEAKING, "I've had a headache since this morning",
        "That sounds like a tension headache. Drink some water and rest your eyes. Is the pain on one side or all over?", "live-neural-speaking.png", 3.35f) }

    /** Orb video frames: idle → listening → thinking → speaking → morph to classic and back, 30 fps. */
    @Test fun orbFrames() {
        assumeTrue(out != null && System.getenv("ORB_FRAMES") != null)
        val dir = File(out, "orb-frames").apply { mkdirs() }
        var state by mutableStateOf(OrbState.IDLE)
        var style by mutableStateOf(OrbStyle.NEURAL)
        var label by mutableStateOf("Idle")
        var time = 0f
        OrbTestClock.time = 0f
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Phone(AppPalette.ORIGINAL, orb = style) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Neural seed", style = Sushrut.type.displaySmall, color = Sushrut.colors.text)
                    Text(label, style = Sushrut.type.titleMedium, color = Sushrut.colors.accent)
                    VoiceOrb(state, {
                        when (state) {
                            OrbState.SPEAKING -> .25f + .6f * abs(sin(time * 5.3f)) * (.55f + .45f * abs(sin(time * 1.7f + 1)))
                            OrbState.LISTENING -> .12f + .45f * abs(sin(time * 7.1f)) * abs(sin(time * 2.3f))
                            else -> 0f
                        }
                    }, size = 330.dp, halo = true)
                }
            }
        }
        val script = listOf(Triple(OrbState.IDLE, "Idle", 2.4f), Triple(OrbState.LISTENING, "Listening", 3.0f), Triple(OrbState.THINKING, "Thinking", 2.4f),
            Triple(OrbState.SPEAKING, "Speaking", 3.4f))
        var frame = 0
        fun run(seconds: Float) {
            val n = (seconds * 30).toInt()
            repeat(n) {
                time += 1f / 30f; OrbTestClock.time = time
                rule.mainClock.advanceTimeBy(33)
                val bmp = grab()
                File(dir, "f%04d.png".format(frame++)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        for ((s, l, secs) in script) { state = s; label = l; run(secs) }
        state = OrbState.IDLE; style = OrbStyle.CLASSIC; label = "Morph to the classic orb"; run(1.8f)
        style = OrbStyle.NEURAL; label = "…and back to Neural seed"; run(1.8f)
    }
}
