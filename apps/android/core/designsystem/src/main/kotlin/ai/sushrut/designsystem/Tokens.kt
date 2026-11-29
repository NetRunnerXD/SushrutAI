package ai.sushrut.designsystem

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Colour tokens — calm neutral base, one healthcare teal accent, semantic tones. */
@Immutable
data class SushrutColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceSunken: Color,
    val outline: Color,
    val text: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color, val okSoft: Color,
    val warn: Color, val warnSoft: Color,
    val danger: Color, val dangerSoft: Color,
    val info: Color, val infoSoft: Color,
    val isDark: Boolean,
)

val LightColors = SushrutColors(
    background = Color(0xFFF6F5F2), surface = Color(0xFFFFFFFF), surfaceRaised = Color(0xFFFCFBF9),
    surfaceSunken = Color(0xFFEFEDE8), outline = Color(0xFFDDD9D1), text = Color(0xFF1B2226),
    textMuted = Color(0xFF5D676C), accent = Color(0xFF0E7C7B), accentSoft = Color(0xFFD7EEEC),
    onAccent = Color(0xFFFFFFFF), ok = Color(0xFF2E7D4F), okSoft = Color(0xFFDDEFE3),
    warn = Color(0xFF8A5A00), warnSoft = Color(0xFFF6E7C6), danger = Color(0xFFB3261E),
    dangerSoft = Color(0xFFF8DEDB), info = Color(0xFF2F5E8E), infoSoft = Color(0xFFDDE8F4), isDark = false,
)

val DarkColors = SushrutColors(
    background = Color(0xFF0F1416), surface = Color(0xFF161D20), surfaceRaised = Color(0xFF1C2427),
    surfaceSunken = Color(0xFF0B1012), outline = Color(0xFF2B3539), text = Color(0xFFE8ECEC),
    textMuted = Color(0xFF9BA7AA), accent = Color(0xFF5FC9C4), accentSoft = Color(0xFF173A3A),
    onAccent = Color(0xFF052322), ok = Color(0xFF7FD19C), okSoft = Color(0xFF16301F),
    warn = Color(0xFFF2C06A), warnSoft = Color(0xFF33270F), danger = Color(0xFFFF8F86),
    dangerSoft = Color(0xFF3B1A18), info = Color(0xFF93BBEB), infoSoft = Color(0xFF1A2A3E), isDark = true,
)

/** High contrast for low vision: pure black/white text and strong outlines. */
val HighContrastColors = LightColors.copy(
    background = Color.White, surface = Color.White, surfaceRaised = Color.White, surfaceSunken = Color(0xFFF0F0F0),
    outline = Color.Black, text = Color.Black, textMuted = Color(0xFF222222), accent = Color(0xFF00504F),
    danger = Color(0xFF8B0000),
)

/** 4-pt spacing scale. */
object Spacing {
    val xs: Dp = 4.dp; val sm: Dp = 8.dp; val md: Dp = 12.dp; val lg: Dp = 16.dp
    val xl: Dp = 24.dp; val xxl: Dp = 32.dp; val xxxl: Dp = 48.dp
    /** Minimum touch target — larger than the 48 dp guideline for elderly users. */
    val touch: Dp = 56.dp
}

object Radius { val sm = 8.dp; val md = 12.dp; val lg = 16.dp; val xl = 24.dp; val xxl = 32.dp }

object Elevation { val flat = 0.dp; val raised = 2.dp; val floating = 8.dp }

/** Motion tokens (ms) from the design brief; every spec collapses to `snap()` under reduced motion. */
object MotionTokens {
    const val INSTANT = 120
    const val ICON = 180
    const val MICRO = 200
    const val CARD = 280
    const val SCREEN = 320
    const val SHEET = 360
}

@Immutable
class Motion(val reduced: Boolean) {
    fun <T> tween(durationMs: Int): AnimationSpec<T> =
        if (reduced) snap() else tween(durationMs, easing = FastOutSlowInEasing)

    fun <T> gentleSpring(): AnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)

    fun <T> pressSpring(): AnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessHigh)
}
