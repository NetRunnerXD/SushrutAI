package ai.sushrut.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

enum class ButtonTone { PRIMARY, SECONDARY, DANGER, QUIET }

/** Large, labelled button with spring press feedback and a light haptic tick. */
@Composable
fun SushrutButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: ButtonTone = ButtonTone.PRIMARY,
    enabled: Boolean = true,
) {
    val c = Sushrut.colors
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, Sushrut.motion.pressSpring(), label = "press")
    val (bg, fg, border) = when (tone) {
        ButtonTone.PRIMARY -> Triple(c.accent, c.onAccent, null)
        // Dark theme danger is a light red, so its label must be dark to keep contrast (WCAG AA)
        ButtonTone.DANGER -> Triple(c.danger, if (c.isDark) Color(0xFF2A0705) else Color.White, null)
        ButtonTone.SECONDARY -> Triple(c.surface, c.text, BorderStroke(1.5.dp, c.outline))
        ButtonTone.QUIET -> Triple(Color.Transparent, c.accent, null)
    }
    Surface(
        modifier = modifier
            .scale(scale)
            .defaultMinSize(minHeight = Spacing.touch)
            .clip(RoundedCornerShape(Radius.lg))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        color = if (enabled) bg else c.surfaceSunken,
        contentColor = if (enabled) fg else c.textMuted,
        shape = RoundedCornerShape(Radius.lg),
        border = border,
    ) {
        Row(
            Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(Spacing.sm))
            }
            Text(text, style = Sushrut.type.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

/** Standard content card: soft surface, hairline outline, generous padding. */
@Composable
fun SushrutCard(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Sushrut.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.985f else 1f, Sushrut.motion.pressSpring(), label = "cardPress")
    Column(
        modifier
            .scale(scale)
            .clip(RoundedCornerShape(Radius.xl))
            .background(tint ?: c.surface)
            .border(1.dp, c.outline.copy(alpha = 0.7f), RoundedCornerShape(Radius.xl))
            .then(if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick) else Modifier)
            .padding(Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        content = content,
    )
}

/** Selectable pill used for quick replies, languages and filters. */
@Composable
fun SushrutChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    Box(
        modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(CircleShape)
            .background(if (selected) c.accent else c.surface)
            .border(1.dp, if (selected) c.accent else c.outline, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Sushrut.type.labelMedium, color = if (selected) c.onAccent else c.text)
    }
}

/** Small uppercase label above a section. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier = modifier.fillMaxWidth(), style = Sushrut.type.labelSmall, color = Sushrut.colors.textMuted)
}
