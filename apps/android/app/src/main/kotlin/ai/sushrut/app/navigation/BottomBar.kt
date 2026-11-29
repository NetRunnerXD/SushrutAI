package ai.sushrut.app.navigation

import ai.sushrut.app.R
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.VoiceOrb
import ai.sushrut.designsystem.accentGlow
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Medication
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Person
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow

enum class Tab(val icon: ImageVector, val filled: ImageVector, val label: Int) {
    TODAY(Icons.Outlined.Home, Icons.Filled.Home, R.string.tab_today),
    HEALTH(Icons.Outlined.MonitorHeart, Icons.Filled.MonitorHeart, R.string.tab_health),
    MEDS(Icons.Outlined.Medication, Icons.Filled.Medication, R.string.tab_meds),
    ME(Icons.Outlined.Person, Icons.Filled.Person, R.string.tab_me),
}

/** Bar height, its gap above the system navigation, and the room tab content leaves for it (plus a little air). */
val BottomBarHeight = 64.dp
val BottomBarGap = 10.dp
val BottomBarSpace = BottomBarHeight + BottomBarGap + 28.dp

/**
 * The tab bar: an opaque frosted pill (content never shows through it illegibly) with a soft scrim rising behind it.
 * The selected tab is a sage pill that slides between tabs with a spring and opens to show its label; its icon fills
 * with a small bounce, and a haptic ticks. The centre is the assistant: the living orb in a raised cream disc, set
 * into the bar rather than floating over the neighbouring tabs.
 */
@Composable
fun BottomBar(current: Tab?, onTab: (Tab) -> Unit, onAsk: () -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    val askLabel = stringResource(R.string.talk_cta)
    val slots = listOf(Tab.TODAY, Tab.HEALTH, null, Tab.MEDS, Tab.ME)
    val sel = slots.indexOf(current).coerceAtLeast(0)
    val pos by animateFloatAsState(sel.toFloat(), spring(dampingRatio = 0.72f, stiffness = 420f), label = "tabPos")
    Box(modifier.fillMaxWidth()) {
        // Scrim: the page fades into the bar's area so text never collides with the pill
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, c.background.copy(alpha = 0.92f), c.background))))
        BoxWithConstraints(Modifier.fillMaxWidth().widthIn(max = 520.dp).align(Alignment.BottomCenter).padding(horizontal = Spacing.lg)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(top = 18.dp, bottom = BottomBarGap)) {
            val slotW = maxWidth / 5
            Box(Modifier.fillMaxWidth().height(BottomBarHeight)
                .shadow(18.dp, CircleShape, ambientColor = c.shadow.copy(alpha = 0.14f), spotColor = c.shadow.copy(alpha = 0.22f))
                .clip(CircleShape).background(c.surface)
                .border(1.dp, Brush.verticalGradient(listOf(if (c.isDark) c.outline else Color.White, c.outline.copy(alpha = 0.6f))), CircleShape)) {
                // Sliding selection pill (drawn, moved in the draw phase)
                Box(Modifier.width(slotW).fillMaxHeight().padding(6.dp)
                    .graphicsLayer { translationX = pos * slotW.toPx() }
                    .clip(CircleShape).background(c.accentSoft))
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    slots.forEach { t ->
                        if (t == null) Box(Modifier.width(slotW))
                        else TabItem(t, t == current, Modifier.width(slotW)) { onTab(t) }
                    }
                }
            }
            // The orb, raised in a cream disc in the centre slot
            Box(Modifier.align(Alignment.TopCenter).offset(y = (-14).dp).size(62.dp)
                .shadow(14.dp, CircleShape, ambientColor = c.accent.copy(alpha = 0.25f), spotColor = c.accent.copy(alpha = 0.35f))
                .clip(CircleShape).background(c.surface).border(3.dp, c.background, CircleShape)
                .pressable(pressedScale = 0.88f, haptic = Haptic.CONFIRM, onClick = onAsk)
                .semantics { contentDescription = askLabel }, contentAlignment = Alignment.Center) {
                VoiceOrb(OrbState.IDLE, 0f, Modifier.wrapContentSize(unbounded = true), size = 84.dp, label = askLabel)
            }
        }
    }
}

@Composable
private fun TabItem(tab: Tab, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val col by animateColorAsState(if (on) c.accent else c.textMuted, m.stateSpring(), label = "tabCol")
    val pop by animateFloatAsState(if (on) 1f else 0f, spring(dampingRatio = 0.45f, stiffness = 520f), label = "tabPop")
    val label = stringResource(tab.label)
    Column(modifier.fillMaxHeight().pressable(role = Role.Tab, pressedScale = 0.9f, haptic = Haptic.TAP, onClick = onClick)
        .semantics { selected = on },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(if (on) tab.filled else tab.icon, contentDescription = null, tint = col,
            modifier = Modifier.size(24.dp).graphicsLayer { val sc = 1f + 0.12f * pop; scaleX = sc; scaleY = sc; translationY = -2f * pop })
        Text(label, style = Sushrut.type.labelSmall.copy(fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold), color = col,
            maxLines = 1, overflow = TextOverflow.Clip)
    }
}
