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
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

enum class ThemeMode { SYSTEM, LIGHT, DARK, HIGH_CONTRAST }

/**
 * The four app palettes (Settings > Appearance). [ORIGINAL] follows the logo exactly and is the default;
 * [MIDNIGHT] is dark-first (System resolves to its dark scheme); [WELLNESS] is the earlier Soft Wellness look.
 */
enum class AppPalette(val code: String, val darkFirst: Boolean = false) {
    ORIGINAL("P1"), MIDNIGHT("P2", darkFirst = true), OCEAN("P4"), WELLNESS("Soft Wellness");

    fun colors(dark: Boolean): SushrutColors = when (this) {
        ORIGINAL -> if (dark) OriginalDark else OriginalLight
        MIDNIGHT -> if (dark) MidnightDark else MidnightLight
        OCEAN -> if (dark) OceanDark else OceanLight
        WELLNESS -> if (dark) DarkColors else LightColors
    }
}

/** Which colours a palette + mode resolve to (System follows the phone, except dark-first palettes stay dark). */
fun resolveColors(palette: AppPalette, mode: ThemeMode, systemDark: Boolean): SushrutColors = when (mode) {
    ThemeMode.HIGH_CONTRAST -> HighContrastColors
    ThemeMode.DARK -> palette.colors(true)
    ThemeMode.LIGHT -> palette.colors(false)
    ThemeMode.SYSTEM -> palette.colors(systemDark || palette.darkFirst)
}

/** The orb's look (Settings > Appearance). Neural seed is the default. */
enum class OrbStyle { NEURAL, CLASSIC }
val LocalOrbStyle = staticCompositionLocalOf { OrbStyle.NEURAL }

val LocalSushrutColors = staticCompositionLocalOf { OriginalLight }
val LocalMotion = staticCompositionLocalOf { Motion(reduced = false) }

/** Display and headings: Fraunces, a soft optical-size serif (variable font, SOFT axis at its softest). */
@OptIn(ExperimentalTextApi::class)
private fun fraunces(w: FontWeight) = Font(R.font.fraunces, w, variationSettings = FontVariation.Settings(
    FontVariation.weight(w.weight), FontVariation.Setting("SOFT", 100f), FontVariation.Setting("opsz", 48f)))
val Fraunces = FontFamily(fraunces(FontWeight.Normal), fraunces(FontWeight.Medium), fraunces(FontWeight.SemiBold))

/** Reading text and labels: Nunito, rounded and friendly (variable font). Indic scripts fall back to the system font. */
@OptIn(ExperimentalTextApi::class)
private fun nunito(w: FontWeight) = Font(R.font.nunito, w, variationSettings = FontVariation.Settings(FontVariation.weight(w.weight)))
val Nunito = FontFamily(nunito(FontWeight.Normal), nunito(FontWeight.Medium), nunito(FontWeight.SemiBold), nunito(FontWeight.Bold))

/** Type scale; every size is multiplied by the user's text scale (1.0–1.6) from Settings. */
private fun typography(scale: Float): Typography {
    fun s(v: Float): TextUnit = (v * scale).sp
    val serif = Fraunces; val round = Nunito
    return Typography(
        displayLarge = TextStyle(fontFamily = serif, fontSize = s(40f), lineHeight = s(46f), fontWeight = FontWeight.Medium, letterSpacing = (-0.4).sp),
        displayMedium = TextStyle(fontFamily = serif, fontSize = s(33f), lineHeight = s(39f), fontWeight = FontWeight.Medium, letterSpacing = (-0.3).sp),
        displaySmall = TextStyle(fontFamily = serif, fontSize = s(29f), lineHeight = s(35f), fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp),
        headlineMedium = TextStyle(fontFamily = serif, fontSize = s(25f), lineHeight = s(31f), fontWeight = FontWeight.Medium),
        headlineSmall = TextStyle(fontFamily = serif, fontSize = s(22f), lineHeight = s(28f), fontWeight = FontWeight.Medium),
        titleLarge = TextStyle(fontFamily = serif, fontSize = s(19f), lineHeight = s(25f), fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontFamily = round, fontSize = s(17f), lineHeight = s(23f), fontWeight = FontWeight.Bold),
        titleSmall = TextStyle(fontFamily = round, fontSize = s(15f), lineHeight = s(20f), fontWeight = FontWeight.Bold),
        bodyLarge = TextStyle(fontFamily = round, fontSize = s(16f), lineHeight = s(24f)),
        bodyMedium = TextStyle(fontFamily = round, fontSize = s(15f), lineHeight = s(22f)),
        bodySmall = TextStyle(fontFamily = round, fontSize = s(13f), lineHeight = s(18f)),
        labelLarge = TextStyle(fontFamily = round, fontSize = s(15f), lineHeight = s(20f), fontWeight = FontWeight.Bold),
        labelMedium = TextStyle(fontFamily = round, fontSize = s(14f), lineHeight = s(18f), fontWeight = FontWeight.SemiBold),
        // Kickers / section labels: tracked caps
        labelSmall = TextStyle(fontFamily = round, fontSize = s(11.5f), lineHeight = s(15f), fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp),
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
 * Sushrut AI theme: one of four palettes ([AppPalette], Sushrut Healing by default), each with a light and a dark
 * scheme picked by [mode]; High contrast stays for low vision. The orb's colours come from the palette too.
 */
@Composable
fun SushrutTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    palette: AppPalette = AppPalette.ORIGINAL,
    orbStyle: OrbStyle = OrbStyle.NEURAL,
    textScale: Float = 1f,
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = resolveColors(palette, mode, androidx.compose.foundation.isSystemInDarkTheme())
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
    CompositionLocalProvider(LocalSushrutColors provides colors, LocalMotion provides motion, LocalOrbStyle provides orbStyle) {
        MaterialTheme(colorScheme = m3, typography = typography(textScale.coerceIn(1f, 1.6f)), content = content)
    }
}

object Sushrut {
    val colors: SushrutColors @Composable get() = LocalSushrutColors.current
    val motion: Motion @Composable get() = LocalMotion.current
    val type: Typography @Composable get() = MaterialTheme.typography
}
