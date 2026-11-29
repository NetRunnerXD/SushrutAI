package ai.sushrut.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

enum class ThemeMode { SYSTEM, LIGHT, DARK, HIGH_CONTRAST }

val LocalSushrutColors = staticCompositionLocalOf { LightColors }
val LocalMotion = staticCompositionLocalOf { Motion(reduced = false) }

/** Type scale; every size is multiplied by the user's text scale (1.0–1.6) from Settings. */
private fun typography(scale: Float): Typography {
    fun s(v: Float): TextUnit = (v * scale).sp
    return Typography(
        displayMedium = TextStyle(fontSize = s(34f), lineHeight = s(40f), fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        headlineMedium = TextStyle(fontSize = s(26f), lineHeight = s(32f), fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontSize = s(21f), lineHeight = s(28f), fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = s(18f), lineHeight = s(24f), fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = s(18f), lineHeight = s(27f)),
        bodyMedium = TextStyle(fontSize = s(16f), lineHeight = s(24f)),
        labelLarge = TextStyle(fontSize = s(16f), lineHeight = s(20f), fontWeight = FontWeight.SemiBold),
        labelMedium = TextStyle(fontSize = s(14f), lineHeight = s(18f), fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = s(12.5f), lineHeight = s(16f), fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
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

@Composable
fun SushrutTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    textScale: Float = 1f,
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = when (mode) {
        ThemeMode.HIGH_CONTRAST -> HighContrastColors
        ThemeMode.DARK -> DarkColors
        ThemeMode.LIGHT -> LightColors
        ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) DarkColors else LightColors
    }
    val m3 = if (colors.isDark) {
        darkColorScheme(primary = colors.accent, onPrimary = colors.onAccent, background = colors.background,
            surface = colors.surface, onSurface = colors.text, onBackground = colors.text, error = colors.danger,
            outline = colors.outline, surfaceVariant = colors.surfaceSunken, onSurfaceVariant = colors.textMuted)
    } else {
        lightColorScheme(primary = colors.accent, onPrimary = colors.onAccent, background = colors.background,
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
