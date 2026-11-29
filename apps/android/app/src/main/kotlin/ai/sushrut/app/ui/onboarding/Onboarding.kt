package ai.sushrut.app.ui.onboarding

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.sharedOrb
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.IconMedallion
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.rememberHaptics
import ai.sushrut.designsystem.rise
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settingsRepo: SettingsRepository,
    private val profiles: ProfileRepository,
) : ViewModel() {
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    /** False until DataStore has answered: the language page shows no pick rather than a wrong default. */
    val loaded = settingsRepo.settings.map { true }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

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

private const val PAGES = 6
private const val P_WELCOME = 0
private const val P_WHAT = 1
private const val P_LANG = 2
private const val P_ABOUT = 3
private const val P_PERMS = 4
private const val P_PRIVACY = 5

/**
 * First run, as six swipeable pages led by the living orb: it sits large on the welcome page and glides to the corner
 * as you move on (driven by the pager offset in the draw phase), then flies into Home's orb when you finish.
 * Skip jumps straight to privacy, which is the only page that has to be confirmed.
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit, vm: OnboardingViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    var age by rememberSaveable { mutableStateOf("") }
    var sex by rememberSaveable { mutableStateOf<String?>(null) }
    var ack by rememberSaveable { mutableStateOf(false) }
    var cloud by rememberSaveable { mutableStateOf(false) }
    val c = Sushrut.colors
    val reduced = Sushrut.motion.reduced
    val pager = rememberPagerState { PAGES }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val go: (Int) -> Unit = { page ->
        haptics.play(Haptic.TAP)
        scope.launch { if (reduced) pager.scrollToPage(page) else pager.animateScrollToPage(page, animationSpec = spring(dampingRatio = 0.86f, stiffness = 260f)) }
    }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { if (it > 0) haptics.play(Haptic.TAP) } }

    Column(Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = ai.sushrut.designsystem.ContentMaxWidth).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        // Progress: a dot per page; the current one stretches into a pill (springs with the swipe)
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Spacing.xl), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(PAGES) { i -> ProgressDot(i, { pager.currentPage + pager.currentPageOffsetFraction }) }
            }
            androidx.compose.animation.AnimatedVisibility(pager.currentPage < P_PRIVACY, enter = fadeIn(), exit = fadeOut()) {
                Text(stringResource(R.string.skip), style = Sushrut.type.labelLarge, color = c.textMuted,
                    modifier = Modifier.clip(CircleShape).pressable { go(P_PRIVACY) }.padding(horizontal = 14.dp, vertical = 10.dp))
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val big = (maxWidth * 0.62f).coerceIn(180.dp, 280.dp)
            val small = 56.dp
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { it }) { page ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.xl)
                    .graphicsLayer {
                        // pages drift and fade a little as they slide (depth), not just translate
                        val off = ((pager.currentPage - page) + pager.currentPageOffsetFraction)
                        alpha = 1f - 0.5f * kotlin.math.abs(off).coerceAtMost(1f)
                    },
                    verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                    Spacer(Modifier.height(if (page == P_WELCOME) big + Spacing.xl else small + Spacing.md))
                    when (page) {
                        P_WELCOME -> Welcome()
                        P_WHAT -> WhatStep(pager.settledPage == P_WHAT)
                        // Same as Settings: the chosen language is the app's and the conversation's (no stale override)
                        P_LANG -> { LanguageStep(if (loaded) s.language else null) { l -> haptics.play(Haptic.TAP); vm.update { it.copy(language = l, speechLanguage = "", languageLock = true) } }
                            CompactComfort(s, vm::update) }
                        P_ABOUT -> AboutStep(name, { name = it }, age, { age = it.filter(Char::isDigit).take(3) }, sex, { sex = it })
                        P_PERMS -> PermissionsStep()
                        else -> PrivacyStep(ack, { ack = it }, cloud, { cloud = it })
                    }
                    Spacer(Modifier.height(Spacing.lg))
                }
            }
            // The orb: one element over the pager, scaled and moved by the swipe (graphicsLayer — no recomposition)
            val density = androidx.compose.ui.platform.LocalDensity.current
            val w = maxWidth
            Box(Modifier.padding(top = Spacing.sm).size(big).graphicsLayer {
                val t = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                val e = androidx.compose.animation.core.FastOutSlowInEasing.transform(t)
                val sc = 1f + (small / big - 1f) * e
                scaleX = sc; scaleY = sc
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                with(density) {
                    val centreX = (w - big).toPx() / 2f
                    translationX = centreX + (Spacing.xl.toPx() - centreX) * e
                }
            }.sharedOrb()) {
                VoiceOrb(if (pager.currentPage == P_PERMS) OrbState.LISTENING else OrbState.IDLE, 0.25f, size = big, halo = true,
                    label = stringResource(R.string.app_name))
            }
        }
        // Actions: one primary button that says what happens next
        val page = pager.currentPage
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.xl, vertical = Spacing.md), horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            if (page in (P_WHAT until P_PRIVACY)) SushrutButton(stringResource(R.string.back), { go(page - 1) }, Modifier.weight(0.7f), tone = ButtonTone.SECONDARY)
            when (page) {
                P_WELCOME -> SushrutButton(stringResource(R.string.ob_start), { go(P_WHAT) }, Modifier.fillMaxWidth())
                P_PRIVACY -> SushrutButton(stringResource(R.string.ob_finish), { haptics.play(Haptic.CONFIRM); vm.finish(name, age, sex, cloud, onDone) },
                    Modifier.fillMaxWidth(), enabled = ack)
                else -> SushrutButton(stringResource(R.string.next), { go(page + 1) }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ProgressDot(i: Int, pos: () -> Float) {
    val c = Sushrut.colors
    // width/colour follow the swipe in the draw phase
    androidx.compose.foundation.Canvas(Modifier.width(26.dp).height(8.dp)) {
        val d = (1f - kotlin.math.abs(pos() - i)).coerceIn(0f, 1f)
        val done = pos() >= i
        val wpx = size.height + (size.width - size.height) * d
        drawRoundRect(if (done) c.accent.copy(alpha = 0.35f + 0.65f * d) else c.outline, size = androidx.compose.ui.geometry.Size(wpx, size.height),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
    }
}

@Composable
private fun Heading(title: String, body: String) {
    Text(title, style = Sushrut.type.headlineMedium, color = Sushrut.colors.text, modifier = Modifier.semantics { heading() })
    Text(body, style = Sushrut.type.bodyLarge, color = Sushrut.colors.textMuted)
}

@Composable
private fun Welcome() {
    val c = Sushrut.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.rise(0, "ob-brand")) {
        ai.sushrut.app.ui.common.BrandMark(36.dp)
        Text(androidx.compose.ui.text.buildAnnotatedString {
            append("Sushrut "); pushStyle(androidx.compose.ui.text.SpanStyle(color = c.accent)); append("AI"); pop()
        }, style = Sushrut.type.titleLarge, color = c.text)
    }
    Text(stringResource(R.string.ob_welcome_title), style = Sushrut.type.displayMedium, color = c.text,
        modifier = Modifier.semantics { heading() }.rise(1, "ob-title"))
    Text(stringResource(R.string.ob_welcome_body), style = Sushrut.type.bodyLarge, color = c.textMuted, modifier = Modifier.rise(2, "ob-body"))
}

/** What it does: three promises that rise in one after another when the page settles. */
@Composable
private fun WhatStep(active: Boolean) {
    val c = Sushrut.colors
    Heading(stringResource(R.string.ob_what_title), stringResource(R.string.ob_what_body))
    listOf(
        Triple(Icons.Filled.GraphicEq, R.string.ob_what_1, c.accent),
        Triple(Icons.Filled.MedicalServices, R.string.ob_what_2, c.info),
        Triple(Icons.Filled.Medication, R.string.ob_what_3, c.iris),
    ).forEachIndexed { i, (icon, text, accent) ->
        val shown by androidx.compose.animation.core.animateFloatAsState(if (active) 1f else 0f,
            spring(dampingRatio = 0.7f, stiffness = 220f - i * 40f), label = "what$i")
        Row(Modifier.fillMaxWidth().graphicsLayer { alpha = shown; translationY = (1f - shown) * 40f * (i + 1) }
            .glass(RoundedCornerShape(Radius.xl), accent).padding(Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            IconMedallion(icon, accent)
            Text(stringResource(text), style = Sushrut.type.bodyLarge, color = c.text, modifier = Modifier.weight(1f))
        }
    }
}

/**
 * The language page. v5.1 laid all 12 languages out in ONE row of equal weights: at 434 dp each tile was ~20 dp
 * wide, so the names were clipped to a letter or two, the check mark pushed the text out, and tapping the intended
 * language mostly hit a neighbour. Now: a two-column grid of full-width tiles (native name + English name), a
 * clear selected state (accent border, tinted fill, check badge), radio semantics, the pick highlighted at once
 * (before DataStore answers), English and Bengali (the languages the app's screens are written in) first.
 */
@Composable
internal fun LanguageStep(current: String?, onPick: (String) -> Unit) {
    val c = Sushrut.colors
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    // The saved language catches up with the tap; until then the tap is what shows
    val shown = picked ?: current
    LaunchedEffect(current) { if (current != null && current == picked) picked = null }
    Heading(stringResource(R.string.ob_language_title), stringResource(R.string.ob_language_body))
    val ordered = remember { ai.sushrut.conversation.Languages.ALL.sortedBy { if (it.code == "en") 0 else if (it.code == "bn") 1 else 2 } }
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        // Two columns at phone width; one when the text size is Large/Extra large so names never ellipsize
        val cols = if (Sushrut.type.titleMedium.fontSize.value > 20f) 1 else 2
        ordered.chunked(cols).forEach { row ->
            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                row.forEach { l -> LanguageTile(l, shown == l.code, Modifier.weight(1f).fillMaxHeight()) { picked = l.code; onPick(l.code) } }
                if (row.size < cols) Spacer(Modifier.weight(1f))
            }
        }
    }
    Text(stringResource(R.string.settings_language_note), style = Sushrut.type.bodyMedium, color = c.textMuted)
}

@Composable
private fun LanguageTile(l: ai.sushrut.conversation.Languages.Lang, sel: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Sushrut.colors
    val shape = RoundedCornerShape(Radius.lg)
    val bg by androidx.compose.animation.animateColorAsState(if (sel) c.accentSoft else c.surface, Sushrut.motion.stateSpring(), label = "langBg")
    val edge by androidx.compose.animation.animateColorAsState(if (sel) c.accent else c.outline, Sushrut.motion.stateSpring(), label = "langEdge")
    Row(modifier.heightIn(min = 64.dp).clip(shape).background(bg).border(if (sel) 2.dp else 1.dp, edge, shape)
        .selectable(selected = sel, role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onClick)
        .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Column(Modifier.weight(1f)) {
            // Indic scripts need more line height than Latin (vowel signs above and below were clipped)
            val t = Sushrut.type.titleMedium
            Text(l.native, style = t.copy(lineHeight = t.fontSize * 1.5f), color = c.text, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (l.native != l.english) Text(l.english, style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        // A filled check badge on the selected tile; an empty ring otherwise (reads as a radio, never only colour)
        Box(Modifier.size(22.dp).clip(CircleShape).background(if (sel) c.accent else androidx.compose.ui.graphics.Color.Transparent)
            .border(1.5.dp, if (sel) c.accent else c.outline, CircleShape), contentAlignment = Alignment.Center) {
            if (sel) Icon(Icons.Filled.Check, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(16.dp))
        }
    }
}

/** Text size and the elderly mode, on the language page (one less step). */
@Composable
private fun CompactComfort(s: AppSettings, update: (f: (AppSettings) -> AppSettings) -> Unit) {
    Spacer(Modifier.height(Spacing.xs))
    TextSizeChoice(s.textScale) { v -> update { it.copy(textScale = v) } }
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

/** Permission priming: say why before Android asks — microphone (to talk) and notifications (medicine reminders). */
@Composable
private fun PermissionsStep() {
    val ctx = LocalContext.current
    fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    var mic by rememberSaveable { mutableStateOf(has(Manifest.permission.RECORD_AUDIO)) }
    val needsNotif = android.os.Build.VERSION.SDK_INT >= 33
    var notif by rememberSaveable { mutableStateOf(!needsNotif || has("android.permission.POST_NOTIFICATIONS")) }
    val micL = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { mic = it }
    val notifL = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notif = it }
    Heading(stringResource(R.string.ob_perms_title), stringResource(R.string.ob_perms_body))
    PermissionCard(Icons.Filled.Mic, stringResource(R.string.ob_mic_title), stringResource(R.string.ob_mic_body), mic, Sushrut.colors.accent) {
        micL.launch(Manifest.permission.RECORD_AUDIO)
    }
    if (needsNotif) PermissionCard(Icons.Filled.NotificationsActive, stringResource(R.string.ob_notif_title), stringResource(R.string.ob_notif_body), notif,
        Sushrut.colors.iris) { notifL.launch("android.permission.POST_NOTIFICATIONS") }
}

@Composable
private fun PermissionCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, granted: Boolean,
                           accent: androidx.compose.ui.graphics.Color, onAllow: () -> Unit) {
    val c = Sushrut.colors
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(Radius.xl), accent).padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            IconMedallion(icon, accent)
            Text(title, style = Sushrut.type.titleMedium, color = c.text, modifier = Modifier.weight(1f))
        }
        Text(body, style = Sushrut.type.bodyMedium, color = c.textMuted)
        androidx.compose.animation.AnimatedContent(granted, label = "perm") { g ->
            if (g) Row(Modifier.heightIn(min = 44.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, null, tint = c.ok); Text(stringResource(R.string.ob_allowed), style = Sushrut.type.labelLarge, color = c.ok)
            } else SushrutButton(stringResource(R.string.ob_allow), onAllow, Modifier.fillMaxWidth(), tone = ButtonTone.SECONDARY)
        }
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

/** Privacy and cloud AI, up front: the consent is a clear card of its own, not a buried setting. */
@Composable
private fun PrivacyStep(ack: Boolean, onAck: (Boolean) -> Unit, cloud: Boolean, onCloud: (Boolean) -> Unit) {
    val c = Sushrut.colors
    Text(stringResource(R.string.ob_privacy_title), style = Sushrut.type.headlineMedium, color = c.text, modifier = Modifier.semantics { heading() })
    listOf(Icons.Filled.Lock to R.string.ob_privacy_1, Icons.Filled.MedicalServices to R.string.ob_privacy_2, Icons.Filled.Call to R.string.ob_privacy_3).forEach { (icon, text) ->
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.Top) {
            Icon(icon, null, tint = c.accent, modifier = Modifier.padding(top = 2.dp).size(20.dp))
            Text(stringResource(text), style = Sushrut.type.bodyMedium, color = c.text, modifier = Modifier.weight(1f))
        }
    }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(Radius.xl), c.iris, glow = if (cloud) 0.4f else 0f).padding(horizontal = Spacing.md, vertical = Spacing.sm)) {
        SwitchRow(stringResource(R.string.ob_cloud_consent), stringResource(R.string.ob_cloud_consent_body), cloud, onCloud)
    }
    SwitchRow(stringResource(R.string.ob_privacy_ack), null, ack, onAck)
}
