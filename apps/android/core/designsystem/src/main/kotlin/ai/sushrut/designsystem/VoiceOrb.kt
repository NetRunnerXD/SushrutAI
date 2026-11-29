package ai.sushrut.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

/** Visual state of the orb, driven by the voice state machine. */
enum class OrbState { IDLE, LISTENING, THINKING, SPEAKING, INTERRUPTED, ERROR }

/** Pure geometry of the orb for one frame — kept separate so it can be unit-tested (incl. reduced motion). */
data class OrbFrame(val core: Float, val innerGlow: Float, val outerGlow: Float, val ripple: Float?, val arcStart: Float?)

object OrbMath {
    /**
     * @param breath 0..1 slow loop, @param phase 0..1 fast loop, @param level 0..1 real audio level (smoothed),
     * @param kick 0..1 one-shot shrink after an interruption.
     */
    fun frame(state: OrbState, level: Float, breath: Float, phase: Float, kick: Float, reduced: Boolean): OrbFrame {
        val lv = level.coerceIn(0f, 1f)
        val b = if (reduced) 0f else breath
        val core = when (state) {
            OrbState.IDLE -> 0.62f + 0.03f * b
            OrbState.LISTENING -> 0.6f + 0.22f * lv
            OrbState.SPEAKING -> 0.6f + 0.18f * lv + (if (reduced) 0f else 0.02f * b)
            OrbState.THINKING -> 0.6f + (if (reduced) 0f else 0.02f * b)
            OrbState.INTERRUPTED -> 0.58f - 0.06f * kick
            OrbState.ERROR -> 0.56f
        }
        val outer = core + 0.12f + 0.2f * lv + (if (state == OrbState.IDLE) 0.04f * b else 0f)
        // Ripples only while the patient's voice is actually loud enough to see — never a fake "listening" loop
        val ripple = if (!reduced && state == OrbState.LISTENING && lv > 0.12f) core + 0.08f + 0.3f * phase else null
        val arc = if (!reduced && state == OrbState.THINKING) phase * 360f else null
        return OrbFrame(core, core + 0.12f, max(outer, core + 0.14f), ripple, arc)
    }
}

/** One heartbeat (P wave, QRS spike, T wave) over u in 0..1; returns −0.35..1. Pure, so it is testable. */
fun ecg(u: Float): Float {
    val x = ((u % 1f) + 1f) % 1f
    return when {
        x < 0.08f -> 0f
        x < 0.12f -> sin((x - 0.08f) / 0.04f * PI.toFloat()) * 0.12f
        x < 0.16f -> 0f
        x < 0.18f -> -(x - 0.16f) / 0.02f * 0.18f
        x < 0.21f -> -0.18f + (x - 0.18f) / 0.03f * 1.18f
        x < 0.24f -> 1f - (x - 0.21f) / 0.03f * 1.35f
        x < 0.26f -> -0.35f + (x - 0.24f) / 0.02f * 0.35f
        x < 0.36f -> 0f
        x < 0.44f -> sin((x - 0.36f) / 0.08f * PI.toFloat()) * 0.22f
        else -> 0f
    }
}

/**
 * SushrutAI's living hero: three soft pastel blobs (peach, sage, lilac) that breathe and drift around each other
 * like watercolour, with a gentle highlight. [amplitude] (0–1) comes from real audio — the microphone while
 * listening, the reply's playback level while speaking — and makes the blobs swell and ripple. With [halo], calm
 * breathing rings expand from it in a 4-second rhythm (the home hero). Colours spring between states: sage leads
 * while listening, lilac and peach swirl faster while thinking, peach warms while speaking, coral/amber on error.
 * Reduced motion keeps every frame still. Geometry stays within [OrbMath]'s tested bounds.
 */
@Composable
fun VoiceOrb(state: OrbState, amplitude: Float, modifier: Modifier = Modifier, size: Dp = 200.dp, label: String = "Voice",
             halo: Boolean = false) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val reduced = m.reduced
    val loop = rememberInfiniteTransition(label = "orb")
    val breath by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 4000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val phase by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 1400, easing = LinearEasing)), label = "phase")
    val clock by loop.animateFloat(0f, 600f, infiniteRepeatable(tween(if (reduced) 1 else 600_000, easing = LinearEasing)), label = "clock")
    val t = if (reduced) 0f else clock
    val level by animateFloatAsState(amplitude.coerceIn(0f, 1f), m.gentleSpring(), label = "level")
    val kick = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == OrbState.INTERRUPTED && !reduced) { kick.snapTo(1f); kick.animateTo(0f, tween(MotionTokens.CARD)) } else kick.snapTo(0f)
    }
    val (t1, t2, t3) = when (state) {
        OrbState.ERROR, OrbState.INTERRUPTED -> Triple(c.danger, c.warn, c.blush)
        OrbState.LISTENING -> Triple(c.sage, c.blush, c.lilac)
        OrbState.THINKING -> Triple(c.lilac, c.blush, c.sage)
        OrbState.SPEAKING -> Triple(c.blush, c.sage, c.lilac)
        OrbState.IDLE -> Triple(c.blush, c.sage, c.lilac)
    }
    val c1 by animateColorAsState(t1, m.stateSpring(), label = "c1")
    val c2 by animateColorAsState(t2, m.stateSpring(), label = "c2")
    val c3 by animateColorAsState(t3, m.stateSpring(), label = "c3")
    val swirl = if (state == OrbState.THINKING) 2.4f else 1f
    Canvas(modifier.size(size).semantics { contentDescription = label }) {
        val r = this.size.minDimension / 2f
        val ctr = Offset(r, r)
        val f = OrbMath.frame(state, level, breath, phase, kick.value, reduced)
        val scale = if (halo) 0.56f else 0.8f
        val coreR = r * f.core * scale
        // Warm diffuse light behind
        drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.40f), c2.copy(alpha = 0.14f), Color.Transparent), ctr,
            r * f.outerGlow.coerceAtMost(1f)), radius = r * f.outerGlow.coerceAtMost(1f), center = ctr)
        // Breathing halo rings (home hero): calm 4 s rhythm, three rings offset in phase
        if (halo) for (k in 0 until 3) {
            val p = if (reduced) 0.35f + k * 0.2f else ((breath * 0.5f + t * 0.125f + k / 3f) % 1f)
            val rr = coreR * (1.15f + 0.75f * p)
            if (rr < r) drawCircle(c2.copy(alpha = 0.32f * (1f - p)), radius = rr, center = ctr, style = Stroke(r * 0.006f + r * 0.01f * (1f - p)))
        }
        // Listening ripple (only while the voice is loud — never a fake loop)
        f.ripple?.let { rr -> drawCircle(c1.copy(alpha = 0.35f * (1f - phase)), radius = (r * rr * scale * 1.25f).coerceAtMost(r), center = ctr, style = Stroke(r * 0.015f)) }
        // Three watercolour blobs
        val blobs = listOf(Triple(c3, Offset(0f, 0.16f), 0.78f), Triple(c2, Offset(0.14f, 0.02f), 0.92f), Triple(c1, Offset(-0.12f, -0.06f), 1f))
        blobs.forEachIndexed { j, (col, off, sz) ->
            val ph = j * 2f
            val cx = r + (off.x + 0.04f * sin(t * 0.5f * swirl + ph)) * coreR * 1.6f
            val cy = r + (off.y + 0.04f * cos(t * 0.4f * swirl + ph)) * coreR * 1.6f
            val br = (1f + (if (reduced) 0f else 0.05f * sin(t * 1.2f + ph)) + 0.12f * level) * sz * coreR * 0.95f
            val path = Path()
            val n = 60
            for (i in 0..n) {
                val a = i / n.toFloat() * 6.2832f
                val w = 1f + (if (reduced) 0f else 0.07f * sin(3 * a + t * 0.8f * swirl + ph) + 0.045f * sin(2 * a - t * 0.6f + ph)) +
                    level * 0.06f * sin(6 * a + t * 5f)
                val x = cx + cos(a) * br * w; val y = cy + sin(a) * br * w
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, Brush.radialGradient(listOf(col.copy(alpha = 0.85f), col.copy(alpha = 0.5f)), Offset(cx - br * 0.3f, cy - br * 0.3f), br * 1.3f))
        }
        // Soft highlight
        val hl = Offset(r - coreR * 0.35f, r - coreR * 0.5f)
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), hl, coreR * 0.42f), radius = coreR * 0.42f, center = hl)
        // Thinking: a soft dotted orbit
        f.arcStart?.let { start ->
            val d = coreR * 1.45f
            for (k in 0 until 6) {
                val a = Math.toRadians((start + k * 14f).toDouble()).toFloat()
                drawCircle(c1.copy(alpha = 0.9f - k * 0.13f), radius = r * (0.022f - k * 0.0025f), center = Offset(r + cos(a) * d, r + sin(a) * d))
            }
        }
    }
}

private fun lerpColor(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, a.alpha + (b.alpha - a.alpha) * t)

/**
 * Live waveform of real audio levels (newest on the right), drawn as rounded bars shading peach → sage. Draws exactly
 * what it is given — the microphone's recent levels — so silence looks flat.
 */
@Composable
fun VoiceWaveform(levels: List<Float>, modifier: Modifier = Modifier, height: Dp = 40.dp, bars: Int = 40) {
    val c = Sushrut.colors
    Canvas(modifier.fillMaxWidth().height(height).semantics { }) {
        val w = this.size.width; val h = this.size.height
        val slot = w / bars
        val shown = levels.takeLast(bars)
        val start = bars - shown.size
        shown.forEachIndexed { i, lv ->
            val l = lv.coerceIn(0f, 1f)
            val bh = (h * (0.08f + 0.92f * l))
            val x = (start + i) * slot + slot * 0.25f
            val col = lerpColor(c.blush, c.accent, (start + i) / bars.toFloat())
            drawRoundRect(col.copy(alpha = 0.3f + 0.7f * l), topLeft = Offset(x, (h - bh) / 2),
                size = Size(slot * 0.5f, bh), cornerRadius = CornerRadius(slot * 0.25f))
        }
    }
}
