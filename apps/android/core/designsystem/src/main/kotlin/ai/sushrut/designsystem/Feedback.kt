package ai.sushrut.designsystem

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline

/** A diagonal sheen sweeping across a placeholder (static under reduced motion). */
fun Modifier.shimmer(): Modifier = composed {
    val c = Sushrut.colors
    val base = if (c.isDark) Color.White.copy(alpha = 0.05f) else c.surfaceSunken
    val hi = if (c.isDark) Color.White.copy(alpha = 0.14f) else c.outline
    val reduced = Sushrut.motion.reduced
    val loop = rememberInfiniteTransition(label = "shimmer")
    val x by loop.animateFloat(-1f, 2f, infiniteRepeatable(tween(if (reduced) 1 else 1500, easing = LinearEasing)), label = "x")
    drawWithContent {
        val w = size.width
        val p = if (reduced) 0.5f else x
        drawRect(Brush.linearGradient(listOf(base, hi, base), start = Offset(w * (p - 0.4f), 0f), end = Offset(w * (p + 0.4f), size.height)))
    }
}

/** One placeholder line / block. */
@Composable
fun SkeletonBlock(modifier: Modifier = Modifier, height: Dp = 12.dp, radius: Dp = 8.dp) {
    Box(modifier.height(height).clip(RoundedCornerShape(radius)).shimmer())
}

/** A card-shaped loading placeholder. Announced once to screen readers as "Loading". */
@Composable
fun SkeletonCard(modifier: Modifier = Modifier, lines: Int = 3, label: String = "Loading") {
    Column(modifier.fillMaxWidth().glass().padding(Spacing.lg).semantics { contentDescription = label },
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SkeletonBlock(Modifier.fillMaxWidth(0.35f), height = 10.dp)
        repeat(lines) { i -> SkeletonBlock(Modifier.fillMaxWidth(if (i == lines - 1) 0.55f else 0.92f - i * 0.08f), height = 13.dp) }
    }
}

/**
 * Friendly empty / error state: a softly glowing icon medallion, a title, one line of help and an optional action.
 */
@Composable
fun StatusView(
    icon: ImageVector,
    title: String,
    body: String?,
    modifier: Modifier = Modifier,
    accent: Color = Sushrut.colors.accent,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val c = Sushrut.colors
    Column(modifier.fillMaxWidth().padding(vertical = Spacing.xl, horizontal = Spacing.lg), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
        Box(Modifier.size(84.dp).accentGlow(accent, 1f, RoundedCornerShape(28.dp)).glass(RoundedCornerShape(28.dp), accent),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(34.dp))
        }
        Text(title, style = Sushrut.type.titleLarge, color = c.text, textAlign = TextAlign.Center)
        if (body != null) Text(body, style = Sushrut.type.bodyMedium, color = c.textMuted, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) SushrutButton(actionLabel, onAction, tone = ButtonTone.SECONDARY)
    }
}

@Composable
fun ErrorView(title: String, body: String?, modifier: Modifier = Modifier, retryLabel: String? = null, onRetry: (() -> Unit)? = null) =
    StatusView(Icons.Filled.ErrorOutline, title, body, modifier, Sushrut.colors.warn, retryLabel, onRetry)
