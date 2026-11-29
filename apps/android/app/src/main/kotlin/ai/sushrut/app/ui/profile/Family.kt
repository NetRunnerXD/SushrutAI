package ai.sushrut.app.ui.profile

import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ChoiceChips
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.onboarding.SexChoice
import ai.sushrut.data.Member
import ai.sushrut.data.Profile
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.SushrutChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import java.time.LocalDate

val RELATIONS = listOf("spouse", "child", "parent", "grandparent", "sibling", "other")

@Composable
fun relationLabel(r: String): String = stringResource(when (r) {
    "self" -> R.string.relation_self; "spouse" -> R.string.relation_spouse; "child" -> R.string.relation_child
    "parent" -> R.string.relation_parent; "grandparent" -> R.string.relation_grandparent; "sibling" -> R.string.relation_sibling
    else -> R.string.relation_other
})

/** Name if given, otherwise the relation ("Me", "Child"). */
@Composable
fun memberLabel(m: Member): String = m.profile.name.trim().ifEmpty { relationLabel(m.relation) }

/** A date typed as YYYY-MM-DD, not in the future; null when blank or invalid. */
fun parsePastDate(s: String, today: LocalDate = LocalDate.now()): LocalDate? =
    runCatching { LocalDate.parse(s.trim()) }.getOrNull()?.takeIf { !it.isAfter(today) && it.year >= 1900 }

/** Chips to pick whose health the app is showing. Hidden when there's only one person. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemberSwitcher(members: List<Member>, activeId: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    if (members.size < 2) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        members.forEach { m -> SushrutChip(memberLabel(m), m.id == activeId, { onSelect(m.id) }) }
    }
}

/** Inline form (not a dialog — dialogs drop the in-app language override). */
@Composable
fun AddMemberCard(onAdd: (String, Profile) -> Unit, onCancel: () -> Unit) {
    val c = Sushrut.colors
    var name by remember { mutableStateOf("") }
    var relation by remember { mutableStateOf("child") }
    var dob by remember { mutableStateOf("") }
    var sex by remember { mutableStateOf<String?>(null) }
    val dobOk = dob.isBlank() || parsePastDate(dob) != null
    SushrutCard(Modifier.fillMaxWidth(), tint = c.accentSoft) {
        Text(stringResource(R.string.family_add_title), style = Sushrut.type.titleMedium, color = c.text)
        Field(name, { name = it }, stringResource(R.string.name))
        Text(stringResource(R.string.family_relation), style = Sushrut.type.labelLarge, color = c.text)
        ChoiceChips(RELATIONS.map { it to relationLabel(it) }, relation, { relation = it })
        Field(dob, { dob = it.filter { ch -> ch.isDigit() || ch == '-' }.take(10) }, stringResource(R.string.dob),
            keyboard = KeyboardType.Number, placeholder = stringResource(R.string.date_hint))
        if (!dobOk) Text(stringResource(R.string.date_invalid), style = Sushrut.type.bodyMedium, color = c.danger)
        Text(stringResource(R.string.sex), style = Sushrut.type.labelLarge, color = c.text)
        SexChoice(sex) { sex = it }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SushrutButton(stringResource(R.string.add), {
                onAdd(relation, Profile(name = name.trim(), sex = sex, dob = parsePastDate(dob)?.toString()))
            }, Modifier.weight(1f), enabled = dobOk && (name.isNotBlank() || dob.isNotBlank()))
            SushrutButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
        }
    }
}
