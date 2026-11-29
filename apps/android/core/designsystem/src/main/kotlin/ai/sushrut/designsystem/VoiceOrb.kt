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
 * SushrutAI's living orb ("Prana"): a liquid aqua core with an iris rim, slow inner currents, a specular highlight
 * and drifting motes. [amplitude] (0–1) comes from real audio: the microphone while listening, the reply's playback
 * level while speaking. With [heartbeat] a pulse trace travels round it (the home hero); its tempo rises while
 * listening and thinking. Colours spring between states (aqua → iris while thinking → sky while speaking → amber on
 * error). Reduced motion keeps every frame still. Geometry stays within [OrbMath]'s tested bounds.
 */
@Composable
fun VoiceOrb(state: OrbState, amplitude: Float, modifier: Modifier = Modifier, size: Dp = 200.dp, label: String = "Voice",
             heartbeat: Boolean = false) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val reduced = m.reduced
    val loop = rememberInfiniteTransition(label = "orb")
    val breath by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 3200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val phase by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 1400, easing = LinearEasing)), label = "phase")
    // A free-running clock (seconds, wraps every 10 min) for currents, motes and the heartbeat
    val clock by loop.animateFloat(0f, 600f, infiniteRepeatable(tween(if (reduced) 1 else 600_000, easing = LinearEasing)), label = "clock")
    val t = if (reduced) 0f else clock
    val level by animateFloatAsState(amplitude.coerceIn(0f, 1f), m.gentleSpring(), label = "level")
    val kick = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == OrbState.INTERRUPTED && !reduced) { kick.snapTo(1f); kick.animateTo(0f, tween(MotionTokens.CARD)) } else kick.snapTo(0f)
    }
    val (coreTarget, rimTarget) = when (state) {
        OrbState.ERROR, OrbState.INTERRUPTED -> c.warn to c.danger
        OrbState.THINKING -> c.iris to c.accent
        OrbState.SPEAKING -> c.accent to c.info
        else -> c.accent to c.iris
    }
    val core by animateColorAsState(coreTarget, m.stateSpring(), label = "core")
    val rim by animateColorAsState(rimTarget, m.stateSpring(), label = "rim")
    val bpm = when (state) { OrbState.THINKING -> 96f; OrbState.LISTENING -> 84f; else -> 66f }
    val motes = remember { List(18) { i -> Triple((i * 2.39996f) % 6.2832f, 0.66f + (i * 37 % 30) / 100f, ((i * 53) % 100) / 100f) } }
    Canvas(modifier.size(size).semantics { contentDescription = label }) {
        val r = this.size.minDimension / 2f
        val ctr = Offset(r, r)
        val f = OrbMath.frame(state, level, breath, phase, kick.value, reduced)
        val beat = if (reduced) 0f else (t * bpm / 60f)
        val pulse = ecg(beat % 1f).coerceAtLeast(0f)
        // Core radius: OrbMath's core (0.56–0.82 of r) scaled down to leave room for the glow and the ring
        val coreR = r * f.core * (if (heartbeat) 0.6f else 0.78f) * (1f + 0.04f * pulse)
        // Glow
        drawCircle(Brush.radialGradient(listOf(core.copy(alpha = 0.40f), rim.copy(alpha = 0.16f), Color.Transparent), ctr,
            r * f.outerGlow.coerceAtMost(1f)), radius = r * f.outerGlow.coerceAtMost(1f), center = ctr)
        // Motes
        if (!reduced) motes.forEach { (a0, rr, z) ->
            val a = a0 + t * (0.05f + 0.1f * z) * (if (state == OrbState.THINKING) 3f else 1f) * (if (z > 0.5f) 1f else -1f)
            val d = r * (rr + 0.03f * sin(t * 2f + z * 9f)).coerceAtMost(0.97f)
            drawCircle(lerpColor(core, rim, z).copy(alpha = 0.25f + 0.5f * z), radius = r * (0.008f + 0.012f * z),
                center = Offset(r + cos(a) * d, r + sin(a) * d * 0.92f))
        }
        // Listening ripple (only while the voice is loud — never a fake loop)
        f.ripple?.let { rr -> drawCircle(core.copy(alpha = 0.35f * (1f - phase)), radius = r * rr.coerceAtMost(1f), center = ctr, style = Stroke(r * 0.02f)) }
        // Liquid core
        val blob = Path()
        val n = 72
        for (i in 0..n) {
            val a = i / n.toFloat() * 6.2832f
            val w = 1f + (if (reduced) 0f else 0.022f * sin(3 * a + t * 1.3f) + 0.016f * sin(5 * a - t * 1.9f) + 0.014f * sin(2 * a + t * 0.7f) +
                level * 0.06f * sin(7 * a + t * 6f))
            val x = r + cos(a) * coreR * w; val y = r + sin(a) * coreR * w
            if (i == 0) blob.moveTo(x, y) else blob.lineTo(x, y)
        }
        blob.close()
        drawPath(blob, Brush.radialGradient(listOf(Color.White.copy(alpha = 0.95f), lerpColor(core, Color.White, 0.25f), core.copy(alpha = 0.95f), rim.copy(alpha = 0.9f)),
            center = Offset(r - coreR * 0.35f, r - coreR * 0.4f), radius = coreR * 1.25f))
        clipPath(blob) {
            for (j in 0 until 3) {
                val a = t * (0.4f + j * 0.17f) + j * 2.1f
                val cc = Offset(r + cos(a) * coreR * 0.45f, r + sin(a * 1.3f) * coreR * 0.4f)
                drawCircle(Brush.radialGradient(listOf((if (j % 2 == 1) rim else Color(0xFFC8FFF5)).copy(alpha = 0.4f), Color.Transparent), cc, coreR * 0.8f),
                    radius = coreR * 0.8f, center = cc)
            }
            drawCircle(Brush.radialGradient(listOf(Color.Transparent, rim.copy(alpha = 0.55f)), ctr, coreR * 1.05f), radius = coreR * 1.1f, center = ctr)
            val hl = Offset(r - coreR * 0.38f, r - coreR * 0.45f)
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.7f), Color.Transparent), hl, coreR * 0.38f), radius = coreR * 0.38f, center = hl)
        }
        // Thinking: a bright arc sweeping round the core
        f.arcStart?.let { start ->
            val d = 2 * coreR * 1.14f
            drawArc(Color.White.copy(alpha = 0.55f), startAngle = start, sweepAngle = 80f, useCenter = false,
                topLeft = Offset(r - d / 2, r - d / 2), size = Size(d, d), style = Stroke(width = r * 0.025f, cap = StrokeCap.Round))
        }
        // Heartbeat ring: an ECG trace that travels round the orb, its tail fading
        if (heartbeat) {
            val ringR = coreR + r * 0.2f
            val head = if (reduced) 0.12f else (beat * 0.25f) % 1f
            val seg = 200
            fun pt(u: Float): Offset { val a = u * 6.2832f - PI.toFloat() / 2; val rr = ringR + ecg(u * 6f) * r * 0.075f; return Offset(r + cos(a) * rr, r + sin(a) * rr) }
            drawCircle(Color.White.copy(alpha = 0.06f), radius = ringR, center = ctr, style = Stroke(r * 0.004f))
            for (i in 0 until seg) {
                val u0 = i / seg.toFloat(); val u1 = (i + 1) / seg.toFloat()
                val d = ((head - u1) + 1f) % 1f
                val tail = (1f - d).let { it * it }.let { if (reduced) 0.5f else it }
                if (tail < 0.02f) continue
                drawLine(lerpColor(rim, core, tail).copy(alpha = 0.85f * tail), pt(u0), pt(u1), strokeWidth = r * (0.006f + 0.012f * tail), cap = StrokeCap.Round)
            }
            val h = pt(head)
            drawCircle(Brush.radialGradient(listOf(core.copy(alpha = 0.9f), Color.Transparent), h, r * 0.07f), radius = r * 0.07f, center = h)
            drawCircle(Color.White, radius = r * 0.012f, center = h)
        }
    }
}

private fun lerpColor(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, a.alpha + (b.alpha - a.alpha) * t)

/**
 * Live waveform of real audio levels (newest on the right), drawn as rounded bars lit aqua → iris. Draws exactly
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
            val col = lerpColor(c.iris, c.accent, (start + i) / bars.toFloat())
            drawRoundRect(col.copy(alpha = 0.3f + 0.7f * l), topLeft = Offset(x, (h - bh) / 2),
                size = Size(slot * 0.5f, bh), cornerRadius = CornerRadius(slot * 0.25f))
        }
    }
}
