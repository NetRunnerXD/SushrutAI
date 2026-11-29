package ai.sushrut.app.ui.onboarding

import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ChoiceChips
import ai.sushrut.app.ui.common.Field
import ai.sushrut.app.ui.common.SwitchRow
import ai.sushrut.data.AppSettings
import ai.sushrut.data.Profile
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.MotionTokens
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.VoiceOrb
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settingsRepo: SettingsRepository,
    private val profiles: ProfileRepository,
) : ViewModel() {
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    fun update(f: (AppSettings) -> AppSettings) = viewModelScope.launch { settingsRepo.update(f) }

    fun finish(name: String, age: String, sex: String?, cloudConsent: Boolean, then: () -> Unit) = viewModelScope.launch {
        if (name.isNotBlank() || age.isNotBlank() || sex != null) {
            val p = profiles.current()
            profiles.save(p.copy(name = name.trim().ifBlank { p.name }, ageYears = age.toIntOrNull()?.takeIf { it in 1..120 } ?: p.ageYears,
                sex = sex ?: p.sex))
        }
        settingsRepo.update { it.copy(onboarded = true, cloudAiConsent = cloudConsent) }
        then()
    }
}

private const val STEPS = 6

@Composable
fun OnboardingScreen(onDone: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }
    var age by rememberSaveable { mutableStateOf("") }
    var sex by rememberSaveable { mutableStateOf<String?>(null) }
    var ack by rememberSaveable { mutableStateOf(false) }
    var cloud by rememberSaveable { mutableStateOf(false) }
    val c = Sushrut.colors
    val d = if (Sushrut.motion.reduced) 0 else MotionTokens.SCREEN

    Column(
        Modifier.fillMaxSize().background(c.background).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .padding(horizontal = Spacing.xl, vertical = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        if (step > 0) {
            Text(stringResource(R.string.step_of, step, STEPS - 1), style = Sushrut.type.labelMedium, color = c.textMuted)
            LinearProgressIndicator(progress = { step / (STEPS - 1f) }, modifier = Modifier.fillMaxWidth(), color = c.accent, trackColor = c.surfaceSunken)
        }
        AnimatedContent(
            targetState = step, modifier = Modifier.weight(1f),
            transitionSpec = { (fadeIn(tween(d)) + slideInHorizontally(tween(d)) { if (d == 0) 0 else it / 10 }) togetherWith fadeOut(tween(d / 2)) },
            label = "onboarding",
        ) { st ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                when (st) {
                    0 -> Welcome()
                    1 -> LanguageStep(s.language) { l -> vm.update { it.copy(language = l) } }
                    2 -> ComfortStep(s, vm::update)
                    3 -> MicStep()
                    4 -> AboutStep(name, { name = it }, age, { age = it.filter(Char::isDigit).take(3) }, sex, { sex = it })
                    else -> PrivacyStep(ack, { ack = it }, cloud, { cloud = it })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            if (step == 4) SushrutButton(stringResource(R.string.skip), { name = ""; age = ""; sex = null; step++ }, Modifier.weight(1f), tone = ButtonTone.SECONDARY)
            when (step) {
                0 -> SushrutButton(stringResource(R.string.ob_start), { step = 1 }, Modifier.fillMaxWidth())
                STEPS - 1 -> SushrutButton(stringResource(R.string.ob_finish), { vm.finish(name, age, sex, cloud, onDone) }, Modifier.fillMaxWidth(), enabled = ack)
                else -> SushrutButton(stringResource(R.string.next), { step++ }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Heading(title: String, body: String) {
    Text(title, style = Sushrut.type.headlineMedium, color = Sushrut.colors.text, modifier = Modifier.semantics { heading() })
    Text(body, style = Sushrut.type.bodyLarge, color = Sushrut.colors.textMuted)
}

@Composable
private fun Welcome() {
    Spacer(Modifier.height(Spacing.xl))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { VoiceOrb(OrbState.IDLE, 0f, size = 200.dp) }
    Spacer(Modifier.height(Spacing.lg))
    Text(stringResource(R.string.app_name), style = Sushrut.type.labelLarge, color = Sushrut.colors.accent)
    Heading(stringResource(R.string.ob_welcome_title), stringResource(R.string.ob_welcome_body))
}

@Composable
private fun LanguageStep(current: String, onPick: (String) -> Unit) {
    Heading(stringResource(R.string.ob_language_title), stringResource(R.string.ob_language_body))
    ai.sushrut.conversation.Languages.ALL.forEach { l ->
        val sel = current == l.code
        SushrutCard(Modifier.fillMaxWidth(), tint = if (sel) Sushrut.colors.accentSoft else null, onClick = { onPick(l.code) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(l.native, style = Sushrut.type.headlineMedium, color = Sushrut.colors.text)
                    if (l.native != l.english) Text(l.english, style = Sushrut.type.bodyMedium, color = Sushrut.colors.textMuted)
                }
                if (sel) androidx.compose.material3.Icon(Icons.Filled.Check, contentDescription = null, tint = Sushrut.colors.accent)
            }
        }
    }
}

@Composable
private fun ComfortStep(s: AppSettings, update: (f: (AppSettings) -> AppSettings) -> Unit) {
    Heading(stringResource(R.string.ob_comfort_title), stringResource(R.string.ob_comfort_body))
    TextSizeChoice(s.textScale) { v -> update { it.copy(textScale = v) } }
    SushrutCard(Modifier.fillMaxWidth()) { Text(stringResource(R.string.ob_text_preview), style = Sushrut.type.bodyLarge, color = Sushrut.colors.text) }
    SpeechSpeedChoice(s.speechRate) { v -> update { it.copy(speechRate = v) } }
    SwitchRow(stringResource(R.string.elderly_mode), stringResource(R.string.elderly_mode_body), s.elderlyMode) { v ->
        update { it.copy(elderlyMode = v, speechRate = if (v) 0.9f else it.speechRate) }
    }
}

@Composable
fun TextSizeChoice(value: Float, onPick: (Float) -> Unit) {
    Text(stringResource(R.string.ob_text_size), style = Sushrut.type.titleMedium, color = Sushrut.colors.text)
    ChoiceChips(listOf(1f to stringResource(R.string.size_standard), 1.3f to stringResource(R.string.size_large),
        1.6f to stringResource(R.string.size_xl)), listOf(1f, 1.3f, 1.6f).minByOrNull { kotlin.math.abs(it - value) }, onPick)
}

@Composable
fun SpeechSpeedChoice(value: Float, onPick: (Float) -> Unit) {
    Text(stringResource(R.string.ob_speech_speed), style = Sushrut.type.titleMedium, color = Sushrut.colors.text)
    ChoiceChips(listOf(0.9f to stringResource(R.string.speed_slow), 1f to stringResource(R.string.speed_normal),
        1.15f to stringResource(R.string.speed_fast)), listOf(0.9f, 1f, 1.15f).minByOrNull { kotlin.math.abs(it - value) }, onPick)
}

@Composable
private fun MicStep() {
    val ctx = LocalContext.current
    var granted by rememberSaveable {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    Spacer(Modifier.height(Spacing.lg))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { VoiceOrb(OrbState.LISTENING, 0.3f, size = 150.dp) }
    Heading(stringResource(R.string.ob_mic_title), stringResource(R.string.ob_mic_body))
    if (granted) {
        SushrutCard(Modifier.fillMaxWidth(), tint = Sushrut.colors.okSoft) {
            Text(stringResource(R.string.ob_mic_granted), style = Sushrut.type.titleMedium, color = Sushrut.colors.text)
        }
    } else {
        SushrutButton(stringResource(R.string.ob_mic_allow), { launcher.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.fillMaxWidth(),
            icon = Icons.Filled.Mic, tone = ButtonTone.SECONDARY)
    }
}

@Composable
private fun AboutStep(name: String, onName: (String) -> Unit, age: String, onAge: (String) -> Unit, sex: String?, onSex: (String) -> Unit) {
    Heading(stringResource(R.string.ob_about_title), stringResource(R.string.ob_about_body))
    Field(name, onName, stringResource(R.string.name))
    Field(age, onAge, stringResource(R.string.age), keyboard = KeyboardType.Number)
    Text(stringResource(R.string.sex), style = Sushrut.type.titleMedium, color = Sushrut.colors.text)
    SexChoice(sex, onSex)
}

@Composable
fun SexChoice(sex: String?, onSex: (String) -> Unit) = ChoiceChips(
    listOf("female" to stringResource(R.string.sex_female), "male" to stringResource(R.string.sex_male), "other" to stringResource(R.string.sex_other)),
    sex, onSex)

@Composable
private fun PrivacyStep(ack: Boolean, onAck: (Boolean) -> Unit, cloud: Boolean, onCloud: (Boolean) -> Unit) {
    Text(stringResource(R.string.ob_privacy_title), style = Sushrut.type.headlineMedium, color = Sushrut.colors.text, modifier = Modifier.semantics { heading() })
    listOf(R.string.ob_privacy_1, R.string.ob_privacy_2, R.string.ob_privacy_3).forEach {
        SushrutCard(Modifier.fillMaxWidth()) { Text(stringResource(it), style = Sushrut.type.bodyLarge, color = Sushrut.colors.text) }
    }
    SwitchRow(stringResource(R.string.ob_cloud_consent), stringResource(R.string.ob_cloud_consent_body), cloud, onCloud)
    SwitchRow(stringResource(R.string.ob_privacy_ack), null, ack, onAck)
}
