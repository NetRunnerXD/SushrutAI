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

enum class Tab(val icon: ImageVector, val label: Int) {
    TODAY(Icons.Outlined.Home, R.string.tab_today),
    HEALTH(Icons.Outlined.MonitorHeart, R.string.tab_health),
    MEDS(Icons.Outlined.Medication, R.string.tab_meds),
    ME(Icons.Outlined.Person, R.string.tab_me),
}

/** Height the floating bar takes from the bottom of the screen (content pads by this on tab screens). */
val BottomBarSpace = 104.dp

/**
 * Floating glass tab bar. The centre is the assistant itself — a small living orb that opens the consultation.
 * The selected tab lights up with a spring (colour, a glowing underline that stretches in) and a haptic tick.
 */
@Composable
fun BottomBar(current: Tab?, onTab: (Tab) -> Unit, onAsk: () -> Unit, modifier: Modifier = Modifier) {
    val askLabel = stringResource(R.string.talk_cta)
    Box(modifier.fillMaxWidth().padding(horizontal = Spacing.md).padding(bottom = Spacing.md), contentAlignment = Alignment.BottomCenter) {
        Row(Modifier.fillMaxWidth().height(72.dp).glass(RoundedCornerShape(28.dp)).padding(horizontal = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceAround) {
            TabItem(Tab.TODAY, current, onTab)
            TabItem(Tab.HEALTH, current, onTab)
            Box(Modifier.width(72.dp))
            TabItem(Tab.MEDS, current, onTab)
            TabItem(Tab.ME, current, onTab)
        }
        // The orb button rises above the bar
        Box(Modifier.offset(y = (-30).dp).size(68.dp).pressable(pressedScale = 0.88f, haptic = Haptic.CONFIRM, onClick = onAsk)
            .semantics { contentDescription = askLabel }, contentAlignment = Alignment.Center) {
            VoiceOrb(OrbState.IDLE, 0f, size = 96.dp, label = askLabel)
        }
    }
}

@Composable
private fun TabItem(tab: Tab, current: Tab?, onTab: (Tab) -> Unit) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val on = tab == current
    val col by animateColorAsState(if (on) c.text else c.textMuted, m.stateSpring(), label = "tabCol")
    val bar by animateFloatAsState(if (on) 1f else 0f, m.stateSpring(), label = "tabBar")
    val label = stringResource(tab.label)
    Column(Modifier.width(64.dp).pressable(role = Role.Tab) { onTab(tab) }.semantics { selected = on }.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(tab.icon, contentDescription = null, tint = col, modifier = Modifier.size(24.dp)
            .then(if (on) Modifier.accentGlow(c.accent, 0.6f * bar, CircleShape) else Modifier))
        Text(label, style = Sushrut.type.labelSmall.copy(letterSpacing = Sushrut.type.labelMedium.letterSpacing), color = col, maxLines = 1)
        Box(Modifier.width(18.dp).height(3.dp).graphicsLayer { scaleX = 0.2f + 0.8f * bar; alpha = bar }
            .background(c.accent, RoundedCornerShape(2.dp)))
    }
}
