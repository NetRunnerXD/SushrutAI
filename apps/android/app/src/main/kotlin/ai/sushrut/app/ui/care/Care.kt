package ai.sushrut.app.ui.care

import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.clinical.CareStatus
import ai.sushrut.clinical.data.CareData
import ai.sushrut.data.CarePlan
import ai.sushrut.data.CareRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class CareViewModel @Inject constructor(private val repo: CareRepository) : ViewModel() {
    val plan = repo.plan.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun done(code: String) = viewModelScope.launch { repo.markDone(code) }
    fun undo(code: String) = viewModelScope.launch { repo.undo(code) }
}

@Composable
fun CareScreen(onBack: () -> Unit, onProfile: () -> Unit, vm: CareViewModel = hiltViewModel()) {
    val plan by vm.plan.collectAsStateWithLifecycle()
    val c = Sushrut.colors
    val uri = LocalUriHandler.current
    val fmt = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    ScreenScaffold(stringResource(R.string.care_title), onBack, heroKey = "hero-care") {
        Text(stringResource(R.string.care_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
        val p: CarePlan = plan ?: return@ScreenScaffold
        if (p.child == null && p.pregnancy == null) {
            SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
                Text(stringResource(if (p.hasDob) R.string.care_adult else R.string.care_need_dob), style = Sushrut.type.bodyLarge, color = c.text)
                SushrutButton(stringResource(R.string.care_open_profile), onProfile, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
            }
        }
        p.pregnancy?.let { items ->
            SectionLabel(stringResource(R.string.care_pregnancy))
            if (p.pregnancyWeeks != null && p.dueDate != null)
                Text(stringResource(R.string.care_weeks, p.pregnancyWeeks!!, fmt.format(p.dueDate)), style = Sushrut.type.titleMedium, color = c.text)
            items.forEach { CareRow(it, fmt, vm) }
            Source(CareData.ANC_SOURCE) { uri.openUri(CareData.ANC_URL) }
        }
        p.child?.let { items ->
            SectionLabel(stringResource(R.string.care_child))
            items.groupBy { it.item.group }.forEach { (group, rows) ->
                Text(group, style = Sushrut.type.titleMedium, color = c.text)
                rows.forEach { CareRow(it, fmt, vm) }
            }
            Source(CareData.NIS_SOURCE) { uri.openUri(CareData.NIS_URL) }
        }
    }
}

@Composable
private fun Source(name: String, open: () -> Unit) {
    SushrutButton(stringResource(R.string.care_source, name), open, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)
}

@Composable
private fun CareRow(s: CareStatus, fmt: DateTimeFormatter, vm: CareViewModel) {
    val c = Sushrut.colors
    val (label, fg, bg) = when (s.status) {
        "done" -> Triple(R.string.status_done, c.ok, c.okSoft)
        "overdue" -> Triple(R.string.status_overdue, c.danger, c.dangerSoft)
        "due" -> Triple(R.string.status_due, c.warn, c.warnSoft)
        "soon" -> Triple(R.string.status_soon, c.info, c.infoSoft)
        else -> Triple(R.string.status_upcoming, c.textMuted, c.surfaceSunken)
    }
    SushrutCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Column(Modifier.weight(1f)) {
                Text(s.item.title, style = Sushrut.type.titleMedium, color = c.text)
                Text(
                    if (s.doneOn != null) stringResource(R.string.care_done_on, fmt.format(s.doneOn))
                    else stringResource(R.string.care_window, fmt.format(s.dueFrom), fmt.format(s.dueBy)),
                    style = Sushrut.type.bodyMedium, color = c.textMuted)
            }
            Badge(stringResource(label), fg, bg)
        }
        if (s.item.note.isNotBlank()) Text(s.item.note, style = Sushrut.type.bodyMedium, color = c.textMuted)
        if (s.status == "done") SushrutButton(stringResource(R.string.undo), { vm.undo(s.item.code) }, tone = ButtonTone.QUIET)
        else if (s.status != "upcoming" || !s.dueFrom.isAfter(LocalDate.now().plusDays(60)))
            SushrutButton(stringResource(R.string.care_mark_done), { vm.done(s.item.code) }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
    }
}

@Composable
private fun Badge(text: String, fg: Color, bg: Color) {
    Text(text, style = Sushrut.type.labelLarge, color = fg,
        modifier = Modifier.background(bg, RoundedCornerShape(50)).padding(horizontal = Spacing.md, vertical = Spacing.xs))
}
