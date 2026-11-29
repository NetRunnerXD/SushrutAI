package ai.sushrut.app.ui.scan

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.ReadOutcome
import ai.sushrut.app.R
import ai.sushrut.app.reminders.ReminderScheduler
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.common.SwitchRow
import ai.sushrut.data.HealthRecord
import ai.sushrut.data.LabReading
import ai.sushrut.data.PrescriptionReading
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.Readings
import ai.sushrut.data.RecordRepository
import ai.sushrut.data.ReminderDetails
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.RxMedicine
import ai.sushrut.data.SavedRecord
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.SushrutChip
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.DateFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import javax.inject.Inject

sealed interface ScanState {
    data object Idle : ScanState
    data class Reading(val kind: String, val preview: Bitmap) : ScanState
    data class Review(val record: HealthRecord, val preview: Bitmap?, val savedId: Long? = null) : ScanState
    data class Failed(val kind: String, val detail: String) : ScanState
}

/** A medicine line while it is being checked: what to keep, and whether to set a reminder. */
data class RxDraft(val med: RxMedicine, val keep: Boolean = true, val remind: Boolean = Readings.times(med.frequency).isNotEmpty())

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val router: AiRouter,
    private val records: RecordRepository,
    private val profiles: ProfileRepository,
    private val reminders: ReminderRepository,
    private val scheduler: ReminderScheduler,
) : ViewModel() {
    val state = MutableStateFlow<ScanState>(ScanState.Idle)
    val saved = records.records.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val allergies = profiles.profile.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun read(ctx: Context, kind: String, uri: Uri) = viewModelScope.launch {
        val bmp = withContext(Dispatchers.IO) { runCatching { load(ctx, uri) }.getOrNull() }
            ?: run { state.value = ScanState.Failed(kind, "the photo could not be opened"); return@launch }
        state.value = ScanState.Reading(kind, bmp)
        val jpeg = withContext(Dispatchers.Default) { ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray() }
        // The camera's copy is only needed for this reading
        withContext(Dispatchers.IO) { File(ctx.cacheDir, "scan").listFiles()?.forEach { it.delete() } }
        val (reader, why) = router.reader()
        val out = reader?.read(kind, jpeg, "image/jpeg") ?: why!!
        state.value = when (out) {
            is ReadOutcome.Ok -> ScanState.Review(out.record, bmp)
            is ReadOutcome.Failed -> ScanState.Failed(kind, out.detail)
        }
    }

    fun open(r: SavedRecord) { state.value = ScanState.Review(r.record, null, r.id) }
    fun reset() { state.value = ScanState.Idle }
    fun delete(id: Long) = viewModelScope.launch { records.delete(id); reset() }

    /** Saves the checked reading; optionally adds the medicines to the profile and sets reminders. */
    fun save(record: HealthRecord, drafts: List<RxDraft>, addToProfile: Boolean) = viewModelScope.launch {
        val kept = drafts.filter { it.keep }
        val rec = if (record.prescription != null) record.copy(prescription = record.prescription!!.copy(medicines = kept.map { it.med })) else record
        val id = records.save(rec)
        if (addToProfile && kept.isNotEmpty()) {
            val p = profiles.current()
            val names = kept.map { listOf(it.med.name, it.med.strength).filter(String::isNotBlank).joinToString(" ") }
            profiles.save(p.copy(medications = (p.medications + names).distinctBy { it.lowercase() }))
        }
        kept.filter { it.remind }.forEach { d ->
            val times = Readings.times(d.med.frequency).ifEmpty { return@forEach }
            val rid = reminders.add(ReminderDetails(listOf(d.med.name, d.med.strength).filter(String::isNotBlank).joinToString(" "),
                listOf(d.med.timing, d.med.instructions).filter(String::isNotBlank).joinToString(" · ")), times, d.med.durationDays)
            reminders.get(rid)?.let(scheduler::schedule)
        }
        state.value = ScanState.Review(rec, (state.value as? ScanState.Review)?.preview, id)
    }

    companion object {
        /** Decodes (respecting the camera's rotation on Android 9+) and scales the longest side to 1600 px. */
        fun load(ctx: Context, uri: Uri): Bitmap {
            val max = 1600
            val bmp = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                val s = maxOf(info.size.width, info.size.height)
                if (s > max) d.setTargetSize(info.size.width * max / s, info.size.height * max / s)
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= max) sample *= 2
                ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }!!
            }
            return bmp
        }
    }
}

@Composable
fun ScanScreen(onBack: () -> Unit, vm: ScanViewModel = hiltViewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val profile by vm.allergies.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val c = Sushrut.colors
    var kind by remember { mutableStateOf("prescription") }
    var deleting by remember { mutableStateOf<Long?>(null) }
    val photoUri = remember {
        val dir = File(ctx.cacheDir, "scan").apply { mkdirs() }
        FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", File(dir, "photo.jpg"))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) vm.read(ctx, kind, photoUri) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) vm.read(ctx, kind, uri) }
    // Back from a reading returns to the start of this screen, not out of it
    BackHandler(enabled = st !is ScanState.Idle) { vm.reset() }

    ScreenScaffold(stringResource(R.string.scan_title), heroKey = "hero-scan", onBack = { if (st is ScanState.Idle) onBack() else vm.reset() }) {
        when (val s = st) {
            ScanState.Idle -> {
                Text(stringResource(R.string.scan_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SushrutChip(stringResource(R.string.scan_prescription), kind == "prescription", { kind = "prescription" })
                    SushrutChip(stringResource(R.string.scan_lab), kind == "lab", { kind = "lab" })
                }
                SushrutButton(stringResource(R.string.scan_take_photo), { camera.launch(photoUri) }, Modifier.fillMaxWidth(), icon = Icons.Filled.PhotoCamera)
                SushrutButton(stringResource(R.string.scan_pick), { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    Modifier.fillMaxWidth(), icon = Icons.Filled.PhotoLibrary, tone = ButtonTone.SECONDARY)
                SavedList(saved, vm::open)
            }
            is ScanState.Reading -> {
                Preview(s.preview)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    CircularProgressIndicator(color = c.accent)
                    Text(stringResource(R.string.scan_reading), style = Sushrut.type.bodyLarge, color = c.text)
                }
            }
            is ScanState.Failed -> {
                SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) {
                    Text(stringResource(R.string.scan_failed, s.detail), style = Sushrut.type.bodyLarge, color = c.text)
                }
                SushrutButton(stringResource(R.string.voice_retry), vm::reset, Modifier.fillMaxWidth())
            }
            is ScanState.Review -> {
                s.preview?.let { Preview(it) }
                val empty = (s.record.prescription?.medicines?.isEmpty() ?: true) && (s.record.lab?.results?.isEmpty() ?: true)
                if (empty) {
                    SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) { Text(stringResource(R.string.scan_nothing), style = Sushrut.type.bodyLarge, color = c.text) }
                    SushrutButton(stringResource(R.string.voice_retry), vm::reset, Modifier.fillMaxWidth())
                } else {
                    SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
                        Text(stringResource(R.string.scan_check), style = Sushrut.type.bodyMedium, color = c.text)
                        Text(stringResource(R.string.scan_by, if (s.record.source == "server") "Sushrut AI server" else "Gemini"),
                            style = Sushrut.type.labelMedium, color = c.textMuted)
                    }
                    s.record.prescription?.let { PrescriptionReview(s.record, it, profile?.allergies.orEmpty(), s.savedId, vm) }
                    s.record.lab?.let { LabReview(s.record, it, s.savedId, vm) }
                    if (s.savedId != null) TextButton(onClick = { deleting = s.savedId }) {
                        Text(stringResource(R.string.delete), color = c.danger, style = Sushrut.type.labelLarge)
                    }
                }
            }
        }
    }
    deleting?.let { id ->
        ConfirmDialog(stringResource(R.string.scan_delete_title), stringResource(R.string.scan_delete_body), stringResource(R.string.delete),
            { vm.delete(id); deleting = null }, { deleting = null })
    }
}

@Composable
private fun Preview(b: Bitmap) {
    Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(16.dp)))
}

@Composable
private fun SavedList(saved: List<SavedRecord>?, open: (SavedRecord) -> Unit) {
    val c = Sushrut.colors
    SectionLabel(stringResource(R.string.scan_saved_title))
    val list = saved ?: return
    if (list.isEmpty()) Text(stringResource(R.string.scan_saved_empty), style = Sushrut.type.bodyMedium, color = c.textMuted)
    list.forEach { r ->
        SushrutCard(Modifier.fillMaxWidth(), onClick = { open(r) }) {
            Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(r.at)), style = Sushrut.type.labelMedium, color = c.textMuted)
            r.record.prescription?.let { p ->
                Text(stringResource(R.string.scan_prescription) + (p.doctor.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    style = Sushrut.type.titleMedium, color = c.text)
                Text(p.medicines.joinToString { it.name }, style = Sushrut.type.bodyMedium, color = c.textMuted, maxLines = 2)
            }
            r.record.lab?.let { l ->
                Text(stringResource(R.string.scan_lab) + (l.lab.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    style = Sushrut.type.titleMedium, color = c.text)
                Text(stringResource(R.string.scan_results_count, l.results.size) +
                    (if (l.abnormal.isNotEmpty()) " · " + stringResource(R.string.scan_abnormal, l.abnormal.size) else ""),
                    style = Sushrut.type.bodyMedium, color = if (l.abnormal.isNotEmpty()) c.warn else c.textMuted)
            }
        }
    }
}

@Composable
private fun PrescriptionReview(record: HealthRecord, p: PrescriptionReading, allergies: List<String>, savedId: Long?, vm: ScanViewModel) {
    val c = Sushrut.colors
    val drafts = remember(record) { mutableStateListOf(*p.medicines.map { RxDraft(it) }.toTypedArray()) }
    var addToProfile by remember(record) { mutableStateOf(true) }
    val readOnly = savedId != null
    val timeFmt = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
    val daysLabel = stringResource(R.string.scan_days)
    val alerts = Readings.allergyAlerts(p.copy(medicines = drafts.filter { it.keep }.map { it.med }), allergies)
    (alerts.map { (m, a) -> stringResource(R.string.scan_allergy, m, a) } + p.alerts).forEach {
        SushrutCard(Modifier.fillMaxWidth(), tint = c.dangerSoft) { Text(it, style = Sushrut.type.bodyLarge, color = c.text) }
    }
    if (p.doctor.isNotBlank() || p.date.isNotBlank())
        Text(listOf(p.doctor, p.date).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.titleMedium, color = c.text)
    SectionLabel(stringResource(R.string.scan_medicines_count, drafts.count { it.keep }))
    drafts.forEachIndexed { i, d ->
        SushrutCard(Modifier.fillMaxWidth(), tint = if (d.med.unsure && !readOnly) c.warnSoft else null) {
            if (readOnly) {
                Text(listOf(d.med.name, d.med.strength).filter { it.isNotBlank() }.joinToString(" "), style = Sushrut.type.titleMedium, color = c.text)
                Text(listOfNotNull(d.med.frequency.ifBlank { null }, d.med.timing.ifBlank { null }, d.med.durationDays?.let { n -> "$n " + daysLabel }, d.med.instructions.ifBlank { null })
                    .joinToString(" · "), style = Sushrut.type.bodyMedium, color = c.textMuted)
                return@SushrutCard
            }
            if (d.med.unsure) Text(stringResource(R.string.scan_unsure), style = Sushrut.type.labelLarge, color = c.warn)
            Field(d.med.name, { drafts[i] = d.copy(med = d.med.copy(name = it)) }, stringResource(R.string.med_name))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Field(d.med.strength, { drafts[i] = d.copy(med = d.med.copy(strength = it)) }, stringResource(R.string.scan_strength), Modifier.weight(1f))
                Field(d.med.durationDays?.toString() ?: "", { v -> drafts[i] = d.copy(med = d.med.copy(durationDays = v.filter(Char::isDigit).take(3).toIntOrNull())) },
                    stringResource(R.string.scan_days), Modifier.weight(0.6f), keyboard = KeyboardType.Number)
            }
            Field(d.med.frequency, { drafts[i] = d.copy(med = d.med.copy(frequency = it)) }, stringResource(R.string.scan_frequency))
            if (d.med.timing.isNotBlank() || d.med.instructions.isNotBlank())
                Text(listOf(d.med.timing, d.med.instructions).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.bodyMedium, color = c.textMuted)
            val times: List<LocalTime> = Readings.times(d.med.frequency)
            SwitchRow(stringResource(R.string.scan_set_reminder),
                if (times.isEmpty()) stringResource(R.string.scan_no_times) else stringResource(R.string.scan_reminder_times, times.joinToString { timeFmt.format(it) }),
                d.remind && times.isNotEmpty()) { drafts[i] = d.copy(remind = it) }
            TextButton(onClick = { drafts[i] = d.copy(keep = !d.keep) }) {
                Text(stringResource(if (d.keep) R.string.remove_line else R.string.undo), color = if (d.keep) c.danger else c.accent, style = Sushrut.type.labelLarge)
            }
        }
    }
    Lists(p)
    if (!readOnly) {
        SwitchRow(stringResource(R.string.scan_add_to_profile), null, addToProfile) { addToProfile = it }
        SaveRow(record, { vm.save(record, drafts.toList(), addToProfile) }, vm)
    }
}

@Composable
private fun Lists(p: PrescriptionReading) {
    val c = Sushrut.colors
    listOf(R.string.scan_diagnosis to p.diagnosis, R.string.scan_tests to p.tests, R.string.scan_advice to p.advice).forEach { (t, items) ->
        if (items.isNotEmpty()) {
            SectionLabel(stringResource(t))
            items.forEach { Text("• $it", style = Sushrut.type.bodyLarge, color = c.text) }
        }
    }
}

@Composable
private fun LabReview(record: HealthRecord, l: LabReading, savedId: Long?, vm: ScanViewModel) {
    val c = Sushrut.colors
    if (l.lab.isNotBlank() || l.date.isNotBlank())
        Text(listOf(l.lab, l.date).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.titleMedium, color = c.text)
    // Editable copy while checking: tap a row to correct its value (the flag is worked out again) or remove it
    val rows = remember(record) { mutableStateListOf(*l.results.toTypedArray()) }
    var editing by remember(record) { mutableStateOf<Int?>(null) }
    val readOnly = savedId != null
    val abnormal = rows.count { it.flag == "H" || it.flag == "L" }
    if (abnormal > 0) Text(stringResource(R.string.scan_abnormal, abnormal), style = Sushrut.type.titleMedium, color = c.warn)
    rows.forEachIndexed { i, v ->
        SushrutCard(Modifier.fillMaxWidth(), onClick = if (readOnly) null else ({ editing = if (editing == i) null else i })) {
            if (editing == i) {
                Field(v.value, { nv -> rows[i] = v.copy(value = nv, flag = null).let { it.copy(flag = Readings.flag(it)) } }, v.test)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SushrutButton(stringResource(R.string.done), { editing = null }, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
                    SushrutButton(stringResource(R.string.remove_line), { rows.removeAt(i); editing = null }, Modifier.weight(1f), tone = ButtonTone.QUIET)
                }
                return@SushrutCard
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Column(Modifier.weight(1f)) {
                    Text(v.test, style = Sushrut.type.titleMedium, color = c.text)
                    val range = v.refText.ifBlank { listOfNotNull(v.refLow, v.refHigh).takeIf { it.isNotEmpty() }?.let { "${v.refLow ?: ""}–${v.refHigh ?: ""}" }.orEmpty() }
                    if (range.isNotBlank()) Text(stringResource(R.string.scan_range, range), style = Sushrut.type.bodyMedium, color = c.textMuted)
                }
                Text("${v.value} ${v.unit}".trim(), style = Sushrut.type.titleMedium, color = when (v.flag) { "H", "L" -> c.warn; else -> c.text })
                when (v.flag) {
                    "H" -> Flag(stringResource(R.string.scan_high), c.warn, c.warnSoft)
                    "L" -> Flag(stringResource(R.string.scan_low), c.warn, c.warnSoft)
                }
            }
        }
    }
    if (!readOnly) SaveRow(record, { vm.save(record.copy(lab = l.copy(results = rows.toList())), emptyList(), false) }, vm)
}

@Composable
private fun SaveRow(record: HealthRecord, onSave: () -> Unit, vm: ScanViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SushrutButton(stringResource(R.string.scan_save), onSave, Modifier.weight(1.4f))
        SushrutButton(stringResource(R.string.scan_discard), vm::reset, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
    }
}

@Composable
private fun Flag(text: String, fg: Color, bg: Color) {
    Text(text, style = Sushrut.type.labelLarge, color = fg,
        modifier = Modifier.background(bg, RoundedCornerShape(50)).padding(horizontal = Spacing.md, vertical = Spacing.xs))
}
