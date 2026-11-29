package ai.sushrut.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import androidx.compose.ui.graphics.addOutline
import kotlin.math.sin

/**
 * Frosted glass: a translucent fill lit from above, an optional accent wash in the top-left corner, and a
 * hairline that is bright on the top edge and fades towards the bottom. On light / high-contrast themes it
 * falls back to an opaque surface with a normal outline, so readability never depends on what is behind it.
 */
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(Radius.xl),
    accent: Color? = null,
    strength: Float = 1f,
    glow: Float = 0f,
): Modifier = composed {
    val c = Sushrut.colors
    if (!c.isDark) {
        return@composed this.clip(shape).background(accent?.let { lerpSoft(c.surface, it, 0.10f) } ?: c.surface)
            .border(1.dp, if (glow > 0f && accent != null) accent else c.outline, shape)
    }
    this
        .then(if (glow > 0f && accent != null) Modifier.accentGlow(accent, glow, shape) else Modifier)
        .clip(shape)
        .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.075f * strength), Color.White.copy(alpha = 0.03f * strength))))
        .background(c.surface.copy(alpha = 0.42f))
        .then(if (accent != null) Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = 0.16f * strength), Color.Transparent),
            start = Offset.Zero, end = Offset(900f, 900f))) else Modifier)
        .border(1.dp, Brush.verticalGradient(listOf(
            (accent ?: Color.White).copy(alpha = if (accent != null) 0.42f + 0.4f * glow else 0.16f),
            Color.White.copy(alpha = 0.03f))), shape)
}

private fun lerpSoft(a: Color, b: Color, t: Float) = Color(
    a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, 1f)

/** Soft light around a shape (stacked translucent rings: a cheap, version-independent glow). */
fun Modifier.accentGlow(color: Color, intensity: Float, shape: Shape = RoundedCornerShape(Radius.xl)): Modifier = drawBehind {
    if (intensity <= 0.01f) return@drawBehind
    val o = shape.createOutline(size, layoutDirection, this)
    val steps = 6
    for (i in steps downTo 1) {
        val spread = i * 3.dp.toPx()
        val a = 0.07f * intensity * (1f - i / (steps + 1f))
        val path = androidx.compose.ui.graphics.Path().apply { addOutline(o) }
        drawPath(path, color.copy(alpha = a), style = androidx.compose.ui.graphics.drawscope.Stroke(width = spread * 2))
    }
}

/**
 * Springy press feedback for anything tappable: shrinks to [pressedScale] while held, overshoots back, and plays a
 * light haptic tick on release. Pass the same [interaction] to `clickable`.
 */
fun Modifier.pressScale(interaction: MutableInteractionSource, pressedScale: Float = 0.95f): Modifier = composed {
    val pressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) pressedScale else 1f, Sushrut.motion.pressSpring(), label = "press")
    graphicsLayer { scaleX = s; scaleY = s }
}

/** clickable + spring press + haptic tick in one. */
fun Modifier.pressable(role: Role = Role.Button, enabled: Boolean = true, pressedScale: Float = 0.95f,
                       haptic: Haptic? = Haptic.TAP, onClick: () -> Unit): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    this.pressScale(interaction, pressedScale)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = role) {
            haptic?.let { haptics.play(it) }; onClick()
        }
}

/** Round glass icon button. */
@Composable
fun GlassIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 46.dp, accent: Color? = null,
                    content: @Composable BoxScope.() -> Unit) {
    Box(modifier.size(size).pressable(pressedScale = 0.88f, onClick = onClick).glass(CircleShape, accent),
        contentAlignment = Alignment.Center, content = content)
}

/**
 * Midnight backdrop: slow-drifting light blooms (aqua, iris, a warm ember at the bottom) with a vignette. The
 * bloom colours spring to [primary]/[secondary] so the whole screen re-tints with state (listening, thinking,
 * emergency). Static under reduced motion; plain background on light themes.
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier, primary: Color = Sushrut.colors.accent, secondary: Color = Sushrut.colors.iris,
                     ember: Color = Sushrut.colors.danger, intensity: Float = 1f) {
    val c = Sushrut.colors
    if (!c.isDark) { Box(modifier.fillMaxSize().background(c.background)); return }
    val m = Sushrut.motion
    val a by animateColorAsState(primary, m.tween(1200), label = "auroraA")
    val b by animateColorAsState(secondary, m.tween(1200), label = "auroraB")
    val e by animateColorAsState(ember, m.tween(1200), label = "auroraE")
    val k by animateFloatAsState(intensity, m.tween(900), label = "auroraK")
    val loop = rememberInfiniteTransition(label = "aurora")
    val tt by loop.animateFloat(0f, 6.2832f, infiniteRepeatable(tween(if (m.reduced) 1 else 52_000, easing = LinearEasing)), label = "t")
    val t = if (m.reduced) 0f else tt
    Canvas(modifier.fillMaxSize()) {
        drawRect(c.background)
        val w = size.width; val h = size.height
        fun bloom(col: Color, cx: Float, cy: Float, r: Float, alpha: Float) = drawCircle(
            Brush.radialGradient(listOf(col.copy(alpha = alpha), col.copy(alpha = alpha * 0.32f), Color.Transparent), Offset(cx, cy), r),
            radius = r, center = Offset(cx, cy))
        bloom(a, w * (0.18f + 0.08f * sin(t)), h * (0.16f + 0.04f * cos(t * 1.3f)), w * 0.98f, 0.26f * k)
        bloom(b, w * (0.92f + 0.06f * cos(t * 0.8f)), h * (0.40f + 0.05f * sin(t * 1.1f)), w * 0.88f, 0.22f * k)
        bloom(e, w * (0.25f + 0.1f * cos(t * 0.6f)), h * (0.98f + 0.02f * sin(t)), w * 0.92f, 0.10f * k)
        drawRect(Brush.radialGradient(listOf(Color.Transparent, c.background.copy(alpha = 0.8f)), Offset(w / 2f, h * 0.42f), h * 0.8f))
    }
}
