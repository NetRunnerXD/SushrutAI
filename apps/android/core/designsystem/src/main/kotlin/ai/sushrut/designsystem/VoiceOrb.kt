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

/**
 * SushrutAI's signature voice orb. [amplitude] (0–1) comes from real audio: the microphone while listening and the
 * reply's playback level while speaking (when the phone's own TTS speaks there is no level, and only the slow
 * built-in speaking pulse shows). Colours cross-fade between states; reduced motion keeps every frame still.
 */
@Composable
fun VoiceOrb(state: OrbState, amplitude: Float, modifier: Modifier = Modifier, size: Dp = 200.dp, label: String = "Voice") {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val reduced = m.reduced
    val loop = rememberInfiniteTransition(label = "orb")
    val breath by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 3200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    val phase by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 1400, easing = LinearEasing)), label = "phase")
    val level by animateFloatAsState(amplitude.coerceIn(0f, 1f), m.gentleSpring(), label = "level")
    val kick = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == OrbState.INTERRUPTED && !reduced) { kick.snapTo(1f); kick.animateTo(0f, tween(MotionTokens.CARD)) } else kick.snapTo(0f)
    }
    val (coreTarget, glowTarget) = when (state) {
        OrbState.ERROR, OrbState.INTERRUPTED -> c.warn to c.warnSoft
        OrbState.SPEAKING -> c.info to c.infoSoft
        else -> c.accent to c.accentSoft
    }
    val core by animateColorAsState(coreTarget, m.tween(MotionTokens.CARD), label = "core")
    val glow by animateColorAsState(glowTarget, m.tween(MotionTokens.CARD), label = "glow")

    Canvas(modifier.size(size).semantics { contentDescription = label }) {
        val r = this.size.minDimension / 2f
        val f = OrbMath.frame(state, level, breath, phase, kick.value, reduced)
        drawCircle(glow.copy(alpha = 0.5f), radius = r * f.outerGlow.coerceAtMost(1f))
        f.ripple?.let { rr -> drawCircle(core.copy(alpha = 0.35f * (1f - phase)), radius = r * rr.coerceAtMost(1f), style = Stroke(r * 0.025f)) }
        drawCircle(glow, radius = r * f.innerGlow)
        drawCircle(
            brush = Brush.radialGradient(listOf(core.copy(alpha = 0.85f), core), center = Offset(r * 0.8f, r * 0.7f), radius = r),
            radius = r * f.core,
        )
        f.arcStart?.let { start ->
            val d = 2 * r * f.core
            drawArc(Color.White.copy(alpha = 0.6f), startAngle = start, sweepAngle = 80f, useCenter = false,
                topLeft = Offset(r - d / 2, r - d / 2), size = Size(d, d), style = Stroke(width = r * 0.06f))
        }
    }
}

/**
 * Live waveform of real audio levels (newest on the right). Draws exactly what it is given — the microphone's
 * recent levels — so silence looks flat.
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
            val bh = (h * (0.08f + 0.92f * lv.coerceIn(0f, 1f)))
            val x = (start + i) * slot + slot * 0.2f
            drawRoundRect(c.accent.copy(alpha = 0.35f + 0.65f * lv.coerceIn(0f, 1f)), topLeft = Offset(x, (h - bh) / 2),
                size = Size(slot * 0.6f, bh), cornerRadius = CornerRadius(slot * 0.3f))
        }
    }
}
