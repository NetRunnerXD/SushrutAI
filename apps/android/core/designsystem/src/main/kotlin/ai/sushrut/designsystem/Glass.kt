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
import androidx.compose.ui.draw.shadow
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch

/**
 * The app's surface. Three renderings from one call, chosen by the theme's [SurfaceStyle]:
 * - SOFT (Wellness, default): frosted cream over the backdrop, a warm diffuse shadow, a white hairline that catches
 *   light on the top edge, and an optional pastel wash of [accent] from the top-left corner.
 * - GLASS (Wellness Night): translucent warm glass, light-from-above hairline, accent wash.
 * - FLAT (high contrast): opaque surface with a strong outline, so legibility never depends on the backdrop.
 * [glow] (0–1) adds a soft halo in the accent (used while the AI is talking about that card).
 */
fun Modifier.glass(
    shape: Shape = RoundedCornerShape(Radius.xl),
    accent: Color? = null,
    strength: Float = 1f,
    glow: Float = 0f,
): Modifier = composed {
    val c = Sushrut.colors
    when (c.surfaceStyle) {
        SurfaceStyle.FLAT -> this.clip(shape).background(c.surface).border(if (glow > 0f) 2.dp else 1.dp, if (glow > 0f && accent != null) accent else c.outline, shape)
        SurfaceStyle.SOFT -> this
            .then(if (glow > 0f && accent != null) Modifier.accentGlow(accent, glow, shape) else Modifier)
            .shadow(14.dp * strength, shape, ambientColor = Color(0xFF8A5A2B).copy(alpha = 0.10f), spotColor = Color(0xFF8A5A2B).copy(alpha = 0.16f))
            .clip(shape)
            .background(c.surface.copy(alpha = 0.86f))
            .then(if (accent != null) Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = 0.13f * strength), Color.Transparent),
                start = Offset.Zero, end = Offset(800f, 700f))) else Modifier)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f),
                (accent ?: c.outline).copy(alpha = if (accent != null) 0.18f + 0.45f * glow else 0.55f))), shape)
        SurfaceStyle.GLASS -> this
            .then(if (glow > 0f && accent != null) Modifier.accentGlow(accent, glow, shape) else Modifier)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.07f * strength), Color.White.copy(alpha = 0.025f * strength))))
            .background(c.surface.copy(alpha = 0.5f))
            .then(if (accent != null) Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = 0.14f * strength), Color.Transparent),
                start = Offset.Zero, end = Offset(900f, 900f))) else Modifier)
            .border(1.dp, Brush.verticalGradient(listOf(
                (accent ?: Color.White).copy(alpha = if (accent != null) 0.38f + 0.4f * glow else 0.14f),
                Color.White.copy(alpha = 0.03f))), shape)
    }
}

private fun lerpSoft(a: Color, b: Color, t: Float) = Color(
    a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, 1f)

/** Soft light around a shape (stacked translucent rings: a cheap, version-independent glow). */
fun Modifier.accentGlow(color: Color, intensity: Float, shape: Shape = RoundedCornerShape(Radius.xl)): Modifier = drawBehind {
    if (intensity <= 0.01f) return@drawBehind
    val o = shape.createOutline(size, layoutDirection, this)
    val steps = 6
    val path = androidx.compose.ui.graphics.Path().apply { addOutline(o) }
    for (i in steps downTo 1) {
        val spread = i * 3.dp.toPx()
        val a = 0.06f * intensity * (1f - i / (steps + 1f))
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
 * Living backdrop: slow-drifting pastel light (peach top-left, sage right, lilac at the bottom) over cream — or over
 * warm umber at night. [primary]/[secondary] spring to new hues so the whole screen re-tints with state (listening,
 * thinking, an emergency warms it to coral). Static under reduced motion; plain in high contrast.
 */
@Composable
fun AuroraBackground(modifier: Modifier = Modifier, primary: Color = Sushrut.colors.blush, secondary: Color = Sushrut.colors.sage,
                     ember: Color = Sushrut.colors.lilac, intensity: Float = 1f) {
    val c = Sushrut.colors
    if (c.surfaceStyle == SurfaceStyle.FLAT) { Box(modifier.fillMaxSize().background(c.background)); return }
    val m = Sushrut.motion
    val a by animateColorAsState(primary, m.tween(1400), label = "auroraA")
    val b by animateColorAsState(secondary, m.tween(1400), label = "auroraB")
    val e by animateColorAsState(ember, m.tween(1400), label = "auroraE")
    val k by animateFloatAsState(intensity, m.tween(900), label = "auroraK")
    val loop = rememberInfiniteTransition(label = "aurora")
    // Read only in the draw block: the slow drift redraws the backdrop without recomposing anything
    val tt = loop.animateFloat(0f, 6.2832f, infiniteRepeatable(tween(if (m.reduced) 1 else 60_000, easing = LinearEasing)), label = "t")
    val dark = c.isDark
    Canvas(modifier.fillMaxSize()) {
        val t = if (m.reduced) 0f else tt.value
        drawRect(c.background)
        val w = size.width; val h = size.height
        fun bloom(col: Color, cx: Float, cy: Float, r: Float, alpha: Float) = drawCircle(
            Brush.radialGradient(listOf(col.copy(alpha = alpha), col.copy(alpha = alpha * 0.35f), Color.Transparent), Offset(cx, cy), r),
            radius = r, center = Offset(cx, cy))
        val g = if (dark) 0.42f else 1f
        bloom(a, w * (0.12f + 0.06f * sin(t)), h * (0.10f + 0.03f * cos(t * 1.3f)), w * 0.95f, 0.50f * k * g)
        bloom(b, w * (0.96f + 0.05f * cos(t * 0.8f)), h * (0.44f + 0.04f * sin(t * 1.1f)), w * 0.85f, 0.42f * k * g)
        bloom(e, w * (0.2f + 0.08f * cos(t * 0.6f)), h * (0.98f + 0.02f * sin(t)), w * 0.95f, 0.32f * k * g)
        if (dark) drawRect(Brush.radialGradient(listOf(Color.Transparent, c.background.copy(alpha = 0.7f)), Offset(w / 2f, h * 0.42f), h * 0.8f))
    }
}


/**
 * 3D press for cards: the surface tips toward the finger (up to [maxDeg]° on both axes, with a little perspective),
 * sinks to 97 % and springs back with an overshoot on release; a light haptic tick on touch-down. All values live in
 * Animatables read inside graphicsLayer, so the tilt never recomposes the card. Taps still reach clickable children.
 */
fun Modifier.tiltPress(enabled: Boolean = true, maxDeg: Float = 6f, haptic: Haptic? = Haptic.TAP): Modifier = composed {
    if (!enabled || Sushrut.motion.reduced) return@composed this
    val rx = remember { androidx.compose.animation.core.Animatable(0f) }
    val ry = remember { androidx.compose.animation.core.Animatable(0f) }
    val sc = remember { androidx.compose.animation.core.Animatable(1f) }
    val haptics = rememberHaptics()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val spring = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.45f, stiffness = 380f)
    val fast = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.9f, stiffness = 1400f)
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                haptic?.let { haptics.play(it) }
                fun aim(p: Offset) {
                    val nx = ((p.x / size.width) - 0.5f).coerceIn(-0.5f, 0.5f) * 2f
                    val ny = ((p.y / size.height) - 0.5f).coerceIn(-0.5f, 0.5f) * 2f
                    scope.launch { ry.animateTo(nx * maxDeg, fast) }
                    scope.launch { rx.animateTo(-ny * maxDeg, fast) }
                }
                aim(down.position)
                scope.launch { sc.animateTo(0.97f, fast) }
                while (true) {
                    val e = awaitPointerEvent()
                    val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) break
                    // a scroll gesture takes over: let the card settle instead of following the finger
                    if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop * 2) break
                    aim(ch.position)
                }
                scope.launch { rx.animateTo(0f, spring) }
                scope.launch { ry.animateTo(0f, spring) }
                scope.launch { sc.animateTo(1f, spring) }
            }
        }
        .graphicsLayer {
            rotationX = rx.value; rotationY = ry.value
            scaleX = sc.value; scaleY = sc.value
            cameraDistance = 14f * density
        }
}
