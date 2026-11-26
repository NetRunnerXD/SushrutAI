package ai.sushrut.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

enum class ButtonTone { PRIMARY, SECONDARY, DANGER, QUIET }

/**
 * Large, labelled button. Primary is a lit aqua gradient with a soft glow, Danger a warm coral one, Secondary is
 * glass. Spring press (shrink + overshoot) and a light haptic tick.
 */
@Composable
fun SushrutButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: ButtonTone = ButtonTone.PRIMARY,
    enabled: Boolean = true,
) {
    val c = Sushrut.colors
    val shape = RoundedCornerShape(Radius.lg + 4.dp)
    val fg = when {
        !enabled -> c.textMuted
        tone == ButtonTone.PRIMARY -> c.onAccent
        // Dark theme danger is a light coral, so its label must be dark to keep contrast (WCAG AA)
        tone == ButtonTone.DANGER -> if (c.isDark) Color(0xFF2A0705) else Color.White
        tone == ButtonTone.QUIET -> c.accent
        else -> c.text
    }
    val surface: Modifier = when {
        !enabled -> Modifier.clip(shape).background(c.surfaceSunken)
        // Gentle gradients with a soft tinted shadow (none in high contrast)
        tone == ButtonTone.PRIMARY -> Modifier.softShadow(c.accent, c.surfaceStyle != SurfaceStyle.FLAT, shape).clip(shape)
            .background(Brush.linearGradient(listOf(lighten(c.accent, 0.18f), c.accent), Offset.Zero, Offset(700f, 300f)))
        tone == ButtonTone.DANGER -> Modifier.softShadow(c.danger, c.surfaceStyle != SurfaceStyle.FLAT, shape).clip(shape)
            .background(Brush.linearGradient(listOf(lighten(c.danger, 0.15f), c.danger), Offset.Zero, Offset(700f, 300f)))
        tone == ButtonTone.SECONDARY -> Modifier.glass(shape)
        else -> Modifier.clip(shape)
    }
    Row(
        modifier
            .defaultMinSize(minHeight = 52.dp)
            .pressable(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .then(surface)
            .padding(horizontal = Spacing.xl, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(Spacing.sm))
        }
        Text(text, style = Sushrut.type.labelLarge, color = fg, textAlign = TextAlign.Center)
    }
}

internal fun Modifier.softShadow(color: Color, on: Boolean, shape: androidx.compose.ui.graphics.Shape): Modifier =
    if (!on) this else this.shadow(10.dp, shape, ambientColor = color.copy(alpha = 0.35f), spotColor = color.copy(alpha = 0.45f))

internal fun lighten(c: Color, t: Float) = Color(c.red + (1 - c.red) * t, c.green + (1 - c.green) * t, c.blue + (1 - c.blue) * t, c.alpha)
internal fun darken(c: Color, t: Float) = Color(c.red * (1 - t), c.green * (1 - t), c.blue * (1 - t), c.alpha)

/** The accent a "soft" tint stands for, so tinted cards become glass lit in that hue. */
@Composable
internal fun accentFor(tint: Color?): Color? {
    val c = Sushrut.colors
    return when (tint) {
        null -> null
        c.accentSoft -> c.accent; c.okSoft -> c.ok; c.warnSoft -> c.warn; c.dangerSoft -> c.danger
        c.infoSoft -> c.info; c.irisSoft -> c.iris
        else -> null
    }
}

/** Standard content card: frosted glass, hairline light edge, generous padding. A tint lights it in that hue. */
@Composable
fun SushrutCard(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    onClick: (() -> Unit)? = null,
    accent: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Sushrut.colors
    val acc = accent ?: accentFor(tint)
    val shape = RoundedCornerShape(Radius.xl)
    Column(
        modifier
            .then(if (onClick != null) Modifier.pressable(pressedScale = 0.98f, onClick = onClick) else Modifier)
            .then(if (c.surfaceStyle != SurfaceStyle.FLAT || tint == null) Modifier.glass(shape, acc) else Modifier.clip(shape).background(tint).border(1.dp, c.outline, shape))
            .padding(Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        content = content,
    )
}

/**
 * The card family used for AI results in the chat (symptoms, possibilities, doctor, tests, plan …): glass lit by a
 * per-card [accent], a tracked-caps kicker with a glowing dot, and a border that glows while [glow] > 0 (e.g. while
 * the answer about it is still arriving or being spoken).
 */
@Composable
fun AccentCard(
    accent: Color,
    kicker: String,
    modifier: Modifier = Modifier,
    glow: Float = 0f,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(Radius.xl)
    val g by animateFloatAsState(glow, Sushrut.motion.tween(MotionTokens.SHEET), label = "cardGlow")
    Column(
        modifier.fillMaxWidth().glass(shape, accent, glow = g).padding(horizontal = Spacing.lg, vertical = Spacing.md + 2.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            AccentDot(accent)
            Text(kicker.uppercase(), style = Sushrut.type.labelSmall, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { heading() })
            trailing?.invoke(this)
        }
        content()
    }
}

/** A small glowing dot in an accent colour. */
@Composable
fun AccentDot(accent: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(12.dp)) {
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.55f), Color.Transparent)), radius = size.minDimension / 2)
        drawCircle(accent, radius = size.minDimension * 0.14f)
    }
}

/** Selectable pill used for quick replies, languages and filters: glass, lit aqua when selected. */
@Composable
fun SushrutChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val fg by animateColorAsState(if (selected) c.onAccent else c.text, m.stateSpring(), label = "chipFg")
    val sel by animateFloatAsState(if (selected) 1f else 0f, m.stateSpring(), label = "chipSel")
    Box(
        modifier
            // 40 dp pill, 48 dp touch target
            .minimumInteractiveComponentSize()
            .defaultMinSize(minHeight = 40.dp)
            .pressable(pressedScale = 0.93f, onClick = onClick)
            .then(if (sel > 0.01f) Modifier.accentGlow(c.accent, sel * 0.6f, CircleShape) else Modifier)
            .glass(CircleShape)
            .background(c.accent.copy(alpha = sel), CircleShape)
            .padding(horizontal = Spacing.lg, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Sushrut.type.labelMedium, color = fg, maxLines = 1)
    }
}

/** Tracked-caps label above a section. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier = modifier.fillMaxWidth().padding(top = Spacing.xs), style = Sushrut.type.labelSmall,
        color = Sushrut.colors.textMuted)
}

/** Kicker + large display heading used at the top of every screen. */
@Composable
fun ScreenHeading(title: String, kicker: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        if (kicker != null) Text(kicker.uppercase(), style = Sushrut.type.labelSmall, color = Sushrut.colors.textMuted)
        Text(title, style = Sushrut.type.displaySmall, color = Sushrut.colors.text, modifier = Modifier.semantics { heading() })
    }
}

/** Icon in a softly lit rounded square (list rows, quick actions). */
@Composable
fun IconMedallion(icon: ImageVector, accent: Color, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 44.dp) {
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.42f)).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(size * 0.5f))
    }
}
