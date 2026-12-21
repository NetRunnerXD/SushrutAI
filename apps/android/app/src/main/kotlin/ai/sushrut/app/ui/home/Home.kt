package ai.sushrut.app.ui.home

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import ai.sushrut.ai.AiRouter
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.ScreenScaffold
import ai.sushrut.app.ui.history.ConsultationRow
import ai.sushrut.app.ui.profile.MemberSwitcher
import ai.sushrut.clinical.CareStatus
import ai.sushrut.data.AiEngine
import ai.sushrut.data.CareRepository
import ai.sushrut.data.CheckinRepository
import ai.sushrut.data.Member
import ai.sushrut.data.ReminderRepository
import ai.sushrut.data.SELF
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Medication
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import ai.sushrut.data.AppSettings
import ai.sushrut.data.ConsultationListItem
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.Profile
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.VoiceOrb
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import ai.sushrut.app.navigation.BottomBarSpace
import ai.sushrut.app.ui.common.sharedHero
import ai.sushrut.app.overlay.OverlayPermissionDialog
import ai.sushrut.app.overlay.openOverlayPermissionSettings
import ai.sushrut.app.ui.common.sharedOrb
import android.provider.Settings as AndroidSettings
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.IconMedallion
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.accentGlow
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.rise
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import java.time.LocalTime

data class HomeState(val settings: AppSettings = AppSettings(), val profile: Profile = Profile(),
                     val last: ConsultationListItem? = null, val pendingSuggestions: Int = 0, val firebaseReady: Boolean = false,
                     val members: List<Member> = emptyList(), val activeId: String = SELF,
                     val careDue: List<CareStatus> = emptyList(), val nextDose: Pair<String, LocalDateTime>? = null,
                     val checkedInToday: Boolean = true)

@HiltViewModel
class HomeViewModel @Inject constructor(private val settingsRepo: SettingsRepository, private val profiles: ProfileRepository, consultations: ConsultationRepository,
                                        ai: AiRouter, care: CareRepository, reminders: ReminderRepository, checkins: CheckinRepository) : ViewModel() {
    private val firebaseReady = ai.firebaseConfigured()
    private val base = combine(settingsRepo.settings, profiles.profile, consultations.all, profiles.suggestions) { s, p, all, sug ->
        HomeState(s, p, all.firstOrNull(), sug.size, firebaseReady)
    }
    private val people = combine(profiles.members, profiles.activeMemberId) { m, id -> m to id }
    private val today = combine(care.plan, reminders.reminders, checkins.checkins) { plan, rs, ch ->
        val now = LocalDateTime.now()
        val next = rs.mapNotNull { r -> r.nextDose(now)?.let { r.details.medicine to it } }.minByOrNull { it.second }
        Triple(plan.attention.filter { it.status != "soon" }, next, ch.any { it.day == LocalDate.now() })
    }
    val state = combine(base, people, today) { b, (m, id), (due, next, checked) ->
        b.copy(members = m, activeId = id, careDue = due, nextDose = next, checkedInToday = checked)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState())

    fun switchTo(id: String) = viewModelScope.launch { profiles.switchTo(id) }
    fun enableFloatingAssistant() = viewModelScope.launch {
        settingsRepo.update { it.copy(floatingAssistant = true, floatingAssistantPromptDismissed = true) }
    }
    fun dismissFloatingPrompt() = viewModelScope.launch {
        settingsRepo.update { it.copy(floatingAssistantPromptDismissed = true) }
    }
}

@Composable
fun HomeScreen(
    onTalk: () -> Unit, onOpenConsultation: (String) -> Unit, onHistory: () -> Unit, onProfile: () -> Unit,
    onSettings: () -> Unit, onEmergency: () -> Unit, onMedicines: () -> Unit, onCare: () -> Unit, onHealth: () -> Unit, onScan: () -> Unit,
    vm: HomeViewModel = hiltViewModel(),
) {
    val st by vm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var showOverlayDialog by remember { mutableStateOf(false) }
    var waitingForPerm by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && waitingForPerm) {
                waitingForPerm = false
                if (AndroidSettings.canDrawOverlays(ctx)) vm.enableFloatingAssistant()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    HomeContent(
        st = st, onTalk = onTalk, onOpenConsultation = onOpenConsultation, onHistory = onHistory,
        onProfile = onProfile, onSettings = onSettings, onEmergency = onEmergency, onMedicines = onMedicines,
        onCare = onCare, onHealth = onHealth, onScan = onScan, onSwitchMember = vm::switchTo,
        onEnableFloating = {
            if (AndroidSettings.canDrawOverlays(ctx)) vm.enableFloatingAssistant()
            else showOverlayDialog = true
        },
        onDismissFloatingPrompt = vm::dismissFloatingPrompt,
    )
    if (showOverlayDialog) {
        OverlayPermissionDialog(
            onOpenSettings = {
                showOverlayDialog = false
                waitingForPerm = true
                openOverlayPermissionSettings(ctx)
            },
            onDismiss = { showOverlayDialog = false },
        )
    }
}

/** Home for a given state (stateless: also rendered by the preview tests). */
@Composable
internal fun HomeContent(
    st: HomeState, onTalk: () -> Unit, onOpenConsultation: (String) -> Unit, onHistory: () -> Unit, onProfile: () -> Unit,
    onSettings: () -> Unit, onEmergency: () -> Unit, onMedicines: () -> Unit, onCare: () -> Unit, onHealth: () -> Unit, onScan: () -> Unit,
    onSwitchMember: (String) -> Unit,
    onEnableFloating: () -> Unit = {},
    onDismissFloatingPrompt: () -> Unit = {},
) {
    val c = Sushrut.colors
    var i = 0   // stagger index for the entrance
    Column(
        Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = ai.sushrut.designsystem.ContentMaxWidth).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
            .padding(bottom = BottomBarSpace),
        verticalArrangement = Arrangement.spacedBy(Spacing.lg),
    ) {
        // Top bar: wordmark + SOS (one tap to emergency help, from anywhere on Home)
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.xl).padding(top = Spacing.sm).rise(i++, "home-top"),
            verticalAlignment = Alignment.CenterVertically) {
            Wordmark(Modifier.weight(1f))
            SosPill(onEmergency)
        }
        if (st.members.size > 1) MemberSwitcher(st.members, st.activeId, onSwitchMember, Modifier.padding(horizontal = Spacing.xl).rise(i++, "home-members"))
        // Greeting
        val first = (st.members.firstOrNull { it.isSelf }?.profile ?: st.profile).name.trim().substringBefore(' ')
        val part = stringResource(when (LocalTime.now().hour) { in 5..11 -> R.string.greeting_morning; in 12..16 -> R.string.greeting_afternoon; else -> R.string.greeting_evening })
        Column(Modifier.padding(horizontal = Spacing.xl).rise(i++, "home-greet"), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text((if (first.isNotEmpty()) "$part, $first" else part).uppercase(), style = Sushrut.type.labelSmall, color = c.textMuted)
            val prompt = if (first.isNotEmpty()) stringResource(R.string.home_prompt_named, first) else stringResource(R.string.home_prompt)
            Text(accentWord(prompt, stringResource(R.string.home_prompt_accent), c.accent), style = Sushrut.type.displayMedium, color = c.text,
                modifier = Modifier.semantics { heading() })
        }
        // Hero: the living orb, breathing — tap to talk. It flies into the consultation (shared element).
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().rise(i++, "home-hero"), contentAlignment = Alignment.Center) {
            // Scales with the phone: ~70% of the width, capped so tall text or a tablet never crowds it
            val orbSize = (maxWidth * 0.7f).coerceIn(220.dp, 320.dp)
            Box(Modifier.fillMaxWidth().height(orbSize * 0.86f), contentAlignment = Alignment.Center) {
                VoiceOrb(OrbState.IDLE, 0f, size = orbSize, label = stringResource(R.string.talk_cta), halo = true,
                    modifier = Modifier.wrapContentSize(unbounded = true).sharedOrb().pressable(pressedScale = 0.94f, haptic = Haptic.CONFIRM, onClick = onTalk))
                if (st.pendingSuggestions > 0) FloatPill(stringResource(R.string.chip_profile).uppercase(), "${st.pendingSuggestions}", c.info, onProfile,
                    Modifier.align(Alignment.BottomEnd).padding(end = Spacing.xl))
            }
        }
        AskBar(onTalk, onScan, Modifier.padding(horizontal = Spacing.lg).rise(i++, "home-ask"))
        TryLine(onTalk, Modifier.rise(i++, "home-try"))

        // Today: what needs you, as glanceable cards (only real items; an all-clear state otherwise)
        HomeSection(stringResource(R.string.home_today), Modifier.rise(i++, "home-today-h"))
        val glance = buildList<@Composable () -> Unit> {
            st.nextDose?.let { (name, at) -> add { GlanceCard(stringResource(R.string.chip_next_dose), name,
                DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(at), c.iris, Icons.Filled.Medication, onMedicines) } }
            if (!st.checkedInToday) add { GlanceCard(stringResource(R.string.chip_checkin), stringResource(R.string.checkin_cta),
                stringResource(R.string.checkin_sub), c.accent, Icons.Filled.Favorite, onHealth) }
            if (st.careDue.isNotEmpty()) add { GlanceCard(stringResource(R.string.chip_due), st.careDue.first().item.title,
                if (st.careDue.size > 1) "+${st.careDue.size - 1}" else stringResource(R.string.nav_care), c.warn, Icons.Filled.EventAvailable, onCare) }
            if (st.pendingSuggestions > 0) add { GlanceCard(stringResource(R.string.chip_profile),
                stringResource(R.string.suggestions_banner, st.pendingSuggestions), "", c.info, Icons.Filled.TaskAlt, onProfile) }
        }
        if (glance.isEmpty()) {
            SushrutCard(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).rise(i++, "home-clear"), accent = c.ok) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    IconMedallion(Icons.Filled.TaskAlt, c.ok)
                    Column {
                        Text(stringResource(R.string.home_all_clear), style = Sushrut.type.titleMedium, color = c.text)
                        Text(stringResource(R.string.home_all_clear_body), style = Sushrut.type.bodySmall, color = c.textMuted)
                    }
                }
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                glance.forEachIndexed { n, card -> Box(Modifier.rise(i + n, "home-glance-$n")) { card() } }
            }
            i += glance.size
        }

        if (!st.settings.floatingAssistant && !st.settings.floatingAssistantPromptDismissed) {
            SushrutCard(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).rise(i++, "home-overlay-prompt"), accent = c.accent) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        IconMedallion(Icons.Filled.AutoAwesome, c.accent)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.overlay_prompt_title), style = Sushrut.type.titleMedium, color = c.text)
                            Text(stringResource(R.string.overlay_prompt_body), style = Sushrut.type.bodySmall, color = c.textMuted)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
                        ai.sushrut.designsystem.SushrutButton(
                            stringResource(R.string.overlay_prompt_enable),
                            onEnableFloating,
                            Modifier.weight(1f),
                            tone = ai.sushrut.designsystem.ButtonTone.PRIMARY,
                        )
                        ai.sushrut.designsystem.SushrutButton(
                            stringResource(R.string.overlay_not_now),
                            onDismissFloatingPrompt,
                            Modifier.weight(1f),
                            tone = ai.sushrut.designsystem.ButtonTone.SECONDARY,
                        )
                    }
                }
            }
        }

        HomeSection(stringResource(R.string.home_quick), Modifier.rise(i++, "home-quick-h"))
        Row(Modifier.padding(horizontal = Spacing.lg).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ActionTile(Icons.Filled.DocumentScanner, stringResource(R.string.quick_scan), c.accent, onScan, Modifier.weight(1f).fillMaxHeight().rise(i++, "q1"), "hero-scan")
            ActionTile(Icons.Filled.EventAvailable, stringResource(R.string.quick_care), c.warn, onCare, Modifier.weight(1f).fillMaxHeight().rise(i++, "q2"), "hero-care")
            ActionTile(Icons.Filled.History, stringResource(R.string.quick_history), c.info, onHistory, Modifier.weight(1f).fillMaxHeight().rise(i++, "q3"), "hero-history")
            ActionTile(Icons.Filled.Settings, stringResource(R.string.nav_settings), c.iris, onSettings, Modifier.weight(1f).fillMaxHeight().rise(i++, "q4"), "hero-settings")
        }

        st.last?.let { last ->
            HomeSection(stringResource(R.string.last_consultation), Modifier.rise(i++, "home-last-h"))
            Box(Modifier.padding(horizontal = Spacing.lg).rise(i++, "home-last")) { ConsultationRow(last) { onOpenConsultation(last.id) } }
        }
        Text(stringResource(R.string.disclaimer), style = Sushrut.type.bodySmall, color = c.textMuted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xl))
    }
}

@Composable
private fun Wordmark(modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        ai.sushrut.app.ui.common.BrandMark(32.dp)
        Text(androidx.compose.ui.text.buildAnnotatedString {
            append("Sushrut ")
            pushStyle(androidx.compose.ui.text.SpanStyle(color = c.accent)); append("AI"); pop()
        }, style = Sushrut.type.titleLarge, color = c.text)
    }
}

/** Emergency pill with a slow warm pulse. */
@Composable
fun SosPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    val reduced = Sushrut.motion.reduced
    val loop = rememberInfiniteTransition(label = "sos")
    val p by loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (reduced) 1 else 1800, easing = LinearEasing)), label = "sosP")
    val label = stringResource(R.string.nav_emergency)
    Row(modifier.sharedHero("hero-sos").height(36.dp).pressable(haptic = Haptic.ALERT, onClick = onClick)
        .accentGlow(c.danger, 0.8f, CircleShape).glass(CircleShape, c.danger).padding(horizontal = Spacing.md)
        .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        androidx.compose.foundation.Canvas(Modifier.size(14.dp)) {
            if (!reduced) drawCircle(c.danger.copy(alpha = 0.5f * (1f - p)), radius = size.minDimension / 2 * (0.4f + 0.6f * p))
            drawCircle(c.danger, radius = size.minDimension * 0.22f)
        }
        Text(stringResource(R.string.sos), style = Sushrut.type.labelSmall, color = c.text)
    }
}

/** [text] with [word] (if present) set in italic accent — the greeting's one expressive touch. */
private fun accentWord(text: String, word: String, accent: androidx.compose.ui.graphics.Color) = androidx.compose.ui.text.buildAnnotatedString {
    val at = if (word.isBlank()) -1 else text.indexOf(word)
    if (at < 0) { append(text); return@buildAnnotatedString }
    append(text.substring(0, at))
    pushStyle(androidx.compose.ui.text.SpanStyle(color = accent, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)); append(word); pop()
    append(text.substring(at + word.length))
}

/**
 * Under the ask bar: a calm line that rotates through things you can say ("Try “I have a fever”"), then what the app
 * can take (voice, text, a photo) and that it stays private. Tap it to start.
 */
@Composable
private fun TryLine(onTalk: () -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    val lines = listOf(
        stringResource(R.string.home_try, stringResource(R.string.sugg_fever)),
        stringResource(R.string.home_try, stringResource(R.string.sugg_headache)),
        stringResource(R.string.home_hint_private),
        stringResource(R.string.home_try, stringResource(R.string.sugg_stomach)),
    )
    var n by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val reduced = Sushrut.motion.reduced
    androidx.compose.runtime.LaunchedEffect(reduced) { if (!reduced) while (true) { kotlinx.coroutines.delay(3600); n = (n + 1) % lines.size } }
    Row(modifier.fillMaxWidth().padding(horizontal = Spacing.xl).defaultMinSize(minHeight = 32.dp).clip(CircleShape)
        .pressable(pressedScale = 0.98f, onClick = onTalk), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.AutoAwesome, null, tint = c.accent, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        androidx.compose.animation.AnimatedContent(n, label = "try", transitionSpec = {
            (androidx.compose.animation.fadeIn(tween(320, 120)) + androidx.compose.animation.slideInVertically(androidx.compose.animation.core.spring(dampingRatio = 0.85f, stiffness = 300f)) { it / 2 }) togetherWith
                (androidx.compose.animation.fadeOut(tween(160)) + androidx.compose.animation.slideOutVertically(tween(200)) { -it / 2 })
        }) { k -> Text(lines[k % lines.size], style = Sushrut.type.bodyMedium, color = c.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun FloatPill(kicker: String, value: String, accent: androidx.compose.ui.graphics.Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.pressable(onClick = onClick).glass(RoundedCornerShape(16.dp), accent).padding(horizontal = Spacing.md, vertical = Spacing.sm)) {
        Text(kicker, style = Sushrut.type.labelSmall, color = Sushrut.colors.textMuted)
        Text(value, style = Sushrut.type.titleMedium, color = Sushrut.colors.text)
    }
}

/** "Describe a symptom…" — a glass pill that opens the consultation; camera reads a prescription. */
@Composable
private fun AskBar(onTalk: () -> Unit, onScan: () -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    val scanLabel = stringResource(R.string.nav_scan)
    Row(modifier.fillMaxWidth().height(60.dp).pressable(pressedScale = 0.98f, onClick = onTalk).glass(CircleShape)
        .padding(start = Spacing.xl, end = 7.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.home_ask_hint), style = Sushrut.type.bodyLarge, color = c.textMuted, modifier = Modifier.weight(1f))
        Box(Modifier.size(42.dp).clip(CircleShape).pressable(onClick = onScan).semantics { contentDescription = scanLabel }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PhotoCamera, contentDescription = null, tint = c.textMuted, modifier = Modifier.size(21.dp))
        }
        Box(Modifier.size(46.dp).accentGlow(c.accent, 0.9f, CircleShape).clip(CircleShape)
            .background(Brush.linearGradient(listOf(c.accent.copy(alpha = 0.7f).compositeOver(androidx.compose.ui.graphics.Color.White), c.accent))),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Mic, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun HomeSection(title: String, modifier: Modifier = Modifier) {
    Text(title.uppercase(), style = Sushrut.type.labelSmall, color = Sushrut.colors.textMuted,
        modifier = modifier.padding(horizontal = Spacing.xl).padding(top = Spacing.sm))
}

@Composable
private fun GlanceCard(kicker: String, title: String, sub: String, accent: androidx.compose.ui.graphics.Color, icon: ImageVector, onClick: () -> Unit) {
    val c = Sushrut.colors
    Column(Modifier.widthIn(min = 164.dp, max = 220.dp).heightIn(min = 132.dp).pressable(pressedScale = 0.96f, onClick = onClick)
        .glass(RoundedCornerShape(Radius.xl), accent).padding(Spacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ai.sushrut.designsystem.AccentDot(accent)
            Text(kicker.uppercase(), style = Sushrut.type.labelSmall, color = accent, maxLines = 1, modifier = Modifier.weight(1f))
            Icon(icon, contentDescription = null, tint = accent.copy(alpha = 0.8f), modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.weight(1f))
        Text(title, style = Sushrut.type.titleMedium, color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (sub.isNotEmpty()) Text(sub, style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 1)
    }
}

/** A lit icon + label tile; [heroKey] lets it morph into the heading of the screen it opens. */
@Composable
fun ActionTile(icon: ImageVector, label: String, accent: androidx.compose.ui.graphics.Color, onClick: () -> Unit,
               modifier: Modifier = Modifier, heroKey: String? = null) {
    Column(modifier.then(if (heroKey != null) Modifier.sharedHero(heroKey) else Modifier).defaultMinSize(minHeight = 92.dp)
        .pressable(pressedScale = 0.94f, onClick = onClick).glass(RoundedCornerShape(Radius.xl)).padding(vertical = Spacing.md, horizontal = Spacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterVertically)) {
        IconMedallion(icon, accent, size = 40.dp)
        Text(label, style = Sushrut.type.labelMedium, color = Sushrut.colors.text, textAlign = TextAlign.Center, maxLines = 2)
    }
}
