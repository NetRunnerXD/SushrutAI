package ai.sushrut.app.ui.settings

import ai.sushrut.app.R
import ai.sushrut.app.toPalette
import ai.sushrut.app.ui.common.ChoiceChips
import ai.sushrut.data.AppSettings
import ai.sushrut.data.OrbChoice
import ai.sushrut.data.PaletteChoice
import ai.sushrut.data.ThemeChoice
import ai.sushrut.designsystem.LocalThemeSwitcher
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.OrbStyle
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutColors
import ai.sushrut.designsystem.ThemeMode
import ai.sushrut.designsystem.VoiceOrb
import ai.sushrut.designsystem.centerInRoot
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.resolveColors
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private data class ThemeItem(val choice: PaletteChoice, val name: Int, val line: Int)

private val THEMES = listOf(
    ThemeItem(PaletteChoice.ORIGINAL, R.string.palette_original, R.string.palette_original_line),
    ThemeItem(PaletteChoice.MIDNIGHT, R.string.palette_midnight, R.string.palette_midnight_line),
    ThemeItem(PaletteChoice.OCEAN, R.string.palette_ocean, R.string.palette_ocean_line),
    ThemeItem(PaletteChoice.WELLNESS, R.string.palette_wellness, R.string.palette_wellness_line),
)

private fun ThemeChoice.toMode() = when (this) {
    ThemeChoice.SYSTEM -> ThemeMode.SYSTEM; ThemeChoice.LIGHT -> ThemeMode.LIGHT
    ThemeChoice.DARK -> ThemeMode.DARK; ThemeChoice.HIGH_CONTRAST -> ThemeMode.HIGH_CONTRAST
}

/**
 * Settings > Appearance: four theme cards with live miniature previews drawn in each palette's own colours (for the
 * current light/dark mode), the mode chips, and the orb style with both orbs alive. Every change goes through the
 * [LocalThemeSwitcher] reveal, growing from the card that was tapped; nothing restarts.
 */
@Composable
fun AppearanceSection(s: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit) {
    val c = Sushrut.colors
    val switcher = LocalThemeSwitcher.current
    val systemDark = isSystemInDarkTheme()
    val mode = s.theme.toMode()
    fun change(from: Offset, f: (AppSettings) -> AppSettings) {
        if (switcher != null) switcher.switch(from) { update(f) } else update(f)
    }
    SectionLabel(stringResource(R.string.settings_theme))
    Text(stringResource(R.string.appearance_theme), style = Sushrut.type.titleMedium, color = c.text)
    THEMES.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            row.forEach { item ->
                // High contrast keeps its own colours; the swatches still show each palette (light) so the choice is visible
                val shown = resolveColors(item.choice.toPalette(), if (mode == ThemeMode.HIGH_CONTRAST) ThemeMode.LIGHT else mode, systemDark)
                ThemeCard(item, shown, s.palette == item.choice, Modifier.weight(1f)) { from ->
                    if (s.palette != item.choice) change(from) { it.copy(palette = item.choice) }
                }
            }
        }
    }
    Text(stringResource(R.string.appearance_mode), style = Sushrut.type.titleMedium, color = c.text)
    ChoiceChips(listOf(ThemeChoice.SYSTEM to stringResource(R.string.theme_system), ThemeChoice.LIGHT to stringResource(R.string.theme_light),
        ThemeChoice.DARK to stringResource(R.string.theme_dark), ThemeChoice.HIGH_CONTRAST to stringResource(R.string.theme_contrast)),
        s.theme, { t -> if (t != s.theme) change(Offset.Unspecified) { it.copy(theme = t) } })
    Text(stringResource(R.string.appearance_orb), style = Sushrut.type.titleMedium, color = c.text)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        OrbCard(OrbStyle.NEURAL, stringResource(R.string.orb_neural), stringResource(R.string.orb_neural_line), s.orb == OrbChoice.NEURAL,
            Modifier.weight(1f)) { update { it.copy(orb = OrbChoice.NEURAL) } }
        OrbCard(OrbStyle.CLASSIC, stringResource(R.string.orb_classic), stringResource(R.string.orb_classic_line), s.orb == OrbChoice.CLASSIC,
            Modifier.weight(1f)) { update { it.copy(orb = OrbChoice.CLASSIC) } }
    }
}

@Composable
private fun ThemeCard(item: ThemeItem, p: SushrutColors, selected: Boolean, modifier: Modifier, onPick: (Offset) -> Unit) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val center = remember { floatArrayOf(Float.NaN, Float.NaN) }
    val ring by animateColorAsState(if (selected) c.accent else c.outline.copy(alpha = 0f), m.stateSpring(), label = "ring")
    val badge by animateFloatAsState(if (selected) 1f else 0f, m.gentleSpring(), label = "badge")
    val name = stringResource(item.name)
    Column(modifier
        .onGloballyPositioned { val o = it.centerInRoot(); center[0] = o.x; center[1] = o.y }
        .glass(RoundedCornerShape(Radius.lg))
        .border(2.dp, ring, RoundedCornerShape(Radius.lg))
        .semantics { this.selected = selected; contentDescription = name }
        .pressable(role = Role.RadioButton) { onPick(if (center[0].isNaN()) Offset.Unspecified else Offset(center[0], center[1])) }
        .padding(Spacing.sm)) {
        Box {
            ThemeSwatch(p, Modifier.fillMaxWidth().aspectRatio(1.05f).clip(RoundedCornerShape(Radius.md)))
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)
                .graphicsLayer { scaleX = badge; scaleY = badge; alpha = badge }
                .clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, null, tint = c.onAccent, modifier = Modifier.size(14.dp))
            }
        }
        Text(name, style = Sushrut.type.titleSmall, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Spacing.sm, start = 2.dp))
        Text(stringResource(item.line), style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, bottom = 2.dp))
    }
}

/** A miniature Home in the palette's own colours: header, orb hero card, chips, a list card and the tab pill. */
@Composable
private fun ThemeSwatch(p: SushrutColors, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val h = size.height; val u = w / 100f
        drawRect(p.background)
        drawCircle(Brush.radialGradient(listOf(p.blush.copy(alpha = 0.35f), Color.Transparent), Offset(w * 0.85f, h * 0.05f), w * 0.55f), w * 0.55f, Offset(w * 0.85f, h * 0.05f))
        // Header: title and avatar
        drawRoundRect(p.text, Offset(8 * u, 9 * u), Size(36 * u, 5 * u), CornerRadius(3 * u))
        drawRoundRect(p.textMuted.copy(alpha = 0.6f), Offset(8 * u, 17 * u), Size(24 * u, 3 * u), CornerRadius(2 * u))
        drawCircle(p.accentSoft, 5 * u, Offset(88 * u, 13 * u))
        // Hero card with the orb
        drawRoundRect(p.shadow.copy(alpha = 0.08f), Offset(8 * u, 26 * u), Size(84 * u, 38 * u), CornerRadius(8 * u))
        drawRoundRect(p.surface, Offset(8 * u, 25 * u), Size(84 * u, 38 * u), CornerRadius(8 * u))
        val oc = Offset(27 * u, 44 * u)
        drawCircle(Brush.radialGradient(listOf(p.blush.copy(alpha = 0.5f), Color.Transparent), oc, 15 * u), 15 * u, oc)
        drawCircle(p.lilac.copy(alpha = 0.85f), 6 * u, oc + Offset(-2 * u, 3 * u))
        drawCircle(p.sage.copy(alpha = 0.85f), 5.5f * u, oc + Offset(3 * u, 0f))
        drawCircle(p.blush.copy(alpha = 0.9f), 6.5f * u, oc + Offset(-1 * u, -2.5f * u))
        drawRoundRect(p.text.copy(alpha = 0.85f), Offset(46 * u, 36 * u), Size(36 * u, 4 * u), CornerRadius(2 * u))
        drawRoundRect(p.textMuted.copy(alpha = 0.5f), Offset(46 * u, 43 * u), Size(28 * u, 3 * u), CornerRadius(2 * u))
        drawRoundRect(p.accent, Offset(46 * u, 50 * u), Size(22 * u, 7 * u), CornerRadius(4 * u))
        // Chips
        drawRoundRect(p.accentSoft, Offset(8 * u, 68 * u), Size(24 * u, 7 * u), CornerRadius(4 * u))
        drawRoundRect(p.irisSoft, Offset(35 * u, 68 * u), Size(22 * u, 7 * u), CornerRadius(4 * u))
        drawRoundRect(p.warnSoft, Offset(60 * u, 68 * u), Size(18 * u, 7 * u), CornerRadius(4 * u))
        // Tab pill with its orb
        drawRoundRect(p.surface, Offset(14 * u, 80 * u), Size(72 * u, 11 * u), CornerRadius(6 * u))
        drawRoundRect(p.outline, Offset(14 * u, 80 * u), Size(72 * u, 11 * u), CornerRadius(6 * u), style = androidx.compose.ui.graphics.drawscope.Stroke(0.6f * u))
        drawRoundRect(p.accentSoft, Offset(16 * u, 81.5f * u), Size(14 * u, 8 * u), CornerRadius(4 * u))
        drawCircle(Brush.linearGradient(listOf(p.blush, p.sage)), 5 * u, Offset(50 * u, 85.5f * u))
    }
}

@Composable
private fun OrbCard(style: OrbStyle, title: String, line: String, selected: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val ring by animateColorAsState(if (selected) c.accent else c.outline.copy(alpha = 0f), m.stateSpring(), label = "orbRing")
    Column(modifier.glass(RoundedCornerShape(Radius.lg)).border(2.dp, ring, RoundedCornerShape(Radius.lg))
        .semantics { this.selected = selected; contentDescription = title }
        .pressable(role = Role.RadioButton, onClick = onPick).padding(Spacing.md),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // The selected one listens (alive); the other idles
        VoiceOrb(if (selected) OrbState.LISTENING else OrbState.IDLE, if (selected) 0.3f else 0f, size = 112.dp, label = title, style = style)
        Text(title, style = Sushrut.type.titleSmall, color = c.text, modifier = Modifier.padding(top = Spacing.xs))
        Text(line, style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
