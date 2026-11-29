package ai.sushrut.app.demo

import ai.sushrut.designsystem.AppPalette
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.OrbStyle
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutTheme
import ai.sushrut.designsystem.VoiceOrb
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin

/**
 * Debug-only showcase of the orb across its states with a synthetic voice level (same envelope as the brand board's
 * orbs.js), then a style morph to the classic orb and back. `adb shell am start -n ai.sushrut.app/.demo.OrbDemoActivity
 * --es palette ORIGINAL` — used to record the preview video; not registered in preview/release builds.
 */
class OrbDemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = runCatching { AppPalette.valueOf(intent.getStringExtra("palette") ?: "ORIGINAL") }.getOrDefault(AppPalette.ORIGINAL)
        val dark = intent.getBooleanExtra("dark", false)
        setContent {
            var state by remember { mutableStateOf(OrbState.IDLE) }
            var style by remember { mutableStateOf(OrbStyle.NEURAL) }
            var label by remember { mutableStateOf("Idle") }
            val start = remember { System.nanoTime() }
            LaunchedEffect(Unit) {
                delay(800)
                while (true) {
                    for ((s, l, ms) in listOf(Triple(OrbState.IDLE, "Idle", 2600L), Triple(OrbState.LISTENING, "Listening", 3200L),
                        Triple(OrbState.THINKING, "Thinking", 2400L), Triple(OrbState.SPEAKING, "Speaking", 3600L))) { state = s; label = l; delay(ms) }
                    style = OrbStyle.CLASSIC; label = "Morph to the classic orb"; state = OrbState.IDLE; delay(2200)
                    style = OrbStyle.NEURAL; label = "…and back to Neural seed"; delay(2200)
                }
            }
            SushrutTheme(mode = if (dark) ai.sushrut.designsystem.ThemeMode.DARK else ai.sushrut.designsystem.ThemeMode.LIGHT, palette = palette, orbStyle = style) {
                Column(Modifier.fillMaxSize().background(Sushrut.colors.background), verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Neural seed", style = Sushrut.type.displaySmall, color = Sushrut.colors.text)
                    Text(label, style = Sushrut.type.titleMedium, color = Sushrut.colors.accent)
                    VoiceOrb(state, {
                        val t = (System.nanoTime() - start) / 1e9f
                        when (state) {
                            OrbState.SPEAKING -> .25f + .6f * abs(sin(t * 5.3f)) * (.55f + .45f * abs(sin(t * 1.7f + 1)))
                            OrbState.LISTENING -> .12f + .45f * abs(sin(t * 7.1f)) * abs(sin(t * 2.3f))
                            else -> 0f
                        }
                    }, size = 320.dp, halo = true)
                }
            }
        }
    }
}
