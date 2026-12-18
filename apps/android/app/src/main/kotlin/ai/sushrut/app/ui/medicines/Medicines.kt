package ai.sushrut.app.ui.medicines

import ai.sushrut.app.R
import ai.sushrut.app.reminders.ReminderScheduler
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.common.SwitchRow
import ai.sushrut.app.ui.scan.slotLabel
import ai.sushrut.data.DoseLog
import ai.sushrut.data.Dosing
import ai.sushrut.data.Reminder
import ai.sushrut.data.ReminderDetails
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.SettingsRepository
import ai.sushrut.data.Times
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.SushrutChip
import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class MedicinesViewModel @Inject constructor(
    private val repo: ReminderRepository,
    private val scheduler: ReminderScheduler,
    settings: SettingsRepository,
) : ViewModel() {
    val reminders = repo.reminders.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val log = repo.recentLog.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val notificationsOn = settings.settings.map { it.notifications }.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    fun add(d: ReminderDetails, times: List<LocalTime>, days: Int?) = viewModelScope.launch {
        val id = repo.add(d, times, days)
        repo.get(id)?.let(scheduler::schedule)
    }

    fun setActive(r: Reminder, on: Boolean) = viewModelScope.launch {
        repo.setActive(r.id, on)
        if (on) repo.get(r.id)?.let(scheduler::schedule) else scheduler.cancel(r.id)
    }

    fun delete(r: Reminder) = viewModelScope.launch { scheduler.cancel(r.id); repo.delete(r.id) }
    fun record(r: Reminder, at: Long, status: String) = viewModelScope.launch { repo.record(r.id, at, status) }
}

private val PRESETS = listOf(LocalTime.of(8, 0) to R.string.med_morning, LocalTime.of(14, 0) to R.string.med_afternoon,
    LocalTime.of(20, 0) to R.string.med_evening, LocalTime.of(22, 0) to R.string.med_bedtime)

@Composable
fun MedicinesScreen(onBack: () -> Unit, onPrices: (String?) -> Unit = {}, vm: MedicinesViewModel = hiltViewModel()) {
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val notificationsOn by vm.notificationsOn.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val c = Sushrut.colors
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Reminder?>(null) }
    var allowed by remember { mutableStateOf(NotificationManagerCompat.from(ctx).areNotificationsEnabled()) }
    fun exactAllowed() = Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    var exact by remember { mutableStateOf(exactAllowed()) }
    // Both can change in system settings while the app is in the background
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = NotificationManagerCompat.from(ctx).areNotificationsEnabled(); exact = exactAllowed()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    fun askPermission() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    ScreenScaffold(stringResource(R.string.med_title), onBack, kicker = stringResource(R.string.tab_meds)) {
        Text(stringResource(R.string.med_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
        if (!notificationsOn) Banner(stringResource(R.string.med_settings_off))
        else if (!allowed && !reminders.isNullOrEmpty()) {
            Banner(stringResource(R.string.med_notify_off))
            SushrutButton(stringResource(R.string.med_notify_allow), ::askPermission, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
        } else if (!exact && !reminders.isNullOrEmpty() && Build.VERSION.SDK_INT >= 31) {
            Banner(stringResource(R.string.med_exact_off))
            SushrutButton(stringResource(R.string.med_exact_allow), {
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")))
            }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
        }

        // Courses ending within 3 days: a nudge to refill if the doctor wants it continued (the website's refills)
        reminders.orEmpty().filter { it.active && it.endDay != null }.forEach { r ->
            val left = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), r.endDay).toInt()
            if (left in 0..3) SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
                Text(stringResource(R.string.refill_title), style = Sushrut.type.titleMedium, color = c.text)
                Text(if (left == 0) stringResource(R.string.refill_today, r.details.medicine) else stringResource(R.string.refill_body, r.details.medicine, left),
                    style = Sushrut.type.bodyMedium, color = c.text)
                SushrutButton(stringResource(R.string.cat_open), { onPrices(r.details.medicine) }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
            }
        }
        SushrutButton(stringResource(R.string.cat_title), { onPrices(null) }, Modifier.fillMaxWidth(), tone = ButtonTone.QUIET)

        if (adding) AddReminderCard({ d, t, days -> vm.add(d, t, days); adding = false; askPermission() }, { adding = false })
        else SushrutButton(stringResource(R.string.med_add), { adding = true }, Modifier.fillMaxWidth(), icon = Icons.Filled.Add)

        val list = reminders ?: return@ScreenScaffold
        if (list.isEmpty() && !adding) Text(stringResource(R.string.med_empty), style = Sushrut.type.bodyLarge, color = c.textMuted)
        list.forEach { r -> ReminderCard(r, log.filter { it.reminderId == r.id }, vm, onDelete = { deleting = r }, onPrices = { onPrices(r.details.medicine) }) }
    }
    deleting?.let { r ->
        ConfirmDialog(stringResource(R.string.med_delete_title), stringResource(R.string.med_delete_body), stringResource(R.string.delete),
            { vm.delete(r); deleting = null }, { deleting = null })
    }
}

@Composable
private fun Banner(text: String) {
    SushrutCard(Modifier.fillMaxWidth(), tint = Sushrut.colors.warnSoft) {
        Text(text, style = Sushrut.type.bodyMedium, color = Sushrut.colors.text)
    }
}

@Composable
private fun ReminderCard(r: Reminder, log: List<DoseLog>, vm: MedicinesViewModel, onDelete: () -> Unit, onPrices: () -> Unit) {
    val c = Sushrut.colors
    val timeFmt = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
    val now = LocalDateTime.now()
    SushrutCard(Modifier.fillMaxWidth()) {
        Text(r.details.medicine, style = Sushrut.type.titleLarge, color = c.text)
        val slotNames = Dosing.Slot.entries.associateWith { slotLabel(it) }
        val line = listOf(r.details.dose, r.times.joinToString(", ") { "${slotNames.getValue(Dosing.Slot.around(it))} ${timeFmt.format(it)}" })
            .filter { it.isNotBlank() }.joinToString(" · ")
        Text(line, style = Sushrut.type.bodyMedium, color = c.textMuted)
        r.endDay?.let { Text(stringResource(R.string.med_until, it.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))),
            style = Sushrut.type.bodyMedium, color = c.textMuted) }

        val today = r.dosesOn(LocalDate.now())
        if (today.isNotEmpty()) {
            SectionLabel(stringResource(R.string.med_today))
            today.forEach { t ->
                val at = Times.epoch(t)
                val entry = log.lastOrNull { it.scheduledAt == at }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Column(Modifier.weight(1f)) {
                        Text(slotLabel(Dosing.Slot.around(t.toLocalTime())), style = Sushrut.type.labelMedium, color = c.textMuted)
                        Text(timeFmt.format(t), style = Sushrut.type.titleMedium, color = c.text)
                    }
                    when (entry?.status) {
                        "taken" -> Text("✓ " + stringResource(R.string.med_taken), style = Sushrut.type.labelLarge, color = c.ok)
                        "skipped" -> Text(stringResource(R.string.med_skipped), style = Sushrut.type.labelLarge, color = c.textMuted)
                        else -> if (!t.isAfter(now.plusHours(2))) {
                            SushrutButton(stringResource(R.string.med_taken), { vm.record(r, at, "taken") })
                            SushrutButton(stringResource(R.string.med_skip), { vm.record(r, at, "skipped") }, tone = ButtonTone.QUIET)
                        } else Text(stringResource(R.string.med_due_at, timeFmt.format(t)), style = Sushrut.type.labelLarge, color = c.textMuted)
                    }
                }
            }
        }
        // Adherence over the logged window: doses whose time has passed vs. those marked taken
        val past = (0L..1L).flatMap { r.dosesOn(LocalDate.now().minusDays(it)) }.filter { it.isBefore(now) }
        if (past.isNotEmpty()) {
            val taken = past.count { t -> log.any { it.scheduledAt == Times.epoch(t) && it.status == "taken" } }
            Text(stringResource(R.string.med_adherence, taken, past.size), style = Sushrut.type.bodyMedium, color = c.textMuted)
        }
        SwitchRow(stringResource(R.string.med_active), if (r.active) null else stringResource(R.string.med_paused), r.active) { vm.setActive(r, it) }
        Row {
            TextButton(onClick = onPrices) { Text(stringResource(R.string.cat_open), color = c.accent, style = Sushrut.type.labelLarge) }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = c.danger, style = Sushrut.type.labelLarge) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddReminderCard(onAdd: (ReminderDetails, List<LocalTime>, Int?) -> Unit, onCancel: () -> Unit) {
    val c = Sushrut.colors
    var name by remember { mutableStateOf("") }
    var dose by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf("") }
    val times = remember { mutableStateListOf(LocalTime.of(8, 0)) }
    // The number pad has no ':' — digits are typed and shown as HH:MM ("730" → 07:30, "2015" → 20:15)
    val customTime = custom.filter(Char::isDigit).takeIf { it.length >= 3 }?.padStart(4, '0')
        ?.let { runCatching { LocalTime.of(it.take(2).toInt(), it.takeLast(2).toInt()) }.getOrNull() }
    SushrutCard(Modifier.fillMaxWidth(), tint = c.accentSoft) {
        Field(name, { name = it }, stringResource(R.string.med_name))
        Field(dose, { dose = it }, stringResource(R.string.med_dose))
        Text(stringResource(R.string.med_times), style = Sushrut.type.labelLarge, color = c.text)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            PRESETS.forEach { (t, label) ->
                SushrutChip(stringResource(label), t in times, { if (t in times) times.remove(t) else times.add(t) })
            }
            times.filter { t -> PRESETS.none { it.first == t } }.forEach { t ->
                SushrutChip(t.toString(), true, { times.remove(t) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Field(custom, { v -> val d = v.filter(Char::isDigit).take(4); custom = if (d.length > 2) d.dropLast(2) + ":" + d.takeLast(2) else d },
                stringResource(R.string.med_time_custom),
                Modifier.weight(1f), keyboard = KeyboardType.Number)
            SushrutButton(stringResource(R.string.add), { customTime?.let { if (it !in times) times.add(it) }; custom = "" },
                tone = ButtonTone.SECONDARY, enabled = customTime != null)
        }
        Field(days, { days = it.filter(Char::isDigit).take(3) }, stringResource(R.string.med_days), keyboard = KeyboardType.Number)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SushrutButton(stringResource(R.string.save), {
                onAdd(ReminderDetails(name.trim(), dose.trim()), times.toList(), days.toIntOrNull()?.takeIf { it > 0 })
            }, Modifier.weight(1f), enabled = name.isNotBlank() && times.isNotEmpty())
            SushrutButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
        }
    }
}
