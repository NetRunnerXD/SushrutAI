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
    fun seconds(): Float = OrbTestClock.time ?: ((((System.nanoTime() - origin) / 1_000_000L) % 3_600_000L) / 1000f)
}

/** Preview/screenshot tests only: pins the orb clock to a given time (seconds) so frames are deterministic. */
object OrbTestClock { @Volatile var time: Float? = null }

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
             halo: Boolean = false, style: OrbStyle? = null) {
    val amp = rememberUpdatedState(amplitude)
    VoiceOrb(state, { amp.value }, modifier, size, label, halo, style)
}

/**
 * The same orb, with the audio level read through [amplitude] in the draw phase: a level that changes 30–50 times a
 * second redraws only the orb's canvas, never recomposes the screen around it. Every animated value (breath, phase,
 * clock, level, colours) is read inside the Canvas block and the three blob paths are reused frame to frame, so the
 * orb allocates almost nothing per frame.
 */
@Composable
fun VoiceOrb(state: OrbState, amplitude: () -> Float, modifier: Modifier = Modifier, size: Dp = 200.dp, label: String = "Voice",
             halo: Boolean = false, style: OrbStyle? = null) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val reduced = m.reduced
    val look = style ?: LocalOrbStyle.current
    // The loop only asks for a redraw every frame; the pose itself comes from the shared [OrbClock]
    val loop = rememberInfiniteTransition(label = "orb")
    val tick = loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 1000, easing = LinearEasing)), label = "tick")
    // Per-frame easing kept across frames: level, core size, swirl speed and its integrated phase, thinking-arc fade,
    // then (neural) spin speed, its integrated angle, listening squeeze and signal fade.
    // A state change eases these instead of snapping them (the swirl jumping from 1x to 2.4x at a large clock value
    // teleported the blobs for a moment whenever the orb went to or from "thinking")
    val ease = remember { floatArrayOf(0f, -1f, 1f, 0f, -1f, 0f, 0.3f, 0f, 1f, 0f) }
    val kick = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == OrbState.INTERRUPTED && !reduced) { kick.snapTo(1f); kick.animateTo(0f, tween(MotionTokens.CARD)) } else kick.snapTo(0f)
    }
    // Style morph: 0 = classic blobs, 1 = neural seed. The one orb instance cross-morphs (blobs melt into the
    // constellation, nodes bloom out of the core) instead of being swapped for another composable.
    val morph = remember { Animatable(if (look == OrbStyle.NEURAL) 1f else 0f) }
    LaunchedEffect(look) {
        val to = if (look == OrbStyle.NEURAL) 1f else 0f
        if (reduced) morph.snapTo(to) else morph.animateTo(to, tween(720, easing = FastOutSlowInEasing))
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
    // Neural palette: links in the deeper accent, nodes in the orb's first light, signals in its second (leaf green
    // on the logo palette), ink nodes navy; danger tints it on an interruption or error
    val alarm = state == OrbState.ERROR || state == OrbState.INTERRUPTED
    val linkS = animateColorAsState(if (alarm) c.danger else c.accent2, m.stateSpring(), label = "link")
    val nodeS = animateColorAsState(if (alarm) c.warn else c.blush, m.stateSpring(), label = "node")
    val sparkS = animateColorAsState(when { alarm -> c.danger; state == OrbState.THINKING -> c.lilac; else -> c.sage }, m.stateSpring(), label = "spark")
    val inkS = animateColorAsState(c.orbInk, m.stateSpring(), label = "ink")
    val swirlTarget = if (state == OrbState.THINKING) 2.4f else 1f
    val paths = remember { Array(3) { Path() } }
    val neural = remember { NeuralScratch() }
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
        if (ease[1] < 0f) { ease[3] = t; ease[7] = t * 0.3f }                  // first frame: start in step with the clock
        ease[3] += dt * ease[2]
        val swirlT = if (reduced) 0f else ease[3]
        val c1 = c1S.value; val c2 = c2S.value; val c3 = c3S.value
        val r = this.size.minDimension / 2f
        val ctr = Offset(r, r)
        val f = OrbMath.frame(state, level, breath, phase, kick.value, reduced)
        ease[1] = if (ease[1] < 0f || reduced) f.core else ease[1] + (f.core - ease[1]) * k
        ease[5] += ((if (f.arcStart != null) 1f else 0f) - ease[5]) * (if (reduced) 1f else (dt * 6f).coerceAtMost(1f))
        val mix = morph.value
        val scale = 0.8f   // halo rings sit between the blobs and the glow edge
        val coreR = r * ease[1] * scale
        val og = r * f.outerGlow.coerceAtMost(1f)
        drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = 0.40f - 0.12f * mix), c2.copy(alpha = 0.14f - 0.04f * mix), Color.Transparent), ctr, og), radius = og, center = ctr)
        if (halo || (mix > 0f && (state == OrbState.LISTENING || state == OrbState.SPEAKING))) for (k2 in 0 until 3) {
            val listening = state == OrbState.LISTENING && mix > 0.5f
            val p = if (reduced) 0.35f + k2 * 0.2f else ((breath * 0.5f + t * 0.125f + k2 / 3f) % 1f)
            // Neural: rings close in on the orb while it listens (taking words in), open out while it talks
            val rr = if (listening) coreR * (1.9f - 0.75f * p) else coreR * (1.15f + 0.75f * p)
            val al = if (listening) 0.35f * p else 0.32f * (1f - p)
            val col = lerpColor(c2, linkS.value, mix)
            if (rr < r) drawCircle(col.copy(alpha = al), radius = rr, center = ctr, style = Stroke(r * 0.006f + r * 0.01f * (if (listening) p else 1f - p)))
        }
        f.ripple?.let { rr -> drawCircle(c1.copy(alpha = 0.35f * (1f - phase) * (1f - mix)), radius = (r * rr * scale * 1.25f).coerceAtMost(r), center = ctr, style = Stroke(r * 0.015f)) }
        if (mix < 0.999f) {
            val a = 1f - mix
            val shrink = 1f - 0.35f * mix          // the blobs melt towards the core as the constellation appears
            for (j in 0 until 3) {
                val col = when (j) { 0 -> c3; 1 -> c2; else -> c1 }
                val ox = when (j) { 0 -> 0f; 1 -> 0.14f; else -> -0.12f }
                val oy = when (j) { 0 -> 0.16f; 1 -> 0.02f; else -> -0.06f }
                val sz = when (j) { 0 -> 0.78f; 1 -> 0.92f; else -> 1f }
                val ph = j * 2f
                val cx = r + (ox + 0.04f * sin(swirlT * 0.5f + ph)) * coreR * 1.6f * shrink
                val cy = r + (oy + 0.04f * cos(swirlT * 0.4f + ph)) * coreR * 1.6f * shrink
                val br = (1f + (if (reduced) 0f else 0.05f * sin(t * 1.2f + ph)) + 0.12f * level) * sz * coreR * 0.95f * shrink
                val path = paths[j]
                path.rewind()
                val n = 48
                for (i in 0..n) {
                    val an = i / n.toFloat() * 6.2832f
                    val w = 1f + (if (reduced) 0f else 0.07f * sin(3 * an + swirlT * 0.8f + ph) + 0.045f * sin(2 * an - t * 0.6f + ph)) +
                        level * 0.06f * sin(6 * an + t * 5f)
                    val x = cx + cos(an) * br * w; val y = cy + sin(an) * br * w
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                drawPath(path, Brush.radialGradient(listOf(col.copy(alpha = 0.85f * a), col.copy(alpha = 0.5f * a)), Offset(cx - br * 0.3f, cy - br * 0.3f), br * 1.3f))
            }
            val hl = Offset(r - coreR * 0.35f, r - coreR * 0.5f)
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f * a), Color.Transparent), hl, coreR * 0.42f), radius = coreR * 0.42f, center = hl)
        }
        if (mix > 0.001f) {
            // Neural seed: spin speed (idle 0.3, speaking 0.55, thinking 0.8 rad/s) eased and integrated; the sphere
            // squeezes a little while listening and every node pulses with the real level while speaking
            val spinTarget = when (state) { OrbState.SPEAKING -> 0.55f; OrbState.THINKING -> 0.8f; OrbState.INTERRUPTED, OrbState.ERROR -> 0.12f; else -> 0.3f }
            val e = if (reduced) 1f else (dt * 2.5f).coerceAtMost(1f)
            ease[6] += (spinTarget - ease[6]) * e
            ease[7] += dt * ease[6]
            val squeeze = when (state) {
                OrbState.LISTENING -> 0.9f + (if (reduced) 0f else 0.04f * sin(t * 3f))
                OrbState.THINKING -> 0.94f + (if (reduced) 0f else 0.02f * sin(t * 2f))
                OrbState.INTERRUPTED -> 0.92f - 0.06f * kick.value
                else -> 1f
            }
            ease[8] += (squeeze - ease[8]) * k
            val signalsOn = if (state == OrbState.IDLE || state == OrbState.ERROR || reduced) 0f else 1f
            ease[9] += (signalsOn - ease[9]) * (if (reduced) 1f else (dt * 4f).coerceAtMost(1f))
            val bloom = FastOutSlowInEasing.transform(mix)          // nodes bloom out of the core during the morph
            val sphereR = r * 0.5f * ease[8] * (1f + 0.08f * level) * (0.35f + 0.65f * bloom)
            drawNeural(neural, ctr, r, sphereR, if (reduced) 0f else ease[7], t, level, state == OrbState.SPEAKING, ease[9], mix,
                linkS.value, nodeS.value, sparkS.value, inkS.value)
        }
        // The thinking arc fades in and out rather than popping
        if (ease[5] > 0.02f && !reduced) {
            val start = phase * 360f
            val d = coreR * 1.45f
            for (j in 0 until 6) {
                val a = Math.toRadians((start + j * 14f).toDouble()).toFloat()
                drawCircle(c1.copy(alpha = (0.9f - j * 0.13f) * ease[5] * (1f - 0.55f * mix)), radius = r * (0.022f - j * 0.0025f), center = Offset(r + cos(a) * d, r + sin(a) * d))
            }
        }
    }
}

/**
 * O5 "Neural seed" geometry: 54 nodes on a Fibonacci sphere, linked to every neighbour closer than 0.52 (ported from
 * the brand board's orbs.js). Built once; each frame only rotates into a reused scratch buffer.
 */
internal object NeuralSeed {
    const val N = 54
    val pts: FloatArray = FloatArray(N * 3).also { p ->
        for (i in 0 until N) {
            val y = 1f - 2f * (i + 0.5f) / N; val rad = kotlin.math.sqrt(1f - y * y); val th = i * 2.39996f
            p[i * 3] = cos(th) * rad; p[i * 3 + 1] = y; p[i * 3 + 2] = sin(th) * rad
        }
    }
    val edges: IntArray = buildList {
        for (i in 0 until N) for (j in i + 1 until N) {
            val dx = pts[i * 3] - pts[j * 3]; val dy = pts[i * 3 + 1] - pts[j * 3 + 1]; val dz = pts[i * 3 + 2] - pts[j * 3 + 2]
            if (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) < 0.52f) { add(i); add(j) }
        }
    }.toIntArray()
}

internal class NeuralScratch {
    val x = FloatArray(NeuralSeed.N); val y = FloatArray(NeuralSeed.N); val z = FloatArray(NeuralSeed.N)
    val order = IntArray(NeuralSeed.N) { it }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNeural(
    s: NeuralScratch, ctr: Offset, r: Float, sphereR: Float, spin: Float, t: Float, level: Float, speaking: Boolean,
    signals: Float, alpha: Float, link: Color, node: Color, spark: Color, ink: Color,
) {
    val p = NeuralSeed.pts
    val ry = spin; val rx = 0.35f
    val cy = cos(ry); val sy = sin(ry); val cx = cos(rx); val sx = sin(rx)
    for (i in 0 until NeuralSeed.N) {
        val px = p[i * 3]; val py = p[i * 3 + 1]; val pz = p[i * 3 + 2]
        val pul = 1f + (if (speaking) 0.09f * level * sin(t * 9f + i) else 0f)
        val X = px * cy + pz * sy; var Z = -px * sy + pz * cy
        val Y = py * cx - Z * sx; Z = py * sx + Z * cx
        s.x[i] = ctr.x + X * sphereR * pul; s.y[i] = ctr.y + Y * sphereR * pul; s.z[i] = Z
    }
    val e = NeuralSeed.edges
    val lw = maxOf(r * 0.009f, 1f)
    val hop = kotlin.math.floor(t * 4f).toInt() % 7
    val sparkR = maxOf(r * 0.012f, 1.2f)
    var k = 0
    while (k < e.size) {
        val i = e[k]; val j = e[k + 1]; val idx = k / 2
        val zz = (s.z[i] + s.z[j]) / 2f
        drawLine(link.copy(alpha = (0.2f + 0.5f * (zz + 1f) / 2f) * alpha), Offset(s.x[i], s.y[i]), Offset(s.x[j], s.y[j]), lw)
        // Signals run along a rotating seventh of the links while it listens, thinks or talks
        if (signals > 0.01f && idx % 7 == hop) {
            val q = (t * 1.6f + idx * 0.13f) % 1f
            drawCircle(spark.copy(alpha = 0.9f * signals * alpha), sparkR, Offset(s.x[i] + (s.x[j] - s.x[i]) * q, s.y[i] + (s.y[j] - s.y[i]) * q))
        }
        k += 2
    }
    // Back to front (insertion sort on depth; almost sorted from the last frame, so nearly free)
    val o = s.order
    for (a in 1 until o.size) { val v = o[a]; var b = a - 1; while (b >= 0 && s.z[o[b]] > s.z[v]) { o[b + 1] = o[b]; b-- }; o[b + 1] = v }
    for (a in o.indices) {
        val i = o[a]
        val depth = (s.z[i] + 1f) / 2f
        val col = when { i % 9 == 0 -> spark; i % 3 == 0 -> ink; else -> node }
        drawCircle(col.copy(alpha = (0.35f + 0.65f * depth) * alpha), maxOf(r * (0.018f + 0.03f * depth), 0.9f), Offset(s.x[i], s.y[i]))
    }
    // The seed's soft heart, brighter with the voice
    drawCircle(lerpColor(node, Color.White, 0.4f).copy(alpha = (0.5f + 0.3f * level) * alpha), r * (0.05f + 0.03f * level), ctr)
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
