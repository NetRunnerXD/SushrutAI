package ai.sushrut.app.ui

import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.data.ProfileRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.SushrutChip
import ai.sushrut.designsystem.VoiceOrb
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class EmergencyViewModel @Inject constructor(profiles: ProfileRepository) : ViewModel() {
    val profile = profiles.profile.stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/** Opens the phone dialer with the number — never auto-calls. Works fully offline. */
@Composable
fun EmergencyScreen(onBack: () -> Unit, vm: EmergencyViewModel = hiltViewModel()) {
    val ctx = LocalContext.current
    val profile by vm.profile.collectAsStateWithLifecycle()
    fun dial(n: String) = ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n")))
    ScreenScaffold(stringResource(R.string.emergency_title), onBack, heroKey = "hero-sos") {
        SushrutCard(tint = Sushrut.colors.dangerSoft) {
            Text(stringResource(R.string.emergency_body), style = Sushrut.type.bodyLarge, color = Sushrut.colors.text)
        }
        ai.sushrut.app.ui.nearby.NearestCall()
        SushrutButton(stringResource(R.string.call_ambulance), { dial("108") }, Modifier.fillMaxWidth(), Icons.Filled.Call, ButtonTone.DANGER)
        SushrutButton(stringResource(R.string.call_emergency), { dial("112") }, Modifier.fillMaxWidth(), Icons.Filled.Call, ButtonTone.DANGER)
        SushrutButton(stringResource(R.string.call_mental_health), { dial("14416") }, Modifier.fillMaxWidth(), Icons.Filled.Call, ButtonTone.SECONDARY)
        profile?.emergencyContact?.takeIf { it.phone.isNotBlank() }?.let { ec ->
            SushrutButton(stringResource(R.string.emergency_contact_call, ec.name.ifBlank { ec.phone }), { dial(ec.phone.filter { it.isDigit() || it == '+' }) },
                Modifier.fillMaxWidth(), Icons.Filled.Person, ButtonTone.SECONDARY)
        }
        ai.sushrut.app.ui.nearby.NearbyHospitals()
        SectionLabel(stringResource(R.string.first_aid_title))
        listOf(R.string.first_aid_1, R.string.first_aid_2, R.string.first_aid_3, R.string.first_aid_4, R.string.first_aid_5).forEach {
            SushrutCard(Modifier.fillMaxWidth()) { Text(stringResource(it), style = Sushrut.type.bodyLarge, color = Sushrut.colors.text) }
        }
    }
}

/** Living reference for the design system: colours, type, buttons, chips, cards and orb states. */
@Composable
fun DesignGalleryScreen(onBack: () -> Unit) {
    val c = Sushrut.colors
    var orb by remember { mutableStateOf(OrbState.IDLE) }
    var level by remember { mutableStateOf(0.4f) }
    ScreenScaffold(stringResource(R.string.nav_design), onBack) {
        SectionLabel("Voice orb")
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { VoiceOrb(orb, level, size = 160.dp) }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OrbState.entries.take(4).forEach { s -> SushrutChip(s.name.lowercase(), orb == s, { orb = s }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(0.1f, 0.4f, 0.8f).forEach { l -> SushrutChip("level ${(l * 10).toInt()}", level == l, { level = l }) }
        }
        SectionLabel("Type")
        Text("Display", style = Sushrut.type.displayMedium, color = c.text)
        Text("Headline", style = Sushrut.type.headlineMedium, color = c.text)
        Text("Body text for reading answers comfortably.", style = Sushrut.type.bodyLarge, color = c.text)
        Text("আপনার উপসর্গ সম্পর্কে বলুন", style = Sushrut.type.bodyLarge, color = c.text)
        SectionLabel("Buttons")
        SushrutButton("Primary", {}, Modifier.fillMaxWidth())
        SushrutButton("Secondary", {}, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
        SushrutButton("Danger", {}, Modifier.fillMaxWidth(), tone = ButtonTone.DANGER)
        SectionLabel("Tones")
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(c.accentSoft to "accent", c.okSoft to "ok", c.warnSoft to "warn", c.dangerSoft to "danger", c.infoSoft to "info")
                .forEach { (bg, name) -> SushrutCard(Modifier.weight(1f), tint = bg) { Text(name, style = Sushrut.type.labelSmall, color = c.text) } }
        }
    }
}
