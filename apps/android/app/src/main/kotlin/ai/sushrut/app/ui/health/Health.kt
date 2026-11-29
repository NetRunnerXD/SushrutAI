package ai.sushrut.app.ui.health

import ai.sushrut.app.R
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.data.CareRepository
import ai.sushrut.data.Checkin
import ai.sushrut.data.CheckinDetails
import ai.sushrut.data.CheckinRepository
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.RecordRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.EventAvailable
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
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

/** One row of the timeline. [kind]: consult | checkin | care. */
data class TimelineEntry(val day: LocalDate, val at: Long, val kind: String, val title: String, val detail: String, val consultationId: String? = null)

/** Which tip to show for the Indian seasons (by month). */
fun seasonTip(month: Int): Int = when (month) {
    in 3..5 -> R.string.season_summer
    in 6..9 -> R.string.season_monsoon
    10, 11 -> R.string.season_post_monsoon
    else -> R.string.season_winter
}

/** Days in a row, ending today or yesterday, on which the person said they felt unwell (1–2). */
fun unwellStreak(checkins: List<Checkin>, today: LocalDate = LocalDate.now()): Int {
    val byDay = checkins.groupBy { it.day }.mapValues { (_, v) -> v.maxBy { it.at }.details.feeling }
    var d = if (byDay.containsKey(today)) today else today.minusDays(1)
    var n = 0
    while ((byDay[d] ?: 99) <= 2) { n++; d = d.minusDays(1) }
    return n
}

@HiltViewModel
class HealthViewModel @Inject constructor(
    private val checkins: CheckinRepository,
    consultations: ConsultationRepository,
    care: CareRepository,
    records: RecordRepository,
) : ViewModel() {
    val all = checkins.checkins.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val timeline = combine(consultations.all, checkins.checkins, care.plan, records.records) { cs, ch, plan, recs ->
        val zone = ZoneId.systemDefault()
        val consult = cs.map { c ->
            TimelineEntry(Instant.ofEpochMilli(c.startedAt).atZone(zone).toLocalDate(), c.startedAt, "consult",
                c.summary?.symptoms?.joinToString { it.label }.orEmpty(), c.summary?.doctor.orEmpty(), c.id)
        }
        val checks = ch.map { TimelineEntry(it.day, it.at, "checkin", "", readings(it.details)) }
        val done = (plan.child.orEmpty() + plan.pregnancy.orEmpty()).mapNotNull { s ->
            s.doneOn?.let { TimelineEntry(it, it.atStartOfDay(zone).toInstant().toEpochMilli(), "care", s.item.title, "") }
        }
        val docs = recs.map { r ->
            TimelineEntry(Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate(), r.at, "record",
                r.record.prescription?.medicines?.joinToString { it.name } ?: r.record.lab?.results?.joinToString(limit = 4) { it.test }.orEmpty(),
                r.record.prescription?.doctor ?: r.record.lab?.lab.orEmpty())
        }
        (consult + checks + done + docs).sortedByDescending { it.at }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun save(d: CheckinDetails) = viewModelScope.launch { checkins.add(d) }

    companion object {
        fun readings(d: CheckinDetails) = listOfNotNull(
            d.temperatureF?.let { "$it °F" },
            if (d.systolic != null && d.diastolic != null) "BP ${d.systolic}/${d.diastolic}" else null,
            d.sugarMgDl?.let { "Sugar $it" },
            d.weightKg?.let { "$it kg" },
            d.note.ifBlank { null },
        ).joinToString(" · ")
    }
}

private val FEELINGS = listOf(1 to R.string.feel_1, 2 to R.string.feel_2, 3 to R.string.feel_3, 4 to R.string.feel_4, 5 to R.string.feel_5)

@Composable
fun feelingLabel(f: Int) = stringResource(FEELINGS.firstOrNull { it.first == f }?.second ?: R.string.feel_3)

@Composable
fun HealthScreen(onBack: () -> Unit, onOpenConsultation: (String) -> Unit, onTalk: () -> Unit, onHistory: () -> Unit = {},
                 onCare: () -> Unit = {}, vm: HealthViewModel = hiltViewModel()) {
    val timeline by vm.timeline.collectAsStateWithLifecycle()
    val all by vm.all.collectAsStateWithLifecycle()
    val c = Sushrut.colors
    val fmt = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val today = LocalDate.now()
    ScreenScaffold(stringResource(R.string.health_title), onBack, kicker = stringResource(R.string.tab_health)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            ai.sushrut.app.ui.home.ActionTile(Icons.Filled.History, stringResource(R.string.quick_history), c.info, onHistory, Modifier.weight(1f), heroKey = "hero-history")
            ai.sushrut.app.ui.home.ActionTile(Icons.Filled.EventAvailable, stringResource(R.string.quick_care), c.warn, onCare, Modifier.weight(1f), heroKey = "hero-care")
        }
        SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
            Text(stringResource(R.string.season_title), style = Sushrut.type.titleMedium, color = c.text)
            Text(stringResource(seasonTip(today.monthValue)), style = Sushrut.type.bodyMedium, color = c.text)
        }

        val todays = all.filter { it.day == today }.maxByOrNull { it.at }
        if (todays != null) Text(stringResource(R.string.checkin_done_today, feelingLabel(todays.details.feeling)),
            style = Sushrut.type.titleMedium, color = c.text)
        CheckinCard(vm::save)

        val streak = unwellStreak(all, today)
        if (streak >= 2) SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) {
            Text(stringResource(R.string.checkin_bad_streak, streak), style = Sushrut.type.bodyLarge, color = c.text)
            SushrutButton(stringResource(R.string.talk_cta), onTalk, Modifier.fillMaxWidth())
        }

        SectionLabel(stringResource(R.string.timeline_title))
        val entries = timeline ?: return@ScreenScaffold
        if (entries.isEmpty()) Text(stringResource(R.string.timeline_empty), style = Sushrut.type.bodyLarge, color = c.textMuted)
        entries.groupBy { it.day }.forEach { (day, rows) ->
            Text(fmt.format(day), style = Sushrut.type.labelLarge, color = c.textMuted)
            rows.forEach { e ->
                SushrutCard(Modifier.fillMaxWidth(), onClick = e.consultationId?.let { id -> { onOpenConsultation(id) } }) {
                    val kind = when (e.kind) {
                        "consult" -> stringResource(R.string.timeline_consult)
                        "checkin" -> stringResource(R.string.timeline_checkin)
                        "record" -> stringResource(R.string.timeline_record)
                        else -> stringResource(R.string.timeline_care)
                    }
                    val title = if (e.kind == "checkin") all.firstOrNull { it.at == e.at }?.let { feelingLabel(it.details.feeling) } ?: kind
                        else e.title.ifBlank { kind }
                    Text(kind, style = Sushrut.type.labelMedium, color = c.accent)
                    Text(title, style = Sushrut.type.titleMedium, color = c.text)
                    if (e.detail.isNotBlank()) Text(e.detail, style = Sushrut.type.bodyMedium, color = c.textMuted)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckinCard(onSave: (CheckinDetails) -> Unit) {
    val c = Sushrut.colors
    var feeling by remember { mutableStateOf<Int?>(null) }
    var more by remember { mutableStateOf(false) }
    var temp by remember { mutableStateOf("") }
    var sys by remember { mutableStateOf("") }
    var dia by remember { mutableStateOf("") }
    var sugar by remember { mutableStateOf("") }
    var weight by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    fun num(s: String) = s.filter { it.isDigit() || it == '.' }.take(6)
    SushrutCard(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.checkin_title), style = Sushrut.type.titleMedium, color = c.text)
        Text(stringResource(R.string.checkin_feeling), style = Sushrut.type.bodyMedium, color = c.textMuted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            FEELINGS.forEach { (v, label) -> SushrutChip(stringResource(label), feeling == v, { feeling = v; saved = false }) }
        }
        if (more) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Field(temp, { temp = num(it) }, stringResource(R.string.checkin_temp), Modifier.weight(1f), keyboard = KeyboardType.Decimal)
                Field(weight, { weight = num(it) }, stringResource(R.string.checkin_weight), Modifier.weight(1f), keyboard = KeyboardType.Decimal)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Field(sys, { sys = it.filter(Char::isDigit).take(3) }, stringResource(R.string.checkin_bp_sys), Modifier.weight(1f), keyboard = KeyboardType.Number)
                Field(dia, { dia = it.filter(Char::isDigit).take(3) }, stringResource(R.string.checkin_bp_dia), Modifier.weight(1f), keyboard = KeyboardType.Number)
            }
            Field(sugar, { sugar = it.filter(Char::isDigit).take(3) }, stringResource(R.string.checkin_sugar), keyboard = KeyboardType.Number)
            Field(note, { note = it }, stringResource(R.string.checkin_note), singleLine = false)
        } else SushrutButton(stringResource(R.string.checkin_more), { more = true }, tone = ButtonTone.QUIET)
        SushrutButton(stringResource(if (saved) R.string.checkin_saved else R.string.save), {
            onSave(CheckinDetails(
                feeling = feeling ?: 3, note = note.trim(),
                temperatureF = temp.toDoubleOrNull()?.takeIf { it in 90.0..110.0 },
                systolic = sys.toIntOrNull()?.takeIf { it in 60..260 }, diastolic = dia.toIntOrNull()?.takeIf { it in 30..160 },
                sugarMgDl = sugar.toIntOrNull()?.takeIf { it in 20..700 }, weightKg = weight.toDoubleOrNull()?.takeIf { it in 1.0..300.0 },
            ))
            saved = true; more = false; temp = ""; sys = ""; dia = ""; sugar = ""; weight = ""; note = ""
        }, Modifier.fillMaxWidth(), enabled = feeling != null && !saved)
    }
}
