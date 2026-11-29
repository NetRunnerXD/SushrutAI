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
import androidx.compose.runtime.rememberUpdatedState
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

/**
 * One clock for every orb in the app. Each orb used to start its own loops at zero, so an orb that was recreated (the
 * header orb appearing, the screen changing) jumped to a different pose; now any orb at any moment draws the same pose.
 */
internal object OrbClock {
    private val origin = System.nanoTime()
    /** Seconds since the app started, wrapped every hour (a float keeps millisecond precision well past that). */
    fun seconds(): Float = (((System.nanoTime() - origin) / 1_000_000L) % 3_600_000L) / 1000f
}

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
    val amp = rememberUpdatedState(amplitude)
    VoiceOrb(state, { amp.value }, modifier, size, label, halo)
}

/**
 * The same orb, with the audio level read through [amplitude] in the draw phase: a level that changes 30–50 times a
 * second redraws only the orb's canvas, never recomposes the screen around it. Every animated value (breath, phase,
 * clock, level, colours) is read inside the Canvas block and the three blob paths are reused frame to frame, so the
 * orb allocates almost nothing per frame.
 */
@Composable
fun VoiceOrb(state: OrbState, amplitude: () -> Float, modifier: Modifier = Modifier, size: Dp = 200.dp, label: String = "Voice",
             halo: Boolean = false) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val reduced = m.reduced
    // The loop only asks for a redraw every frame; the pose itself comes from the shared [OrbClock]
    val loop = rememberInfiniteTransition(label = "orb")
    val tick = loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 1000, easing = LinearEasing)), label = "tick")
    // Per-frame easing kept across frames: level, core size, swirl speed and its integrated phase, thinking-arc fade.
    // A state change eases these instead of snapping them (the swirl jumping from 1x to 2.4x at a large clock value
    // teleported the blobs for a moment whenever the orb went to or from "thinking")
    val ease = remember { floatArrayOf(0f, -1f, 1f, 0f, -1f, 0f) }   // level, core, swirl, swirlPhase, lastT, arc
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
    val c1S = animateColorAsState(t1, m.stateSpring(), label = "c1")
    val c2S = animateColorAsState(t2, m.stateSpring(), label = "c2")
    val c3S = animateColorAsState(t3, m.stateSpring(), label = "c3")
    val swirlTarget = if (state == OrbState.THINKING) 2.4f else 1f
    val paths = remember { Array(3) { Path() } }
    Canvas(modifier.size(size).semantics { contentDescription = label }) {
        tick.value   // subscribe to frames
        val now = OrbClock.seconds()
        val t = if (reduced) 0f else now
        val breath = if (reduced) 0f else FastOutSlowInEasing.transform(((now / 4f) % 2f).let { if (it > 1f) 2f - it else it })
        val phase = if (reduced) 0f else (now / 1.4f) % 1f
        val dt = if (ease[4] < 0f || t < ease[4] || t - ease[4] > 0.25f) 0.016f else t - ease[4]
        ease[4] = t
        val k = if (reduced) 1f else (dt * 10f).coerceAtMost(1f)            // ≈ 100 ms time constant
        val target = if (state == OrbState.LISTENING || state == OrbState.SPEAKING) amplitude().coerceIn(0f, 1f) else 0f
        ease[0] += (target - ease[0]) * (if (reduced) 1f else 0.22f)
        val level = ease[0]
        ease[2] += (swirlTarget - ease[2]) * (if (reduced) 1f else (dt * 3f).coerceAtMost(1f))
        if (ease[1] < 0f) ease[3] = t                                          // first frame: start in step with the clock
        ease[3] += dt * ease[2]
        val swirlT = if (reduced) 0f else ease[3]
        val c1 = c1S.value; val c2 = c2S.value; val c3 = c3S.value
        val r = this.size.minDimension / 2f
        val ctr = Offset(r, r)
        val f = OrbMath.frame(state, level, breath, phase, kick.value, reduced)
        ease[1] = if (ease[1] < 0f || reduced) f.core else ease[1] + (f.core - ease[1]) * k
        ease[5] += ((if (f.arcStart != null) 1f else 0f) - ease[5]) * (if (reduced) 1f else (dt * 6f).coerceAtMost(1f))
        val scale = 0.8f   // halo rings sit between the blobs and the glow edge
        val coreR = r * ease[1] * scale
        val og = r * f.outerGlow.coerceAtMost(1f)
        drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.40f), c2.copy(alpha = 0.14f), Color.Transparent), ctr, og), radius = og, center = ctr)
        if (halo) for (k in 0 until 3) {
            val p = if (reduced) 0.35f + k * 0.2f else ((breath * 0.5f + t * 0.125f + k / 3f) % 1f)
            val rr = coreR * (1.15f + 0.75f * p)
            if (rr < r) drawCircle(c2.copy(alpha = 0.32f * (1f - p)), radius = rr, center = ctr, style = Stroke(r * 0.006f + r * 0.01f * (1f - p)))
        }
        f.ripple?.let { rr -> drawCircle(c1.copy(alpha = 0.35f * (1f - phase)), radius = (r * rr * scale * 1.25f).coerceAtMost(r), center = ctr, style = Stroke(r * 0.015f)) }
        for (j in 0 until 3) {
            val col = when (j) { 0 -> c3; 1 -> c2; else -> c1 }
            val ox = when (j) { 0 -> 0f; 1 -> 0.14f; else -> -0.12f }
            val oy = when (j) { 0 -> 0.16f; 1 -> 0.02f; else -> -0.06f }
            val sz = when (j) { 0 -> 0.78f; 1 -> 0.92f; else -> 1f }
            val ph = j * 2f
            val cx = r + (ox + 0.04f * sin(swirlT * 0.5f + ph)) * coreR * 1.6f
            val cy = r + (oy + 0.04f * cos(swirlT * 0.4f + ph)) * coreR * 1.6f
            val br = (1f + (if (reduced) 0f else 0.05f * sin(t * 1.2f + ph)) + 0.12f * level) * sz * coreR * 0.95f
            val path = paths[j]
            path.rewind()
            val n = 48
            for (i in 0..n) {
                val a = i / n.toFloat() * 6.2832f
                val w = 1f + (if (reduced) 0f else 0.07f * sin(3 * a + swirlT * 0.8f + ph) + 0.045f * sin(2 * a - t * 0.6f + ph)) +
                    level * 0.06f * sin(6 * a + t * 5f)
                val x = cx + cos(a) * br * w; val y = cy + sin(a) * br * w
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, Brush.radialGradient(listOf(col.copy(alpha = 0.85f), col.copy(alpha = 0.5f)), Offset(cx - br * 0.3f, cy - br * 0.3f), br * 1.3f))
        }
        val hl = Offset(r - coreR * 0.35f, r - coreR * 0.5f)
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), hl, coreR * 0.42f), radius = coreR * 0.42f, center = hl)
        // The thinking arc fades in and out rather than popping
        if (ease[5] > 0.02f && !reduced) {
            val start = phase * 360f
            val d = coreR * 1.45f
            for (j in 0 until 6) {
                val a = Math.toRadians((start + j * 14f).toDouble()).toFloat()
                drawCircle(c1.copy(alpha = (0.9f - j * 0.13f) * ease[5]), radius = r * (0.022f - j * 0.0025f), center = Offset(r + cos(a) * d, r + sin(a) * d))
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
    val lv = rememberUpdatedState(levels)
    VoiceWaveform({ lv.value }, modifier, height, bars)
}

/** [levels] is read in the draw phase, so new microphone samples redraw only this canvas. */
@Composable
fun VoiceWaveform(levels: () -> List<Float>, modifier: Modifier = Modifier, height: Dp = 40.dp, bars: Int = 40) {
    val c = Sushrut.colors
    Canvas(modifier.fillMaxWidth().height(height).semantics { }) {
        val w = this.size.width; val h = this.size.height
        val slot = w / bars
        val all = levels()
        val from = (all.size - bars).coerceAtLeast(0)
        val count = all.size - from
        val start = bars - count
        for (i in 0 until count) {
            val l = all[from + i].coerceIn(0f, 1f)
            val bh = (h * (0.08f + 0.92f * l))
            val x = (start + i) * slot + slot * 0.25f
            val col = lerpColor(c.blush, c.accent, (start + i) / bars.toFloat())
            drawRoundRect(col.copy(alpha = 0.3f + 0.7f * l), topLeft = Offset(x, (h - bh) / 2),
                size = Size(slot * 0.5f, bh), cornerRadius = CornerRadius(slot * 0.25f))
        }
    }
}
