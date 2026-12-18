package ai.sushrut.app.ui.scan

import ai.sushrut.ai.AiRouter
import ai.sushrut.ai.Pricing
import ai.sushrut.ai.ServerResult
import ai.sushrut.ai.ReadOutcome
import ai.sushrut.app.R
import ai.sushrut.app.reminders.ReminderScheduler
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.common.SwitchRow
import ai.sushrut.clinical.LabPanels
import ai.sushrut.data.Dosing
import ai.sushrut.data.HealthRecord
import ai.sushrut.data.ImageFinding
import ai.sushrut.data.ImageReading
import ai.sushrut.data.LabReading
import ai.sushrut.data.PrescriptionReading
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.Readings
import ai.sushrut.data.RecordRepository
import ai.sushrut.data.ReminderDetails
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.RxMedicine
import ai.sushrut.data.SavedRecord
import ai.sushrut.data.SettingsRepository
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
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
data class RxDraft(val med: RxMedicine, val keep: Boolean = true, val remind: Boolean = Dosing.times(med).isNotEmpty())

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val router: AiRouter,
    private val records: RecordRepository,
    private val profiles: ProfileRepository,
    private val reminders: ReminderRepository,
    private val scheduler: ReminderScheduler,
    private val settings: SettingsRepository,
) : ViewModel() {
    val state = MutableStateFlow<ScanState>(ScanState.Idle)
    val saved = records.records.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val allergies = profiles.profile.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    /** Prices of the prescribed medicines by catalogue id, looked up on the server as a prescription is shown. */
    val prices = MutableStateFlow<Map<String, PriceState>>(emptyMap())
    val pricesNeedServer = MutableStateFlow(false)

    fun loadPrices(ids: List<String>) = viewModelScope.launch {
        val todo = ids.filter { it.isNotBlank() && it !in prices.value }.distinct().ifEmpty { return@launch }
        val (server, _) = router.server()
        if (server == null) { pricesNeedServer.value = true; return@launch }
        pricesNeedServer.value = false
        prices.update { it + todo.associateWith { PriceState.Loading } }
        todo.map { id ->
            async {
                val found = (server.alternatives(id) as? ServerResult.Ok)?.value?.let(Pricing::of)
                id to (found?.let { PriceState.Found(it) } ?: PriceState.None)
            }
        }.awaitAll().forEach { (id, st) -> prices.update { it + (id to st) } }
    }

    fun read(ctx: Context, kind: String, uri: Uri) = viewModelScope.launch {
        val bmp = withContext(Dispatchers.IO) { runCatching { load(ctx, uri) }.getOrNull() }
            ?: run { state.value = ScanState.Failed(kind, "the photo could not be opened"); return@launch }
        state.value = ScanState.Reading(kind, bmp)
        val jpeg = withContext(Dispatchers.Default) { ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray() }
        // The camera's copy is only needed for this reading
        withContext(Dispatchers.IO) { File(ctx.cacheDir, "scan").listFiles()?.forEach { it.delete() } }
        val (reader, why) = router.reader()
        val lang = settings.settings.first().language
        val out = reader?.read(kind, jpeg, "image/jpeg", lang) ?: why!!
        state.value = when (out) {
            is ReadOutcome.Ok -> ScanState.Review(out.record, bmp)
            is ReadOutcome.Failed -> ScanState.Failed(kind, out.detail)
        }
    }

    fun open(r: SavedRecord) { state.value = ScanState.Review(r.record, null, r.id) }
    fun reset() { state.value = ScanState.Idle }
    fun delete(id: Long) = viewModelScope.launch { records.delete(id); reset() }

    /** Saves the checked reading; optionally adds the medicines to the profile and sets reminders. */
    fun save(record: HealthRecord, drafts: List<RxDraft>, addToProfile: Boolean, doseLines: List<String> = emptyList()) = viewModelScope.launch {
        val kept = drafts.filter { it.keep }
        val rec = if (record.prescription != null) record.copy(prescription = record.prescription!!.copy(medicines = kept.map { it.med })) else record
        val id = records.save(rec)
        if (addToProfile && kept.isNotEmpty()) {
            val p = profiles.current()
            val names = kept.map { listOf(it.med.name, it.med.strength).filter(String::isNotBlank).joinToString(" ") }
            profiles.save(p.copy(medications = (p.medications + names).distinctBy { it.lowercase() }))
        }
        // Reminders at the times of day it is taken; the notification says how much and before or after food
        drafts.forEachIndexed { i, d ->
            if (!d.keep || !d.remind) return@forEachIndexed
            val times = Dosing.times(d.med).ifEmpty { return@forEachIndexed }
            val dose = doseLines.getOrNull(i)?.takeIf { it.isNotBlank() }
                ?: listOf(d.med.timing, d.med.instructions).filter(String::isNotBlank).joinToString(" · ")
            val rid = reminders.add(ReminderDetails(listOf(d.med.name, d.med.strength).filter(String::isNotBlank).joinToString(" "), dose),
                times, d.med.durationDays)
            reminders.get(rid)?.let(scheduler::schedule)
        }
        state.value = ScanState.Review(rec, (state.value as? ScanState.Review)?.preview, id)
    }

    companion object {
        /** Decodes (respecting the camera's rotation on Android 9+) and scales the longest side to 2048 px: the size
         *  the server's readers send Gemini, so faint handwriting and thin fracture lines survive. */
        fun load(ctx: Context, uri: Uri): Bitmap {
            val max = 2048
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
fun ScanScreen(onBack: () -> Unit, onPrices: ((String) -> Unit)? = null, vm: ScanViewModel = hiltViewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    val prices by vm.prices.collectAsStateWithLifecycle()
    val needServer by vm.pricesNeedServer.collectAsStateWithLifecycle()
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
                    SushrutChip(stringResource(R.string.scan_xray), kind == "xray", { kind = "xray" })
                }
                if (kind == "xray") Text(stringResource(R.string.scan_xray_hint), style = Sushrut.type.bodyMedium, color = c.textMuted)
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
            is ScanState.Review -> if (s.record.image != null) XrayReview(s.record, s.record.image!!, s.preview, s.savedId, vm) else {
                s.preview?.let { Preview(it) }
                val empty = (s.record.prescription?.medicines?.isEmpty() ?: true) && (s.record.lab?.results?.isEmpty() ?: true)
                if (empty) {
                    SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) { Text(stringResource(R.string.scan_nothing), style = Sushrut.type.bodyLarge, color = c.text) }
                    SushrutButton(stringResource(R.string.voice_retry), vm::reset, Modifier.fillMaxWidth())
                } else {
                    ReadBy(s.record)
                    s.record.prescription?.let {
                        PrescriptionReview(s.record, it, profile?.allergies.orEmpty(), s.savedId, prices, needServer, vm::loadPrices, onPrices,
                            { drafts, add, lines -> vm.save(s.record, drafts, add, lines) }, vm::reset)
                    }
                    s.record.lab?.let { LabReview(s.record, it, s.savedId, { rec -> vm.save(rec, emptyList(), false) }, vm::reset) }
                }
            }
        }
        (st as? ScanState.Review)?.savedId?.let { id ->
            TextButton(onClick = { deleting = id }) { Text(stringResource(R.string.delete), color = c.danger, style = Sushrut.type.labelLarge) }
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
            r.record.image?.let { im ->
                Text(stringResource(R.string.scan_xray) + im.bodyPart.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                    style = Sushrut.type.titleMedium, color = c.text)
                Text(if (im.findings.isEmpty()) stringResource(R.string.scan_findings_none) else im.findings.joinToString { it.text },
                    style = Sushrut.type.bodyMedium, color = if (im.findings.isNotEmpty()) c.warn else c.textMuted, maxLines = 2)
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

/**
 * A prescription as read: each medicine with what it contains, when in the day to take it (and the reminders that
 * follow from it), and its price beside the cheapest with the same salts; then what the whole course costs.
 */
@Composable
internal fun PrescriptionReview(
    record: HealthRecord, p: PrescriptionReading, allergies: List<String>, savedId: Long?,
    prices: Map<String, PriceState>, needServer: Boolean, loadPrices: (List<String>) -> Unit, onPrices: ((String) -> Unit)?,
    onSave: (List<RxDraft>, Boolean, List<String>) -> Unit, onDiscard: () -> Unit,
) {
    val c = Sushrut.colors
    val drafts = remember(record) { mutableStateListOf(*p.medicines.map { RxDraft(it) }.toTypedArray()) }
    var addToProfile by remember(record) { mutableStateOf(true) }
    val readOnly = savedId != null
    val daysLabel = stringResource(R.string.scan_days)
    val ids = drafts.filter { it.keep }.map { it.med.productId }.filter { it.isNotBlank() }
    LaunchedEffect(ids.joinToString()) { loadPrices(ids) }
    val alerts = Readings.allergyAlerts(p.copy(medicines = drafts.filter { it.keep }.map { it.med }), allergies)
    (alerts.map { (m, a) -> stringResource(R.string.scan_allergy, m, a) } + p.alerts).forEach {
        SushrutCard(Modifier.fillMaxWidth(), tint = c.dangerSoft) { Text(it, style = Sushrut.type.bodyLarge, color = c.text) }
    }
    if (p.doctor.isNotBlank() || p.date.isNotBlank())
        Text(listOf(p.doctor, p.date).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.titleMedium, color = c.text)
    SectionLabel(stringResource(R.string.scan_medicines_count, drafts.count { it.keep }))
    drafts.forEachIndexed { i, d ->
        val change: (RxMedicine) -> Unit = { m -> drafts[i] = d.copy(med = m) }
        val allPrices = onPrices?.let { f -> { f(d.med.matchedName.ifBlank { d.med.name }) } }
        SushrutCard(Modifier.fillMaxWidth(), tint = if (d.med.unsure && !readOnly) c.warnSoft else null) {
            if (readOnly) {
                Text(listOf(d.med.name, d.med.strength).filter { it.isNotBlank() }.joinToString(" "), style = Sushrut.type.titleMedium, color = c.text)
                Contains(d.med, prices)
                listOfNotNull(d.med.frequency.ifBlank { null }, d.med.durationDays?.let { n -> "$n " + daysLabel }, d.med.instructions.ifBlank { null })
                    .takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · "), style = Sushrut.type.bodyMedium, color = c.textMuted) }
                WhenToTake(d.med, editable = false) {}
                PriceBlock(d.med, prices[d.med.productId], allPrices)
                return@SushrutCard
            }
            if (d.med.unsure) Text(stringResource(R.string.scan_unsure), style = Sushrut.type.labelLarge, color = c.warn)
            // the medicine matcher: linked, a few to pick from, or not in the list (the written name is kept as is)
            if (d.med.matchedName.isNotBlank())
                Text(stringResource(R.string.scan_matched, d.med.matchedName), style = Sushrut.type.bodyMedium, color = c.textMuted)
            else if (d.med.matchBand == "unknown")
                Text(stringResource(R.string.scan_not_in_list), style = Sushrut.type.bodyMedium, color = c.textMuted)
            if (d.med.matchBand == "confirm" && d.med.choices.isNotEmpty()) {
                Text(stringResource(R.string.scan_which), style = Sushrut.type.bodyMedium, color = c.text)
                d.med.choices.forEachIndexed { k, choice ->
                    TextButton(onClick = {
                        change(d.med.copy(matchedName = choice, matchBand = "picked", productId = d.med.choiceIds.getOrElse(k) { "" },
                            salts = d.med.choiceSalts.getOrElse(k) { "" }))
                    }) { Text(choice, style = Sushrut.type.labelLarge, color = c.accent) }
                }
                TextButton(onClick = { change(d.med.copy(matchBand = "declined")) }) {
                    Text(stringResource(R.string.scan_none_of_these), style = Sushrut.type.labelLarge, color = c.textMuted)
                }
            }
            Contains(d.med, prices)
            Field(d.med.name, { change(d.med.copy(name = it)) }, stringResource(R.string.med_name))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Field(d.med.strength, { change(d.med.copy(strength = it)) }, stringResource(R.string.scan_strength), Modifier.weight(1f))
                Field(d.med.durationDays?.toString() ?: "", { v -> change(d.med.copy(durationDays = v.filter(Char::isDigit).take(3).toIntOrNull())) },
                    stringResource(R.string.scan_days), Modifier.weight(0.6f), keyboard = KeyboardType.Number)
            }
            Field(d.med.frequency, { change(d.med.copy(frequency = it)) }, stringResource(R.string.scan_frequency))
            if (d.med.timing.isNotBlank() || d.med.instructions.isNotBlank())
                Text(listOf(d.med.timing, d.med.instructions).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.bodyMedium, color = c.textMuted)
            WhenToTake(d.med, editable = true, onChange = change)
            val times = Dosing.times(d.med)
            SwitchRow(stringResource(R.string.scan_set_reminder),
                if (times.isEmpty()) stringResource(R.string.scan_no_times) else stringResource(R.string.scan_reminder_times, reminderTimes(d.med)),
                d.remind && times.isNotEmpty()) { drafts[i] = d.copy(remind = it) }
            if (d.keep) PriceBlock(d.med, prices[d.med.productId], allPrices)
            TextButton(onClick = { drafts[i] = d.copy(keep = !d.keep) }) {
                Text(stringResource(if (d.keep) R.string.remove_line else R.string.undo), color = if (d.keep) c.danger else c.accent, style = Sushrut.type.labelLarge)
            }
        }
    }
    if (needServer && ids.isNotEmpty()) SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
        Text(stringResource(R.string.cat_needs_server), style = Sushrut.type.bodyMedium, color = c.text)
    }
    RxTotal(drafts.filter { it.keep }.map { it.med }, prices)
    Lists(p)
    if (!readOnly) {
        val lines = drafts.map { doseLine(it.med) }
        SwitchRow(stringResource(R.string.scan_add_to_profile), null, addToProfile) { addToProfile = it }
        SaveRow({ onSave(drafts.toList(), addToProfile, lines) }, onDiscard)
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

/**
 * A lab report laid out to be read: a summary (how many values, how many outside their range, what to do next),
 * then the values grouped by panel (blood count, sugar, kidney, ...), each with a bar showing where it sits on its
 * range. While checking, tap a value to correct it (its flag is worked out again) or remove it.
 */
@Composable
internal fun LabReview(record: HealthRecord, l: LabReading, savedId: Long?, onSave: (HealthRecord) -> Unit, onDiscard: () -> Unit) {
    val c = Sushrut.colors
    val rows = remember(record) { mutableStateListOf(*l.results.toTypedArray()) }
    var editing by remember(record) { mutableStateOf<Int?>(null) }
    val readOnly = savedId != null
    val report = LabPanels.report(rows.map(::labRow))
    LabSummary(l.lab, l.date, report)
    report.panels.forEach { g ->
        PanelHeading(g)
        g.values.forEach { pv ->
            val i = pv.index
            val v = rows[i]
            SushrutCard(Modifier.fillMaxWidth(), onClick = if (readOnly) null else ({ editing = if (editing == i) null else i })) {
                if (editing == i) {
                    Field(v.value, { nv -> rows[i] = v.copy(value = nv, flag = null, check = "").let { it.copy(flag = Readings.flag(it)) } }, v.test)
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        SushrutButton(stringResource(R.string.done), { editing = null }, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
                        SushrutButton(stringResource(R.string.remove_line), { rows.removeAt(i); editing = null }, Modifier.weight(1f), tone = ButtonTone.QUIET)
                    }
                    return@SushrutCard
                }
                val tone = when { pv.far -> c.danger; pv.status.outside -> c.warn; else -> c.text }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Column(Modifier.weight(1f)) {
                        Text(v.test, style = Sushrut.type.titleMedium, color = c.text)
                        val range = v.refText.ifBlank { listOfNotNull(v.refLow, v.refHigh).takeIf { it.isNotEmpty() }?.let { "${v.refLow ?: ""}–${v.refHigh ?: ""}" }.orEmpty() }
                        if (range.isNotBlank()) Text(stringResource(R.string.scan_range, range), style = Sushrut.type.bodyMedium, color = c.textMuted)
                    }
                    Text("${v.value} ${v.unit}".trim(), style = Sushrut.type.titleMedium, color = tone)
                    when (pv.status) {
                        LabPanels.Status.HIGH -> Flag(stringResource(R.string.scan_high), tone, if (pv.far) c.dangerSoft else c.warnSoft)
                        LabPanels.Status.LOW -> Flag(stringResource(R.string.scan_low), tone, if (pv.far) c.dangerSoft else c.warnSoft)
                        else -> {}
                    }
                }
                RangeBar(pv)
                howFarText(pv)?.let { Text(it, style = Sushrut.type.bodyMedium, color = tone) }
                val check = when (v.check) {
                    "implausible" -> R.string.scan_check_implausible
                    "unit" -> R.string.scan_check_unit
                    "indices" -> R.string.scan_check_indices
                    "differential" -> R.string.scan_check_differential
                    else -> null
                }
                if (check != null && !readOnly) Text(stringResource(check), style = Sushrut.type.bodyMedium, color = c.warn)
            }
        }
    }
    Text(stringResource(R.string.lab_range_note), style = Sushrut.type.labelMedium, color = c.textMuted)
    if (!readOnly) SaveRow({ onSave(record.copy(lab = l.copy(results = rows.toList()))) }, onDiscard)
}

@Composable
private fun SaveRow(onSave: () -> Unit, onDiscard: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        SushrutButton(stringResource(R.string.scan_save), onSave, Modifier.weight(1.4f))
        SushrutButton(stringResource(R.string.scan_discard), onDiscard, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
    }
}

@Composable
private fun Flag(text: String, fg: Color, bg: Color) {
    Text(text, style = Sushrut.type.labelLarge, color = fg,
        modifier = Modifier.background(bg, RoundedCornerShape(50)).padding(horizontal = Spacing.md, vertical = Spacing.xs))
}

@Composable
private fun ReadBy(record: HealthRecord) {
    Text(stringResource(R.string.scan_by, if (record.source == "server") "Sushrut AI server" else "Gemini"),
        style = Sushrut.type.labelMedium, color = Sushrut.colors.textMuted)
}

/** An X-ray or other medical image: the film with numbered boxes, the summary, and each finding the reader is sure
 *  enough of (the same cutoffs as the server, services/api/app/vision/gemini_xray.py). */
@Composable
private fun XrayReview(record: HealthRecord, im: ImageReading, preview: Bitmap?, savedId: Long?, vm: ScanViewModel) {
    val c = Sushrut.colors
    if (!im.supported) {
        preview?.let { Preview(it) }
        SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) {
            Text(stringResource(R.string.scan_not_image), style = Sushrut.type.bodyLarge, color = c.text)
        }
        SushrutButton(stringResource(R.string.voice_retry), vm::reset, Modifier.fillMaxWidth())
        return
    }
    preview?.let { Film(it, im.findings) }
    ReadBy(record)
    if (im.bodyPart.isNotBlank() || im.view.isNotBlank())
        Text(listOf(im.bodyPart, im.view).filter { it.isNotBlank() }.joinToString(" · ").replaceFirstChar { it.uppercase() },
            style = Sushrut.type.titleMedium, color = c.text)
    if (im.summary.isNotBlank()) Text(im.summary, style = Sushrut.type.bodyLarge, color = c.text)
    if (im.quality != "good") Text(stringResource(R.string.scan_quality_limited), style = Sushrut.type.bodyMedium, color = c.warn)
    SectionLabel(stringResource(R.string.scan_findings_title))
    if (im.findings.isEmpty()) {
        Text(stringResource(R.string.scan_findings_none), style = Sushrut.type.bodyLarge, color = c.text)
        // the reader misses many small fractures and some lung infections, so a clear read is not an all-clear
        when (im.modality) {
            "chest_xray" -> stringResource(R.string.scan_none_chest)
            "other_xray" -> stringResource(R.string.scan_none_bone)
            else -> null
        }?.let { SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) { Text(it, style = Sushrut.type.bodyMedium, color = c.text) } }
    }
    im.findings.forEachIndexed { i, f -> FindingCard(i + 1, f) }
    Text(stringResource(R.string.scan_confirm), style = Sushrut.type.bodyMedium, color = c.textMuted)
    if (savedId == null) SaveRow({ vm.save(record, emptyList(), false) }, vm::reset)
}

@Composable
private fun FindingCard(n: Int, f: ImageFinding) {
    val c = Sushrut.colors
    val tone = if (f.band == "likely") c.danger else c.warn
    SushrutCard(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.Top) {
            Box(Modifier.size(28.dp).background(tone, CircleShape), contentAlignment = Alignment.Center) {
                Text("$n", style = Sushrut.type.labelLarge, color = c.surface)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Text(f.text, style = Sushrut.type.titleMedium, color = c.text)
                listOf(f.location, f.label).filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let {
                    Text(it.joinToString(" · "), style = Sushrut.type.bodyMedium, color = c.textMuted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                    Flag(stringResource(if (f.band == "likely") R.string.scan_likely else R.string.scan_possible), tone,
                        if (f.band == "likely") c.dangerSoft else c.warnSoft)
                    Text(stringResource(R.string.scan_confidence, f.confidence), style = Sushrut.type.labelMedium, color = c.textMuted)
                }
                if (f.urgent) Text(stringResource(R.string.scan_urgent), style = Sushrut.type.labelLarge, color = c.danger)
            }
        }
    }
}

/** The film at its own proportions, with each finding's approximate box and number drawn over it. */
@Composable
private fun Film(b: Bitmap, findings: List<ImageFinding>) {
    val c = Sushrut.colors
    val measurer = rememberTextMeasurer()
    val ratio = b.width.toFloat() / b.height
    Box(Modifier.fillMaxWidth().widthIn(max = 560.dp).aspectRatio(ratio.coerceIn(0.5f, 2f)).clip(RoundedCornerShape(16.dp)).background(Color.Black)) {
        Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize()) {
            // where the Fit-scaled bitmap sits inside the box
            val scale = minOf(size.width / b.width, size.height / b.height)
            val w = b.width * scale; val h = b.height * scale
            val ox = (size.width - w) / 2; val oy = (size.height - h) / 2
            findings.forEachIndexed { i, f ->
                val box = f.box ?: return@forEachIndexed
                val col = if (f.band == "likely") c.danger else c.warn
                val tl = Offset(ox + box[1] / 1000f * w, oy + box[0] / 1000f * h)
                val sz = Size((box[3] - box[1]) / 1000f * w, (box[2] - box[0]) / 1000f * h)
                drawRect(Color.Black.copy(alpha = 0.55f), tl, sz, style = Stroke(5.dp.toPx()))
                drawRect(col, tl, sz, style = Stroke(2.5.dp.toPx()))
                val r = 11.dp.toPx()
                val centre = Offset(tl.x + r, (tl.y - r - 2.dp.toPx()).coerceAtLeast(oy + r))
                drawCircle(col, r, centre)
                val label = measurer.measure("${i + 1}", TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold))
                drawText(label, topLeft = Offset(centre.x - label.size.width / 2f, centre.y - label.size.height / 2f))
            }
        }
    }
}
