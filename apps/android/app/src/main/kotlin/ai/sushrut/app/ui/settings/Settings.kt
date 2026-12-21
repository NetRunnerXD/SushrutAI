package ai.sushrut.app.ui.settings

import ai.sushrut.ai.AiRouter
import ai.sushrut.app.BuildConfig
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ChoiceChips
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.common.SwitchRow
import ai.sushrut.app.ui.onboarding.SpeechSpeedChoice
import ai.sushrut.app.ui.onboarding.TextSizeChoice
import ai.sushrut.data.AiEngine
import ai.sushrut.data.AppSettings
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.app.reminders.ReminderScheduler
import ai.sushrut.clinical.data.CareData
import ai.sushrut.data.CareRepository
import ai.sushrut.data.CheckinRepository
import ai.sushrut.data.DataExporter
import ai.sushrut.data.FhirExporter
import ai.sushrut.data.RecordRepository
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import ai.sushrut.data.ThemeChoice
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.app.overlay.OverlayPermissionDialog
import ai.sushrut.app.overlay.OverlayService
import ai.sushrut.app.overlay.openOverlayPermissionSettings
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface ConnState {
    data object Idle : ConnState; data object Testing : ConnState
    data class Ok(val encrypted: Boolean) : ConnState
    data class NeedsTrust(val fingerprint: String) : ConnState
    data class Fail(val why: String) : ConnState
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repo: SettingsRepository,
    private val consultations: ConsultationRepository,
    private val profiles: ProfileRepository,
    private val exporter: DataExporter,
    private val ai: AiRouter,
    private val fhir: FhirExporter,
    private val reminders: ReminderRepository,
    private val scheduler: ReminderScheduler,
    private val checkins: CheckinRepository,
    private val care: CareRepository,
    private val records: RecordRepository,
) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val conn = MutableStateFlow<ConnState>(ConnState.Idle)
    val exported = MutableStateFlow(false)
    val fhirExported = MutableStateFlow(false)

    fun update(f: (AppSettings) -> AppSettings) = viewModelScope.launch { repo.update(f) }

    /** GET <server>/healthz. A self-signed (LAN) certificate comes back with its fingerprint to confirm. */
    fun testConnection(url: String) = viewModelScope.launch {
        conn.value = ConnState.Testing
        repo.update { it.copy(serverUrl = url) }
        conn.value = when (val p = ai.probe(repo.settings.first())) {
            is AiRouter.Probe.Ok -> ConnState.Ok(p.encrypted)
            is AiRouter.Probe.NeedsTrust -> ConnState.NeedsTrust(p.fingerprint)
            is AiRouter.Probe.Fail -> ConnState.Fail(p.why)
        }
    }

    /** The user compared the fingerprint with the launcher's and trusts it; test again with the pin. */
    fun trust(fingerprint: String, url: String) = viewModelScope.launch {
        repo.update { it.copy(serverCertPin = fingerprint) }
        testConnection(url)
    }

    fun export(uri: Uri, write: (Uri, String) -> Unit) = viewModelScope.launch {
        val text = exporter.exportJson()
        withContext(Dispatchers.IO) { write(uri, text) }
        exported.value = true
    }

    fun exportFhir(uri: Uri, write: (Uri, String) -> Unit) = viewModelScope.launch {
        val titles = (CareData.CHILD + CareData.PREGNANCY).associate { it.code to it.title }
        val text = fhir.export { titles[it] }
        withContext(Dispatchers.IO) { write(uri, text) }
        fhirExported.value = true
    }

    fun deleteAll(then: () -> Unit) = viewModelScope.launch {
        reminders.allActive().forEach { scheduler.cancel(it.id) }
        reminders.deleteAll(); checkins.deleteAll(); care.deleteAll(); records.deleteAll()
        consultations.deleteAll(); profiles.deleteAll(); repo.clear(); then()
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit, onAllDeleted: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val conn by vm.conn.collectAsStateWithLifecycle()
    val exported by vm.exported.collectAsStateWithLifecycle()
    val fhirExported by vm.fhirExported.collectAsStateWithLifecycle()
    var url by remember(s.serverUrl) { mutableStateOf(s.serverUrl) }
    var confirmDelete by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val c = Sushrut.colors
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.export(uri) { u, text -> ctx.contentResolver.openOutputStream(u)?.use { it.write(text.toByteArray()) } }
    }
    val fhirLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/fhir+json")) { uri ->
        if (uri != null) vm.exportFhir(uri) { u, text -> ctx.contentResolver.openOutputStream(u)?.use { it.write(text.toByteArray()) } }
    }

    ScreenScaffold(stringResource(R.string.nav_settings), onBack, heroKey = "hero-settings") {
        AccountSection()
        AppearanceSection(s) { f -> vm.update(f) }

        SectionLabel(stringResource(R.string.settings_engine))
        EngineOption(stringResource(R.string.settings_engine_firebase), stringResource(R.string.settings_engine_firebase_body),
            s.engine == AiEngine.FIREBASE) { vm.update { it.copy(engine = AiEngine.FIREBASE) } }
        EngineOption(stringResource(R.string.settings_engine_server), stringResource(R.string.settings_engine_server_body),
            s.engine == AiEngine.SERVER) { vm.update { it.copy(engine = AiEngine.SERVER) } }
        // The server address is also used, with Gemini answering, for medicine prices and nearby hospitals
        if (s.engine == AiEngine.FIREBASE) Text(stringResource(R.string.settings_server_optional), style = Sushrut.type.bodyMedium, color = c.textMuted)
        run {
            Field(url, { url = it }, stringResource(R.string.settings_server_url), keyboard = KeyboardType.Uri,
                placeholder = stringResource(R.string.settings_server_url_hint))
            Row {
                SushrutButton(stringResource(R.string.save), { vm.update { it.copy(serverUrl = url) } }, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
                SushrutButton(stringResource(if (conn == ConnState.Testing) R.string.settings_testing else R.string.settings_test_connection),
                    { vm.testConnection(url) }, Modifier.weight(1.4f), enabled = url.isNotBlank() && conn != ConnState.Testing)
            }
            when (val k = conn) {
                is ConnState.Ok -> if (k.encrypted) Text(stringResource(R.string.settings_connection_ok), style = Sushrut.type.bodyMedium, color = c.ok)
                    else SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) {
                        Text(stringResource(R.string.settings_not_encrypted), style = Sushrut.type.bodyMedium, color = c.text)
                    }
                is ConnState.NeedsTrust -> SushrutCard(Modifier.fillMaxWidth(), tint = c.warnSoft) {
                    Text(stringResource(R.string.settings_trust_title), style = Sushrut.type.titleMedium, color = c.text)
                    Text(stringResource(R.string.settings_trust_body), style = Sushrut.type.bodyMedium, color = c.text)
                    Text(k.fingerprint, style = Sushrut.type.labelMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = c.text)
                    SushrutButton(stringResource(R.string.settings_trust_button), { vm.trust(k.fingerprint, url) }, Modifier.fillMaxWidth())
                }
                is ConnState.Fail -> Text(stringResource(R.string.settings_connection_fail, k.why), style = Sushrut.type.bodyMedium, color = c.danger)
                else -> {}
            }
            if (s.serverCertPin.isNotEmpty() && conn !is ConnState.NeedsTrust)
                Text(stringResource(R.string.settings_trusted) + " · " + s.serverCertPin.take(23) + "…", style = Sushrut.type.labelSmall, color = c.textMuted)
        }
        if (s.engine == AiEngine.FIREBASE) {
            // Written answers and photo reads use an ordinary request. Voice uses a Live model on a live audio
            // connection. The two lists never mix: a Live id cannot write an answer.
            ModelMenu(stringResource(R.string.settings_gemini_model), s.geminiModel,
                AppSettings.TEXT_MODELS.map { it to textModelLabel(it) }) { id -> vm.update { it.copy(geminiModel = id) } }
            ModelMenu(stringResource(R.string.settings_voice_mode), s.voiceMode, listOf(
                "guided" to stringResource(R.string.settings_voice_mode_guided),
                "checked" to stringResource(R.string.settings_live_native_off),
                "native" to stringResource(R.string.settings_live_native_on),
            )) { m -> vm.update { it.copy(voiceMode = m, liveNative = m == "native") } }
            ModelMenu(stringResource(R.string.settings_live_model), s.liveModel,
                AppSettings.LIVE_MODELS.map { it to liveModelLabel(it) }) { id -> vm.update { it.copy(liveModel = id) } }
            ModelMenu(stringResource(R.string.settings_transcribe_model), s.transcribeModel,
                AppSettings.TRANSCRIBE_MODELS.map { it to transcribeModelLabel(it) }) { id -> vm.update { it.copy(transcribeModel = id) } }
        }
        if (!s.cloudAiConsent) Text(stringResource(R.string.settings_cloud_off_warning), style = Sushrut.type.bodyMedium, color = c.warn)
        SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
            Text(stringResource(R.string.settings_engine_note), style = Sushrut.type.bodyMedium, color = c.text)
        }

        SectionLabel(stringResource(R.string.settings_diagnose))
        // How many questions the interview asks before it gives the conclusion
        ChoiceChips(listOf("short" to stringResource(R.string.diagnose_short), "medium" to stringResource(R.string.diagnose_medium),
            "long" to stringResource(R.string.diagnose_long)), s.diagnoseDepth, { d -> vm.update { it.copy(diagnoseDepth = d) } })
        Text(stringResource(R.string.settings_diagnose_note), style = Sushrut.type.bodyMedium, color = c.textMuted)

        SectionLabel(stringResource(R.string.settings_language))
        // The conversation language (and the app's screens where translated); replies always stay in it
        ChoiceChips(ai.sushrut.conversation.Languages.ALL.map { it.code to it.native }, s.language,
            { l -> vm.update { it.copy(language = l, speechLanguage = "", languageLock = true) } })
        Text(stringResource(R.string.settings_language_note), style = Sushrut.type.bodyMedium, color = c.textMuted)

        SectionLabel(stringResource(R.string.settings_voice))
        Text(stringResource(R.string.settings_voice_name), style = Sushrut.type.titleMedium, color = c.text)
        ChoiceChips(listOf("Aoede", "Kore", "Puck", "Charon").map { it to it }, s.voiceName, { v -> vm.update { it.copy(voiceName = v) } })
        SpeechSpeedChoice(s.speechRate) { v -> vm.update { it.copy(speechRate = v) } }

        SectionLabel(stringResource(R.string.overlay_section))
        var showOverlayPermDialog by remember { mutableStateOf(false) }
        var waitingForOverlayPerm by remember { mutableStateOf(false) }
        var canDrawOverlays by remember { mutableStateOf(AndroidSettings.canDrawOverlays(ctx)) }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val obs = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val granted = AndroidSettings.canDrawOverlays(ctx)
                    canDrawOverlays = granted
                    if (waitingForOverlayPerm && granted) {
                        waitingForOverlayPerm = false
                        vm.update { it.copy(floatingAssistant = true, floatingAssistantPromptDismissed = true) }
                    }
                }
            }
            lifecycleOwner.lifecycle.addObserver(obs)
            onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
        }
        val overlayBody = if (s.floatingAssistant && !canDrawOverlays) {
            stringResource(R.string.overlay_settings_perm_needed)
        } else {
            stringResource(R.string.overlay_settings_body)
        }
        SwitchRow(
            stringResource(R.string.overlay_title),
            overlayBody,
            s.floatingAssistant && canDrawOverlays,
        ) { enabled ->
            if (enabled) {
                if (AndroidSettings.canDrawOverlays(ctx)) {
                    vm.update { it.copy(floatingAssistant = true, floatingAssistantPromptDismissed = true) }
                } else {
                    showOverlayPermDialog = true
                }
            } else {
                vm.update { it.copy(floatingAssistant = false) }
                OverlayService.hide(ctx)
            }
        }
        if (showOverlayPermDialog) {
            OverlayPermissionDialog(
                onOpenSettings = {
                    showOverlayPermDialog = false
                    waitingForOverlayPerm = true
                    openOverlayPermissionSettings(ctx)
                },
                onDismiss = { showOverlayPermDialog = false },
            )
        }

        SectionLabel(stringResource(R.string.settings_accessibility))
        SwitchRow(stringResource(R.string.elderly_mode), stringResource(R.string.elderly_mode_body), s.elderlyMode) { v ->
            vm.update { it.copy(elderlyMode = v, speechRate = if (v) 0.9f else it.speechRate) }
        }
        TextSizeChoice(s.textScale) { v -> vm.update { it.copy(textScale = v) } }
        SwitchRow(stringResource(R.string.settings_reduced_motion), stringResource(R.string.settings_reduced_motion_body), s.reducedMotion) { v ->
            vm.update { it.copy(reducedMotion = v) }
        }

        SectionLabel(stringResource(R.string.settings_privacy))
        SwitchRow(stringResource(R.string.ob_cloud_consent), stringResource(R.string.ob_cloud_consent_body), s.cloudAiConsent) { v ->
            vm.update { it.copy(cloudAiConsent = v) }
        }
        SwitchRow(stringResource(R.string.settings_notifications), stringResource(R.string.settings_notifications_body), s.notifications) { v ->
            vm.update { it.copy(notifications = v) }
        }
        if (BuildConfig.DEBUG) {
            SwitchRow(stringResource(R.string.settings_debug_log), stringResource(R.string.settings_debug_log_body), s.debugLog) { v ->
                vm.update { it.copy(debugLog = v) }
            }
        }

        SectionLabel(stringResource(R.string.settings_data))
        SushrutButton(stringResource(if (exported) R.string.settings_exported else R.string.settings_export),
            { exportLauncher.launch("sushrutai-export.json") }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
        SushrutButton(stringResource(if (fhirExported) R.string.settings_exported else R.string.settings_export_fhir),
            { fhirLauncher.launch("sushrutai-fhir.json") }, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
        Text(stringResource(R.string.settings_export_fhir_body), style = Sushrut.type.bodyMedium, color = c.textMuted)
        SushrutButton(stringResource(R.string.settings_delete_all), { confirmDelete = true }, Modifier.fillMaxWidth(), tone = ButtonTone.DANGER)

        SectionLabel(stringResource(R.string.settings_about))
        Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), style = Sushrut.type.bodyMedium, color = c.textMuted)
        Text(stringResource(R.string.disclaimer), style = Sushrut.type.bodyMedium, color = c.textMuted)
    }
    if (confirmDelete) ConfirmDialog(stringResource(R.string.settings_delete_all_title), stringResource(R.string.settings_delete_all_body),
        stringResource(R.string.delete), { confirmDelete = false; vm.deleteAll(onAllDeleted) }, { confirmDelete = false })
}

@Composable
private fun textModelLabel(id: String): String = when (id) {
    AppSettings.DEFAULT_GEMINI_MODEL -> stringResource(R.string.model_gemini_35_flash_lite)
    else -> id
}

@Composable
private fun liveModelLabel(id: String): String = when (id) {
    AppSettings.GEMINI_4_LIVE_MODEL -> stringResource(R.string.model_gemini_4_live)
    AppSettings.GEMINI_4_LIVE_TRANSLATE_MODEL -> stringResource(R.string.model_gemini_4_live_translate)
    AppSettings.LEGACY_LIVE_MODEL -> stringResource(R.string.model_gemini_38_live)
    AppSettings.FLASH_LIVE_MODEL -> stringResource(R.string.model_gemini_3_flash_live)
    else -> id
}

@Composable
private fun transcribeModelLabel(id: String): String = when (id) {
    AppSettings.DEFAULT_TRANSCRIBE_MODEL -> stringResource(R.string.model_gemini_35_transcribe)
    else -> textModelLabel(id)
}

/** A closed list of model names. Choosing one saves it immediately. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelMenu(label: String, selectedId: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val c = Sushrut.colors
    val shown = options.firstOrNull { it.first == selectedId }?.second ?: options.first().second
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = shown, onValueChange = {}, readOnly = true, singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true).fillMaxWidth(),
            shape = RoundedCornerShape(Radius.lg), textStyle = Sushrut.type.bodyLarge,
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.outline,
                focusedLabelColor = c.accent, focusedTextColor = c.text, unfocusedTextColor = c.text,
                unfocusedLabelColor = c.textMuted),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(
                    text = { Text(name, style = Sushrut.type.bodyLarge, color = c.text) },
                    onClick = { onSelect(id); open = false },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

@Composable
private fun EngineOption(title: String, body: String, selected: Boolean, onClick: () -> Unit) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth(), tint = if (selected) c.accentSoft else null, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (selected) Icons.Filled.RadioButtonChecked else Icons.Filled.RadioButtonUnchecked, contentDescription = null, tint = c.accent)
            Column(Modifier.padding(start = Spacing.md)) {
                Text(title, style = Sushrut.type.titleMedium, color = c.text)
                Text(body, style = Sushrut.type.bodyMedium, color = c.textMuted)
            }
        }
    }
}
