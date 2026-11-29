package ai.sushrut.app.ui.home

import ai.sushrut.ai.AiRouter
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.history.ConsultationRow
import ai.sushrut.app.ui.profile.MemberSwitcher
import ai.sushrut.clinical.CareStatus
import ai.sushrut.data.AiEngine
import ai.sushrut.data.CareRepository
import ai.sushrut.data.CheckinRepository
import ai.sushrut.data.Member
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.SELF
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Medication
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import ai.sushrut.data.AppSettings
import ai.sushrut.data.ConsultationListItem
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.Profile
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.VoiceOrb
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class HomeState(val settings: AppSettings = AppSettings(), val profile: Profile = Profile(),
                     val last: ConsultationListItem? = null, val pendingSuggestions: Int = 0, val firebaseReady: Boolean = false,
                     val members: List<Member> = emptyList(), val activeId: String = SELF,
                     val careDue: List<CareStatus> = emptyList(), val nextDose: Pair<String, LocalDateTime>? = null,
                     val checkedInToday: Boolean = true)

@HiltViewModel
class HomeViewModel @Inject constructor(settings: SettingsRepository, private val profiles: ProfileRepository, consultations: ConsultationRepository,
                                        ai: AiRouter, care: CareRepository, reminders: ReminderRepository, checkins: CheckinRepository) : ViewModel() {
    private val firebaseReady = ai.firebaseConfigured()
    private val base = combine(settings.settings, profiles.profile, consultations.all, profiles.suggestions) { s, p, all, sug ->
        HomeState(s, p, all.firstOrNull(), sug.size, firebaseReady)
    }
    private val people = combine(profiles.members, profiles.activeMemberId) { m, id -> m to id }
    private val today = combine(care.plan, reminders.reminders, checkins.checkins) { plan, rs, ch ->
        val now = LocalDateTime.now()
        val next = rs.mapNotNull { r -> r.nextDose(now)?.let { r.details.medicine to it } }.minByOrNull { it.second }
        Triple(plan.attention.filter { it.status != "soon" }, next, ch.any { it.day == LocalDate.now() })
    }
    val state = combine(base, people, today) { b, (m, id), (due, next, checked) ->
        b.copy(members = m, activeId = id, careDue = due, nextDose = next, checkedInToday = checked)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState())

    fun switchTo(id: String) = viewModelScope.launch { profiles.switchTo(id) }
}

@Composable
fun HomeScreen(
    onTalk: () -> Unit, onOpenConsultation: (String) -> Unit, onHistory: () -> Unit, onProfile: () -> Unit,
    onSettings: () -> Unit, onEmergency: () -> Unit, onMedicines: () -> Unit, onCare: () -> Unit, onHealth: () -> Unit, onScan: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val st by vm.state.collectAsStateWithLifecycle()
    val c = Sushrut.colors
    ScreenScaffold(title = null, onBack = null) {
        // Greet the account holder, even while a family member is selected
        val first = (st.members.firstOrNull { it.isSelf }?.profile ?: st.profile).name.trim().substringBefore(' ')
        Text(if (first.isNotEmpty()) stringResource(R.string.greeting_name, first) else stringResource(R.string.greeting),
            style = Sushrut.type.titleMedium, color = c.textMuted)
        MemberSwitcher(st.members, st.activeId, vm::switchTo)
        Text(stringResource(R.string.home_prompt), style = Sushrut.type.displayMedium, color = c.text, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(Spacing.sm))
        Box(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onTalk), contentAlignment = Alignment.Center) {
            VoiceOrb(OrbState.IDLE, amplitude = 0f, size = 200.dp, label = stringResource(R.string.talk_cta))
        }
        SushrutButton(stringResource(R.string.talk_cta), onTalk, Modifier.fillMaxWidth(), icon = Icons.Filled.Mic)
        Text(stringResource(R.string.talk_hint), style = Sushrut.type.bodyMedium, color = c.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Text(stringResource(when {
                !st.settings.cloudAiConsent -> R.string.engine_badge_off
                st.settings.engine == AiEngine.FIREBASE && !st.firebaseReady -> R.string.engine_badge_not_setup
                st.settings.engine == AiEngine.FIREBASE -> R.string.engine_badge_firebase
                else -> R.string.engine_badge_server
            }),
            style = Sushrut.type.labelSmall, color = c.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())

        if (st.pendingSuggestions > 0) {
            SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft, onClick = onProfile) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Icon(Icons.Filled.TaskAlt, contentDescription = null, tint = c.info)
                    Text(stringResource(R.string.suggestions_banner, st.pendingSuggestions), style = Sushrut.type.titleMedium, color = c.text)
                }
            }
        }
        if (st.careDue.isNotEmpty()) {
            SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft, onClick = onCare) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Icon(Icons.Filled.EventAvailable, contentDescription = null, tint = c.warn)
                    Text(stringResource(R.string.home_due, st.careDue.size, st.careDue.take(3).joinToString { it.item.title }),
                        style = Sushrut.type.titleMedium, color = c.text)
                }
            }
        }
        st.nextDose?.let { (name, at) ->
            val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(at)
            SushrutCard(Modifier.fillMaxWidth(), onClick = onMedicines) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Icon(Icons.Filled.Medication, contentDescription = null, tint = c.accent)
                    Text(stringResource(R.string.home_next_dose, name, time), style = Sushrut.type.titleMedium, color = c.text)
                }
            }
        }
        if (!st.checkedInToday) {
            SushrutCard(Modifier.fillMaxWidth(), onClick = onHealth) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Icon(Icons.Filled.Favorite, contentDescription = null, tint = c.accent)
                    Text(stringResource(R.string.home_checkin), style = Sushrut.type.titleMedium, color = c.text)
                }
            }
        }
        st.last?.let { last ->
            SectionLabel(stringResource(R.string.last_consultation))
            ConsultationRow(last) { onOpenConsultation(last.id) }
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            QuickTile(Icons.Filled.Medication, stringResource(R.string.nav_medicines), onMedicines, Modifier.weight(1f).fillMaxHeight())
            QuickTile(Icons.Filled.EventAvailable, stringResource(R.string.nav_care), onCare, Modifier.weight(1f).fillMaxHeight())
            QuickTile(Icons.Filled.Favorite, stringResource(R.string.nav_health), onHealth, Modifier.weight(1f).fillMaxHeight())
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            QuickTile(Icons.Filled.History, stringResource(R.string.nav_history), onHistory, Modifier.weight(1f).fillMaxHeight())
            QuickTile(Icons.Filled.Person, stringResource(R.string.nav_profile), onProfile, Modifier.weight(1f).fillMaxHeight())
            QuickTile(Icons.Filled.Settings, stringResource(R.string.nav_settings), onSettings, Modifier.weight(1f).fillMaxHeight())
        }
        SushrutButton(stringResource(R.string.nav_scan), onScan, Modifier.fillMaxWidth(), icon = Icons.Filled.DocumentScanner, tone = ButtonTone.SECONDARY)
        SushrutButton(stringResource(R.string.nav_emergency), onEmergency, Modifier.fillMaxWidth(), icon = Icons.Filled.LocalHospital, tone = ButtonTone.DANGER)
        Text(stringResource(R.string.disclaimer), style = Sushrut.type.labelMedium, color = c.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun QuickTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    SushrutCard(modifier, onClick = onClick) {
        Icon(icon, contentDescription = null, tint = Sushrut.colors.accent)
        Text(label, style = Sushrut.type.labelLarge, color = Sushrut.colors.text, maxLines = 2)
    }
}
