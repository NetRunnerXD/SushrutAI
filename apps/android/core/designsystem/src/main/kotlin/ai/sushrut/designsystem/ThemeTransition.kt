package ai.sushrut.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.LayoutCoordinates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * Switches the theme (palette, mode) with a circular reveal: the screen as it was is snapshotted, the new colours are
 * applied underneath, and the old picture is wiped away in a circle growing from the tapped control (then fades).
 * Everything animates in the draw phase on one bitmap: no recomposition per frame, no colour tweening of the tree.
 */
class ThemeSwitcher internal constructor(private val scope: CoroutineScope, private val layer: GraphicsLayer, private val reduced: Boolean) {
    internal var snapshot by mutableStateOf<ImageBitmap?>(null)
    internal var origin by mutableStateOf(Offset.Unspecified)
    internal val progress = Animatable(1f)

    /** Runs [apply] (which changes the theme) behind a reveal from [from] (root coordinates; centre when unspecified). */
    fun switch(from: Offset = Offset.Unspecified, apply: () -> Unit) {
        if (reduced) { apply(); return }
        scope.launch {
            val shot = runCatching { layer.toImageBitmap() }.getOrNull()
            if (shot == null) { apply(); return@launch }
            origin = from; snapshot = shot
            progress.snapTo(0f)
            apply()
            progress.animateTo(1f, tween(620, easing = FastOutSlowInEasing))
            snapshot = null
        }
    }
}

val LocalThemeSwitcher = staticCompositionLocalOf<ThemeSwitcher?> { null }

/** Centre of a laid-out element in root coordinates: where a reveal should start. */
fun LayoutCoordinates.centerInRoot(): Offset = boundsInRoot().center

@Composable
fun ThemeTransitionHost(content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val reduced = Sushrut.motion.reduced
    val switcher = remember(layer, reduced) { ThemeSwitcher(scope, layer, reduced) }
    val hole = remember { Path() }
    Box(Modifier.drawWithContent {
        // The live screen is recorded into a layer (a display list, nearly free) so it can be snapshotted on demand
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
        val shot = switcher.snapshot ?: return@drawWithContent
        val p = switcher.progress.value
        val o = if (switcher.origin.isSpecified) switcher.origin else Offset(size.width / 2, size.height / 2)
        val far = maxOf(hypot(o.x, o.y), hypot(size.width - o.x, o.y), hypot(o.x, size.height - o.y), hypot(size.width - o.x, size.height - o.y))
        hole.rewind(); hole.addOval(androidx.compose.ui.geometry.Rect(o, far * p))
        clipPath(hole, ClipOp.Difference) {
            drawImage(shot, alpha = (1f - ((p - 0.7f) / 0.3f).coerceIn(0f, 1f)))
        }
    }) {
        CompositionLocalProvider(LocalThemeSwitcher provides switcher, content = content)
    }
}
