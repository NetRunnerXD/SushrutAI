package ai.sushrut.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Fast start, long silky settle. */
val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/**
 * Staggered entrance: rises [distance] dp, scales up from 96 % and fades in, [index] × [MotionTokens.STAGGER] ms after
 * first composition. [key] makes it play once per item (survives scrolling); reduced motion shows it at once.
 * The animated value is read only inside the graphicsLayer block, so the entrance never recomposes the content —
 * and there is no blur (a RenderEffect per item made scrolling lists drop frames).
 */
fun Modifier.rise(index: Int = 0, key: Any? = null, distance: Float = 18f): Modifier = composed {
    val reduced = Sushrut.motion.reduced
    var done by rememberSaveable(key ?: Unit) { mutableStateOf(reduced) }
    val p = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!done) { delay(MotionTokens.STAGGER.toLong() * index); p.animateTo(1f, tween(620, easing = EmphasizedDecelerate)); done = true }
    }
    this.graphicsLayer {
        val v = p.value
        alpha = v; translationY = (1f - v) * distance.dp.toPx()
        val s = 0.96f + 0.04f * v; scaleX = s; scaleY = s
    }
}

/** `**bold**` markup → annotated text (bold spans in [boldColor]); the markers themselves are dropped. */
fun boldAnnotated(text: String, boldColor: Color): AnnotatedString = buildAnnotatedString {
    val parts = text.split("**")
    parts.forEachIndexed { i, part ->
        if (i % 2 == 1 && i < parts.lastIndex) withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, color = boldColor)) { append(part) }
        else append(if (i % 2 == 1) "**$part" else part)
    }
}

/**
 * Streaming AI text with an "ink" reveal: the whole text is laid out once (so lines never reflow while it streams),
 * then a soft feathered mask sweeps along the lines as characters arrive, with a small glowing nib at the edge.
 * The reveal position is animated and read only in the draw phase — no recomposition, no relayout per frame and no
 * per-word composables (the old FlowRow of blurred words cost one layer per word). [animate] false shows it at once.
 * Screen readers get the whole text.
 */
@Composable
fun StreamingText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, animate: Boolean = true,
                  boldColor: Color = color, nib: Color = Sushrut.colors.blush) {
    val reduced = Sushrut.motion.reduced
    val annotated = remember(text, boldColor) { boldAnnotated(text, boldColor) }
    val len = annotated.length
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    val shown = remember { Animatable(if (animate && !reduced) 0f else len.toFloat()) }
    LaunchedEffect(len, animate) {
        if (!animate || reduced) shown.snapTo(len.toFloat())
        else if (shown.value < len) {
            // ~70 characters a second, sped up when far behind, so the reveal keeps pace with the stream
            val behind = len - shown.value
            shown.animateTo(len.toFloat(), tween((behind * 14f).toInt().coerceIn(180, 1600), easing = LinearEasing))
        } else shown.snapTo(len.toFloat())
    }
    val feather = with(LocalDensity.current) { 56.dp.toPx() }
    val nibR = with(LocalDensity.current) { 3.5.dp.toPx() }
    Text(annotated, style = style, color = color, onTextLayout = { layout[0] = it },
        modifier = modifier
            .graphicsLayer {
                compositingStrategy = if (shown.value < len) CompositingStrategy.Offscreen else CompositingStrategy.Auto
            }
            .drawWithContent {
                drawContent()
                val n = shown.value
                val l = layout[0] ?: return@drawWithContent
                if (n >= len || len == 0) return@drawWithContent
                val off = n.toInt().coerceIn(0, len - 1)
                val line = l.getLineForOffset(off)
                val x = l.getHorizontalPosition(off, true)
                val top = l.getLineTop(line); val bottom = l.getLineBottom(line)
                // Everything below the current line is not written yet
                if (bottom < size.height) drawRect(Color.Black, Offset(0f, bottom), Size(size.width, size.height - bottom), blendMode = BlendMode.DstOut)
                // The current line fades out over a short feather before the nib
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = x - feather, endX = x),
                    Offset(0f, top), Size(size.width, bottom - top), blendMode = BlendMode.DstOut)
                drawCircle(nib, nibR, Offset(x - feather * 0.35f, (top + bottom) / 2f))
                drawCircle(nib.copy(alpha = 0.35f), nibR * 2.6f, Offset(x - feather * 0.35f, (top + bottom) / 2f))
            })
}
