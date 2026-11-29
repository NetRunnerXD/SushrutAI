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

/** How surfaces are drawn: soft frosted cream with warm shadows, warm night glass, or flat high-contrast. */
enum class SurfaceStyle { SOFT, GLASS, FLAT }

/**
 * Colour tokens. The signature look is **Soft Wellness**: warm cream and sand, sage as the calm primary, peach as
 * the AI's own warm hue, soft lilac for depth, and gentle amber / coral for attention. Text-bearing tokens are
 * deep enough for WCAG AA on cream; the pastel tokens ([blush], [sage], [lilac]) are for light, blobs and washes
 * only, never for text.
 */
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
    /** The AI's own hue (secondary accent, readable on surfaces): thinking, possibilities, the orb. */
    val iris: Color = Color(0xFFA4552A),
    val irisSoft: Color = Color(0xFFFBE3D3),
    /** Pastel light for blobs, gradients and washes (not for text). */
    val blush: Color = Color(0xFFF3B58C),
    val sage: Color = Color(0xFF9CC7A9),
    val lilac: Color = Color(0xFFCDB8E6),
    val surfaceStyle: SurfaceStyle = SurfaceStyle.SOFT,
    /** A lighter step of [accent] for gradients and hover/pressed light. */
    val accent2: Color = Color(0xFF5A9473),
    /** Tint of soft shadows (warm brown on Wellness, navy on the logo themes). */
    val shadow: Color = Color(0xFF8A5A2B),
    /** The orb's darkest ink (constellation nodes, rims): navy on the logo palette. */
    val orbInk: Color = Color(0xFF5B4A3C),
)

/** Soft Wellness — the default (System and Light). */
val LightColors = SushrutColors(
    background = Color(0xFFFBF4EA), surface = Color(0xFFFFFCF7), surfaceRaised = Color(0xFFFFFFFF),
    surfaceSunken = Color(0xFFF4EADD), outline = Color(0xFFEADFD1), text = Color(0xFF3A2E25),
    textMuted = Color(0xFF6E5E50), accent = Color(0xFF3D7556), accentSoft = Color(0xFFE2EFE5),
    onAccent = Color(0xFFFFFFFF), ok = Color(0xFF2F7448), okSoft = Color(0xFFDDEEE1),
    warn = Color(0xFF8F5200), warnSoft = Color(0xFFFBEBD2), danger = Color(0xFFB03A2E),
    dangerSoft = Color(0xFFFADDD6), info = Color(0xFF3B6A8A), infoSoft = Color(0xFFDDE9F2), isDark = false,
)

/** Wellness Night — the same family after dark: warm umber, glowing sage and peach. */
val DarkColors = SushrutColors(
    background = Color(0xFF16120F), surface = Color(0xFF221C17), surfaceRaised = Color(0xFF2A231D),
    surfaceSunken = Color(0xFF110E0B), outline = Color(0xFF3B3129), text = Color(0xFFF6EDE3),
    textMuted = Color(0xFFC1B1A1), accent = Color(0xFF9CCFAD), accentSoft = Color(0xFF213329),
    onAccent = Color(0xFF10241A), ok = Color(0xFF9CD3AE), okSoft = Color(0xFF1B2D21),
    warn = Color(0xFFF2C27A), warnSoft = Color(0xFF392B15), danger = Color(0xFFF29C8E),
    dangerSoft = Color(0xFF3D221D), info = Color(0xFFA9C8E0), infoSoft = Color(0xFF1D2A35), isDark = true,
    iris = Color(0xFFF3B58C), irisSoft = Color(0xFF3A2A20),
    blush = Color(0xFFE8A27A), sage = Color(0xFF8CBF9C), lilac = Color(0xFFB9A3D6), surfaceStyle = SurfaceStyle.GLASS,
    accent2 = Color(0xFFBEE0C9), shadow = Color(0xFF000000), orbInk = Color(0xFFE8D8C8),
)

/** High contrast for low vision: pure black/white text and strong outlines, flat surfaces. */
val HighContrastColors = LightColors.copy(
    background = Color.White, surface = Color.White, surfaceRaised = Color.White, surfaceSunken = Color(0xFFF0F0F0),
    outline = Color.Black, text = Color.Black, textMuted = Color(0xFF222222), accent = Color(0xFF00502F),
    danger = Color(0xFF8B0000), iris = Color(0xFF7A3300), surfaceStyle = SurfaceStyle.FLAT,
)

/** 4-pt spacing scale. */
object Spacing {
    val xs: Dp = 4.dp; val sm: Dp = 8.dp; val md: Dp = 12.dp; val lg: Dp = 16.dp
    val xl: Dp = 24.dp; val xxl: Dp = 32.dp; val xxxl: Dp = 48.dp
    /** Minimum touch target — larger than the 48 dp guideline for elderly users. */
    val touch: Dp = 56.dp
}

/** Rounder, more organic corners for the Wellness look. */
object Radius { val sm = 10.dp; val md = 14.dp; val lg = 20.dp; val xl = 28.dp; val xxl = 36.dp }

object Elevation { val flat = 0.dp; val raised = 2.dp; val floating = 8.dp }

/** Motion tokens (ms) from the design brief; every spec collapses to `snap()` under reduced motion. */
object MotionTokens {
    const val INSTANT = 120
    const val ICON = 180
    const val MICRO = 200
    const val CARD = 280
    const val SCREEN = 280
    const val SHEET = 360
    /** Per-item delay of a staggered entrance. */
    const val STAGGER = 60
}

@Immutable
class Motion(val reduced: Boolean) {
    fun <T> tween(durationMs: Int): AnimationSpec<T> =
        if (reduced) snap() else tween(durationMs, easing = FastOutSlowInEasing)

    fun <T> gentleSpring(): AnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)

    fun <T> pressSpring(): AnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessHigh)

    /** Lively spring for state changes (cards blooming, colour/size shifts); a little overshoot, settles fast. */
    fun <T> stateSpring(): AnimationSpec<T> =
        if (reduced) snap() else spring(dampingRatio = 0.8f, stiffness = 260f)
}

/** Widest a reading column gets (tablets, landscape, foldables): content centres beyond this. */
val ContentMaxWidth = 720.dp
