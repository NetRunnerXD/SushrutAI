package ai.sushrut.app.ui.profile

import ai.sushrut.app.R
import ai.sushrut.app.documents.Documents
import ai.sushrut.app.documents.shareFile
import ai.sushrut.app.ui.common.ChoiceChips
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.common.SwitchRow
import ai.sushrut.app.ui.onboarding.SexChoice
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.EmergencyContact
import ai.sushrut.data.Member
import ai.sushrut.data.PendingSuggestion
import ai.sushrut.data.Profile
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SELF
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

val BLOOD_GROUPS = listOf("A+", "A-", "B+", "B-", "AB+", "AB-", "O+", "O-")

@HiltViewModel
class ProfileViewModel @Inject constructor(private val repo: ProfileRepository, private val consultations: ConsultationRepository) : ViewModel() {
    val profile = repo.profile.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val members = repo.members.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val active = repo.active.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val suggestions = repo.suggestions.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val saved = MutableStateFlow(false)

    fun save(p: Profile) = viewModelScope.launch { repo.save(p); saved.value = true }
    fun accept(s: PendingSuggestion) = viewModelScope.launch { repo.accept(s) }
    fun dismiss(s: PendingSuggestion) = viewModelScope.launch { repo.dismiss(s) }
    fun switchTo(id: String) = viewModelScope.launch { repo.switchTo(id) }
    fun add(relation: String, p: Profile) = viewModelScope.launch { repo.addMember(relation, p) }
    fun remove(id: String) = viewModelScope.launch { repo.removeMember(id) }

    /** Health card for the selected person, built with the screen's (localised) context. */
    fun healthCard(ctx: Context, title: String) = viewModelScope.launch {
        val f = Documents.healthCard(ctx, repo.current(), consultations.all.first())
        shareFile(ctx, f, "application/pdf", title)
    }
}

private fun digitsAndDashes(s: String) = s.filter { it.isDigit() || it == '-' }.take(10)

@Composable
fun ProfileScreen(onBack: () -> Unit, onSettings: () -> Unit = {}, vm: ProfileViewModel = hiltViewModel()) {
    val loaded by vm.profile.collectAsStateWithLifecycle()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val members by vm.members.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    val base = loaded ?: return
    val ctx = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf<Member?>(null) }
    // Local edit buffer; re-seeded when the stored profile changes (accepted suggestion, other person selected)
    var p by remember(base) { mutableStateOf(base) }
    var age by remember(base) { mutableStateOf(base.ageYears?.toString() ?: "") }
    var dob by remember(base) { mutableStateOf(base.dob ?: "") }
    var lmp by remember(base) { mutableStateOf(base.lmp ?: "") }
    var pregnant by remember(base) { mutableStateOf(base.lmp != null) }
    // "Saved" shows until something is edited again (the buffer is re-seeded from storage after a save)
    val dirty = p != base || age != (base.ageYears?.toString() ?: "") || dob != (base.dob ?: "") || lmp != (base.lmp ?: "") ||
        pregnant != (base.lmp != null)
    LaunchedEffect(dirty) { if (dirty) vm.saved.value = false }
    val dobOk = dob.isBlank() || parsePastDate(dob) != null
    // A pregnancy is at most ~44 weeks along
    val lmpOk = !pregnant || lmp.isBlank() || parsePastDate(lmp)?.isAfter(LocalDate.now().minusDays(310)) == true
    val shareTitle = stringResource(R.string.share_with)
    val c = Sushrut.colors

    val settingsLabel = stringResource(R.string.nav_settings)
    ScreenScaffold(stringResource(R.string.profile_title), onBack, kicker = stringResource(R.string.tab_me), actions = {
        ai.sushrut.designsystem.GlassIconButton(onSettings, Modifier.semantics { contentDescription = settingsLabel }) {
            Icon(Icons.Filled.Settings, contentDescription = null, tint = c.text)
        }
    }) {
        Text(stringResource(R.string.profile_body), style = Sushrut.type.bodyMedium, color = c.textMuted)

        SectionLabel(stringResource(R.string.family_title))
        Text(stringResource(R.string.family_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
        MemberSwitcher(members, active?.id ?: SELF, vm::switchTo)
        if (adding) AddMemberCard({ r, np -> vm.add(r, np); adding = false }, { adding = false })
        else SushrutButton(stringResource(R.string.family_add), { adding = true }, Modifier.fillMaxWidth(),
            icon = Icons.Filled.PersonAdd, tone = ButtonTone.SECONDARY)

        if (suggestions.isNotEmpty()) {
            SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
                Text(stringResource(R.string.profile_suggestions), style = Sushrut.type.titleMedium, color = c.text)
                suggestions.forEach { s ->
                    Text(suggestionLabel(s), style = Sushrut.type.bodyLarge, color = c.text)
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SushrutButton(stringResource(R.string.confirm), { vm.accept(s) }, Modifier.weight(1f))
                        SushrutButton(stringResource(R.string.dismiss), { vm.dismiss(s) }, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
                    }
                }
            }
        }

        SectionLabel(active?.let { relationLabel(it.relation) } ?: "")
        Field(p.name, { p = p.copy(name = it) }, stringResource(R.string.name))
        Field(dob, { dob = digitsAndDashes(it) }, stringResource(R.string.dob), keyboard = KeyboardType.Number,
            placeholder = stringResource(R.string.date_hint))
        if (!dobOk) Text(stringResource(R.string.date_invalid), style = Sushrut.type.bodyMedium, color = c.danger)
        if (dob.isBlank()) Field(age, { age = it.filter(Char::isDigit).take(3) }, stringResource(R.string.age), keyboard = KeyboardType.Number)
        Text(stringResource(R.string.sex), style = Sushrut.type.titleMedium, color = c.text)
        SexChoice(p.sex) { p = p.copy(sex = it) }
        val ageNow = parsePastDate(dob)?.let { java.time.Period.between(it, LocalDate.now()).years } ?: age.toIntOrNull()
        if (p.sex == "female" && (ageNow == null || ageNow >= 12)) {
            SwitchRow(stringResource(R.string.pregnant), null, pregnant) { pregnant = it }
            if (pregnant) {
                Field(lmp, { lmp = digitsAndDashes(it) }, stringResource(R.string.lmp), keyboard = KeyboardType.Number,
                    placeholder = stringResource(R.string.date_hint))
                if (!lmpOk) Text(stringResource(R.string.date_invalid), style = Sushrut.type.bodyMedium, color = c.danger)
            }
        }
        Text(stringResource(R.string.blood_group), style = Sushrut.type.titleMedium, color = c.text)
        ChoiceChips(BLOOD_GROUPS.map { it to it } + ("" to stringResource(R.string.blood_unknown)), p.bloodGroup ?: "",
            { p = p.copy(bloodGroup = it.ifEmpty { null }) })

        ListEditor(stringResource(R.string.profile_conditions), p.conditions) { p = p.copy(conditions = it) }
        ListEditor(stringResource(R.string.profile_allergies), p.allergies) { p = p.copy(allergies = it) }
        ListEditor(stringResource(R.string.profile_medications), p.medications) { p = p.copy(medications = it) }

        SectionLabel(stringResource(R.string.profile_emergency_contact))
        Field(p.emergencyContact.name, { p = p.copy(emergencyContact = p.emergencyContact.copy(name = it)) }, stringResource(R.string.profile_contact_name))
        Field(p.emergencyContact.phone, { v -> p = p.copy(emergencyContact = EmergencyContact(p.emergencyContact.name, v.filter { it.isDigit() || it == '+' || it == ' ' })) },
            stringResource(R.string.profile_contact_phone), keyboard = KeyboardType.Phone)

        SushrutButton(stringResource(if (saved && !dirty) R.string.saved else R.string.save), {
            vm.save(p.copy(ageYears = age.toIntOrNull()?.takeIf { it in 1..120 }, dob = parsePastDate(dob)?.toString(),
                lmp = if (pregnant && p.sex == "female") parsePastDate(lmp)?.toString() else null))
        }, Modifier.fillMaxWidth(), enabled = dobOk && lmpOk)
        SushrutButton(stringResource(R.string.health_card), { vm.healthCard(ctx, shareTitle) }, Modifier.fillMaxWidth(),
            icon = Icons.AutoMirrored.Filled.Send, tone = ButtonTone.SECONDARY)

        active?.takeIf { !it.isSelf }?.let { m ->
            SushrutButton(stringResource(R.string.family_remove, memberLabel(m)), { confirmRemove = m }, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)
        }
    }
    confirmRemove?.let { m ->
        ConfirmDialog(stringResource(R.string.family_remove_title, memberLabel(m)), stringResource(R.string.family_remove_body),
            stringResource(R.string.delete), { vm.remove(m.id); confirmRemove = null }, { confirmRemove = null })
    }
}

@Composable
private fun suggestionLabel(s: PendingSuggestion): String = when (s.kind) {
    "age" -> stringResource(R.string.profile_suggestion_age, s.value)
    "sex" -> stringResource(R.string.profile_suggestion_sex, when (s.value) {
        "female" -> stringResource(R.string.sex_female); "male" -> stringResource(R.string.sex_male); else -> stringResource(R.string.sex_other) })
    "condition" -> stringResource(R.string.profile_suggestion_condition, s.value)
    "medication" -> stringResource(R.string.profile_suggestion_medication, s.value)
    else -> stringResource(R.string.profile_suggestion_allergy, s.value)
}

/** Chips with tap-to-remove (and one-step undo) plus an add field. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListEditor(title: String, items: List<String>, onChange: (List<String>) -> Unit) {
    val c = Sushrut.colors
    var draft by remember { mutableStateOf("") }
    var lastRemoved by remember { mutableStateOf<String?>(null) }
    SectionLabel(title)
    if (items.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            items.forEach { item ->
                val remove = stringResource(R.string.remove, item)
                Row(
                    Modifier.clip(CircleShape).background(c.accentSoft).clickable(role = Role.Button) { onChange(items - item); lastRemoved = item }
                        .semantics { contentDescription = remove }.padding(horizontal = Spacing.md, vertical = Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(item, style = Sushrut.type.labelLarge, color = c.text)
                    Spacer(Modifier.width(Spacing.xs))
                    Icon(Icons.Filled.Close, contentDescription = null, tint = c.textMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
    lastRemoved?.let { r ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(stringResource(R.string.removed_item, r), style = Sushrut.type.bodyMedium, color = c.textMuted, modifier = Modifier.weight(1f))
            SushrutButton(stringResource(R.string.undo), { if (r !in items) onChange(items + r); lastRemoved = null }, tone = ButtonTone.QUIET)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Field(draft, { draft = it }, stringResource(R.string.profile_add_hint), Modifier.weight(1f))
        SushrutButton(stringResource(R.string.add), {
            val v = draft.trim()
            if (v.isNotEmpty() && items.none { it.equals(v, true) }) onChange(items + v)
            draft = ""
        }, tone = ButtonTone.SECONDARY, enabled = draft.isNotBlank())
    }
}
