package ai.sushrut.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

enum class ThemeMode { SYSTEM, LIGHT, DARK, HIGH_CONTRAST }

val LocalSushrutColors = staticCompositionLocalOf { DarkColors }
val LocalMotion = staticCompositionLocalOf { Motion(reduced = false) }

/** Display / headings / labels: geometric, a little technical. Bundled (offline-first, no font download). */
val SpaceGrotesk = FontFamily(
    Font(R.font.space_grotesk_regular, FontWeight.Normal),
    Font(R.font.space_grotesk_medium, FontWeight.Medium),
    Font(R.font.space_grotesk_semibold, FontWeight.SemiBold),
    Font(R.font.space_grotesk_bold, FontWeight.Bold),
)

/** Reading text: Inter. Indic scripts fall back to the system font automatically. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

/** Type scale; every size is multiplied by the user's text scale (1.0–1.6) from Settings. */
private fun typography(scale: Float): Typography {
    fun s(v: Float): TextUnit = (v * scale).sp
    val sg = SpaceGrotesk; val inter = Inter
    return Typography(
        displayLarge = TextStyle(fontFamily = sg, fontSize = s(40f), lineHeight = s(44f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp),
        displayMedium = TextStyle(fontFamily = sg, fontSize = s(32f), lineHeight = s(37f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp),
        displaySmall = TextStyle(fontFamily = sg, fontSize = s(28f), lineHeight = s(33f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
        headlineMedium = TextStyle(fontFamily = sg, fontSize = s(25f), lineHeight = s(31f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        headlineSmall = TextStyle(fontFamily = sg, fontSize = s(22f), lineHeight = s(28f), fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontFamily = sg, fontSize = s(20f), lineHeight = s(26f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
        titleMedium = TextStyle(fontFamily = sg, fontSize = s(17f), lineHeight = s(23f), fontWeight = FontWeight.Medium),
        titleSmall = TextStyle(fontFamily = sg, fontSize = s(15f), lineHeight = s(20f), fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontFamily = inter, fontSize = s(17f), lineHeight = s(25f)),
        bodyMedium = TextStyle(fontFamily = inter, fontSize = s(15f), lineHeight = s(22f)),
        bodySmall = TextStyle(fontFamily = inter, fontSize = s(13f), lineHeight = s(18f)),
        labelLarge = TextStyle(fontFamily = inter, fontSize = s(15.5f), lineHeight = s(20f), fontWeight = FontWeight.SemiBold),
        labelMedium = TextStyle(fontFamily = inter, fontSize = s(13.5f), lineHeight = s(18f), fontWeight = FontWeight.Medium),
        // Kickers / section labels: tracked-out Space Grotesk caps
        labelSmall = TextStyle(fontFamily = sg, fontSize = s(11.5f), lineHeight = s(15f), fontWeight = FontWeight.Medium, letterSpacing = 1.8.sp),
    )
}

/** True when the system "Remove animations" setting is on (animator duration scale 0). */
@Composable
private fun systemReducedMotion(): Boolean {
    val ctx = LocalContext.current
    return runCatching {
        android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
}

/**
 * SushrutAI theme. Midnight (dark) is the signature look and what "System" resolves to; Light and High contrast
 * stay available in Settings for people who read better on a bright screen.
 */
@Composable
fun SushrutTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    textScale: Float = 1f,
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = when (mode) {
        ThemeMode.HIGH_CONTRAST -> HighContrastColors
        ThemeMode.LIGHT -> LightColors
        ThemeMode.DARK, ThemeMode.SYSTEM -> DarkColors
    }
    val m3 = if (colors.isDark) {
        darkColorScheme(primary = colors.accent, onPrimary = colors.onAccent, secondary = colors.iris, background = colors.background,
            surface = colors.surface, onSurface = colors.text, onBackground = colors.text, error = colors.danger,
            outline = colors.outline, surfaceVariant = colors.surfaceSunken, onSurfaceVariant = colors.textMuted,
            surfaceContainer = colors.surfaceRaised, surfaceContainerHigh = colors.surfaceRaised)
    } else {
        lightColorScheme(primary = colors.accent, onPrimary = colors.onAccent, secondary = colors.iris, background = colors.background,
            surface = colors.surface, onSurface = colors.text, onBackground = colors.text, error = colors.danger,
            outline = colors.outline, surfaceVariant = colors.surfaceSunken, onSurfaceVariant = colors.textMuted)
    }
    val motion = Motion(reduced = reducedMotion || systemReducedMotion())
    CompositionLocalProvider(LocalSushrutColors provides colors, LocalMotion provides motion) {
        MaterialTheme(colorScheme = m3, typography = typography(textScale.coerceIn(1f, 1.6f)), content = content)
    }
}

object Sushrut {
    val colors: SushrutColors @Composable get() = LocalSushrutColors.current
    val motion: Motion @Composable get() = LocalMotion.current
    val type: Typography @Composable get() = MaterialTheme.typography
}
