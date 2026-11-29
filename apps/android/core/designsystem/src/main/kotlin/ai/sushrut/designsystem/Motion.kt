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
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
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
 * Staggered entrance: rises 18 dp, un-blurs and fades in, [index] × [MotionTokens.STAGGER] ms after first
 * composition. [key] makes it play once per item (survives scrolling); reduced motion shows it at once.
 */
fun Modifier.rise(index: Int = 0, key: Any? = null, distance: Float = 18f): Modifier = composed {
    val reduced = Sushrut.motion.reduced
    var done by rememberSaveable(key ?: Unit) { mutableStateOf(reduced) }
    val p = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!done) { delay(MotionTokens.STAGGER.toLong() * index); p.animateTo(1f, tween(720, easing = EmphasizedDecelerate)); done = true }
    }
    val v = p.value
    this
        .graphicsLayer { alpha = v; translationY = (1f - v) * distance.dp.toPx() }
        .then(if (v < 1f) Modifier.blur((8f * (1f - v)).dp, BlurredEdgeTreatment.Unbounded) else Modifier)
}

/**
 * Streaming AI text: each newly arrived word rises, un-blurs and fades in. Words already shown never replay (keyed
 * by index), so a growing draft only animates its tail. `**bold**` spans from the model are honoured. When
 * [animate] is false the text renders at once (history, reduced motion). Screen readers get the whole text once.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StreamingText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, animate: Boolean = true,
                  boldColor: Color = color) {
    val reduced = Sushrut.motion.reduced
    // Paragraphs keep the model's line breaks; word keys run across paragraphs so only new words animate
    val paragraphs = remember(text) { text.split('\n').map { tokenize(it) } }
    androidx.compose.foundation.layout.Column(modifier.clearAndSetSemantics { contentDescription = text.replace("**", "") }) {
        var n = 0
        paragraphs.forEach { words ->
            if (words.isEmpty()) { androidx.compose.foundation.layout.Spacer(Modifier.graphicsLayer { }.then(Modifier)); return@forEach }
            val start = n; n += words.size
            FlowRow {
                words.forEachIndexed { j, (w, bold) ->
                    key(start + j) { Word(w, if (bold) style.merge(SpanStyle(fontWeight = FontWeight.SemiBold)) else style, if (bold) boldColor else color, animate && !reduced) }
                }
            }
        }
    }
}

private fun tokenize(text: String): List<Pair<String, Boolean>> {
    val out = ArrayList<Pair<String, Boolean>>()
    var bold = false
    text.split(" ").filter { it.isNotEmpty() }.forEach { raw ->
        val parts = raw.split("**")
        val sb = StringBuilder()
        parts.forEachIndexed { i, part ->
            if (i > 0) { if (sb.isNotEmpty()) { out += sb.toString() to bold; sb.clear() }; bold = !bold }
            sb.append(part)
        }
        if (sb.isNotEmpty()) out += sb.toString() to bold
        // keep the space after the word
        if (out.isNotEmpty()) out[out.lastIndex] = out.last().first + " " to out.last().second
    }
    return out
}

@Composable
private fun Word(word: String, style: TextStyle, color: Color, animate: Boolean) {
    val p = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { if (animate) p.animateTo(1f, tween(620, easing = EmphasizedDecelerate)) }
    val v = p.value
    Text(word, style = style, color = color, modifier = Modifier
        .graphicsLayer { alpha = v; translationY = (1f - v) * 8.dp.toPx() }
        .then(if (v < 1f) Modifier.blur((9f * (1f - v)).dp, BlurredEdgeTreatment.Unbounded) else Modifier))
}
