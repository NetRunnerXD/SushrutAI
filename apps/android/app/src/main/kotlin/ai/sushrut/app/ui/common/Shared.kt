package ai.sushrut.app.ui.common

import ai.sushrut.designsystem.Sushrut
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed

/** The app-wide shared-transition scope (one SharedTransitionLayout around the NavHost). */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }

/** The current destination's enter/exit scope, provided by each NavHost entry. */
val LocalNavScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** True on top-level destinations (bottom-bar tabs): no back button, and room left for the floating bar. */
val LocalInTab = compositionLocalOf { false }

/**
 * Container transform between screens: the element with the same [key] on the old and new screen morphs bounds
 * (spring), cross-fading its content. Used for Home tiles → screen headings, the orb → the chat, a consultation
 * row → its detail. No-op outside the NavHost, in previews and under reduced motion.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
fun Modifier.sharedHero(key: String): Modifier = composed {
    val s = LocalSharedScope.current
    val a = LocalNavScope.current
    if (s == null || a == null || Sushrut.motion.reduced) return@composed this
    with(s) {
        this@composed.sharedBounds(
            rememberSharedContentState(key), a,
            boundsTransform = { _, _ -> spring(dampingRatio = 0.82f, stiffness = 340f) },
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
        )
    }
}

/** Like [sharedHero] but for an element that looks the same on both screens (the orb): it moves and scales. */
@OptIn(ExperimentalSharedTransitionApi::class)
fun Modifier.sharedOrb(key: String = "orb"): Modifier = composed {
    val s = LocalSharedScope.current
    val a = LocalNavScope.current
    if (s == null || a == null || Sushrut.motion.reduced) return@composed this
    with(s) {
        this@composed.sharedElement(rememberSharedContentState(key), a,
            boundsTransform = { _, _ -> spring(dampingRatio = 0.78f, stiffness = 300f) })
    }
}
