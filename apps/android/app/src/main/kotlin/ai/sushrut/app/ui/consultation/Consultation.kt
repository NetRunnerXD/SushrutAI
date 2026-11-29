package ai.sushrut.app.ui.consultation

import androidx.compose.material.icons.filled.Stop
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.BackButton
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.conversation.ChatTurn
import ai.sushrut.conversation.TurnCards
import ai.sushrut.designsystem.MotionTokens
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.VoiceOrb
import ai.sushrut.clinical.data.ClassificationData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import ai.sushrut.voice.VoiceState
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ConsultationScreen(onBack: () -> Unit, onEmergency: () -> Unit, onNewChat: () -> Unit = {}, onHistory: () -> Unit = {},
                       onPhoto: () -> Unit = {}, vm: ConsultationViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val c = Sushrut.colors
    var input by rememberSaveable { mutableStateOf("") }
    var confirmEnd by remember { mutableStateOf(false) }
    val voice by vm.voice.ui.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted -> if (granted) vm.voice.start() }
    fun startVoice() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED) vm.voice.start()
        else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
    }
    // Haptics map: a tick when the answer arrives, a distinct alert for an emergency, a confirm when voice starts
    // or the patient interrupts the reply
    val haptics = ai.sushrut.designsystem.rememberHaptics()
    val lastReply = ui.turns.lastOrNull { it.role == "assistant" }
    var hapticFor by rememberSaveable { mutableStateOf(lastReply?.id) }
    LaunchedEffect(lastReply?.id) {
        val r = lastReply ?: return@LaunchedEffect
        if (r.id != hapticFor) {
            hapticFor = r.id
            haptics.play(if (r.cards?.emergency?.kind == "emergency") ai.sushrut.designsystem.Haptic.ALERT else ai.sushrut.designsystem.Haptic.REPLY)
        }
    }
    LaunchedEffect(voice.state) {
        if (voice.state == VoiceState.INTERRUPTED || voice.state == VoiceState.LISTENING && voice.heard == null && voice.levels.isEmpty())
            haptics.play(ai.sushrut.designsystem.Haptic.CONFIRM)
    }
    // Voice first: a new consultation starts listening as soon as it opens (once; typing stays one tap away)
    var autoStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(ui.loading) {
        if (!ui.loading && !autoStarted && ui.turns.isEmpty() && ui.summary == null) { autoStarted = true; startVoice() }
    }
    // Leaving the consultation turns the microphone off
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.voice.stop() } }
    val list = rememberLazyListState()
    val count = ui.turns.size + (if (ui.busy) 1 else 0) + (if (ui.summary != null) 1 else 0)
    // Re-run when a reply replaces the "checking" row too (the item count alone doesn't change then)
    LaunchedEffect(ui.turns.size, ui.busy, ui.summary) { if (count > 0) list.animateScrollToItem(count - 1) }

    Column(Modifier.fillMaxSize().background(c.background).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        // Top bar
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            BackButton(onBack)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onHistory) { Text(stringResource(R.string.nav_history), color = c.text, style = Sushrut.type.labelLarge) }
            if (ui.turns.isNotEmpty()) TextButton(onClick = onNewChat) { Text(stringResource(R.string.chat_new), color = c.text, style = Sushrut.type.labelLarge) }
            TextButton(onClick = onEmergency) { Text(stringResource(R.string.nav_emergency), color = c.danger, style = Sushrut.type.labelLarge) }
            if (ui.turns.isNotEmpty() && ui.summary == null) {
                TextButton(onClick = { confirmEnd = true }) { Text(stringResource(R.string.consult_end), color = c.accent, style = Sushrut.type.labelLarge) }
            }
        }
        StageStrip(ui.turns.lastOrNull { it.cards != null }?.cards, ui.language)

        LazyColumn(
            state = list, modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            if (ui.turns.isEmpty() && !ui.loading) item("empty") {
                EmptyState(voiceOn = voice.state != VoiceState.IDLE, onTalk = ::startVoice,
                    onSuggestion = { haptics.play(ai.sushrut.designsystem.Haptic.TAP); vm.send(it) })
            }
            turnItems(ui.turns, interactive = ui.summary == null && !ui.busy,
                onReply = { haptics.play(ai.sushrut.designsystem.Haptic.TAP); vm.send(it) })
            if (ui.busy) ui.draft?.let { d -> item("draft") { Bubble(d, mine = false, draft = true) } }
            if (ui.busy) item("busy") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    VoiceOrb(OrbState.THINKING, 0.2f, size = 40.dp)
                    Text(stringResource(R.string.consult_thinking), style = Sushrut.type.bodyMedium, color = c.textMuted)
                }
            }
            ui.summary?.let { s -> item("summary") { SummaryCardView(s, onDone = onBack) } }
        }

        voice.message?.let { Text(it, style = Sushrut.type.labelMedium, color = c.warn, modifier = Modifier.padding(horizontal = Spacing.xl)) }
        if (ui.summary == null) {
            ChatToolbar(ui, vm, onPhoto)
            if (voice.state != VoiceState.IDLE) VoicePanel(voice, vm.voice)
            else InputBar(input, { input = it }, enabled = !ui.busy && !ui.loading,
                onSend = { haptics.play(ai.sushrut.designsystem.Haptic.TAP); vm.send(input); input = "" }, onMic = ::startVoice,
                busy = ui.busy, onStop = vm::stopAnswer)
        }
    }
    if (confirmEnd) ConfirmDialog(stringResource(R.string.end_confirm_title), stringResource(R.string.end_confirm_body),
        stringResource(R.string.consult_end), { confirmEnd = false; vm.end() }, { confirmEnd = false })
}

/** Voice first: a big orb to talk, then things to tap or say (like the website's start screen). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun EmptyState(voiceOn: Boolean, onTalk: () -> Unit, onSuggestion: (String) -> Unit) {
    val c = Sushrut.colors
    Column(Modifier.fillMaxWidth().padding(top = Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
        Box(Modifier.clip(CircleShape).clickable(enabled = !voiceOn, role = Role.Button, onClick = onTalk)) {
            VoiceOrb(if (voiceOn) OrbState.LISTENING else OrbState.IDLE, 0f, size = 150.dp, label = stringResource(R.string.talk_cta))
        }
        Text(stringResource(if (voiceOn) R.string.chat_speak_now else R.string.consult_empty), style = Sushrut.type.bodyLarge,
            color = c.textMuted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(stringResource(R.string.chat_try), style = Sushrut.type.labelLarge, color = c.textMuted)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(R.string.sugg_fever, R.string.sugg_headache, R.string.sugg_stomach, R.string.sugg_cough, R.string.sugg_joint,
                R.string.sugg_diet, R.string.sugg_bp, R.string.sugg_sleep).forEach { id ->
                val text = stringResource(id)
                ai.sushrut.designsystem.SushrutChip(text, false, { onSuggestion(text) })
            }
        }
    }
}

/**
 * The website's composer controls, on a phone: the conversation language with its lock, General/Elderly,
 * Direct/Detailed answers, the Live voice, a photo of a prescription or report.
 */
@Composable
private fun ChatToolbar(ui: ConsultationUi, vm: ConsultationViewModel, onPhoto: () -> Unit) {
    val c = Sushrut.colors
    var voiceMenu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState())
        .padding(horizontal = Spacing.md, vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        ai.sushrut.conversation.Languages.SUPPORTED.forEach { code ->
            ai.sushrut.designsystem.SushrutChip(ai.sushrut.conversation.Languages.native(code), ui.language == code, { vm.setLanguage(code) })
        }
        val lockLabel = stringResource(if (ui.locked) R.string.chat_lock_on else R.string.chat_lock_off)
        ai.sushrut.designsystem.SushrutChip((if (ui.locked) "🔒 " else "🔓 ") + lockLabel, ui.locked, { vm.setLocked(!ui.locked) })
        Spacer(Modifier.width(Spacing.sm))
        ai.sushrut.designsystem.SushrutChip(stringResource(R.string.chat_general), !ui.elderly, { vm.setElderly(false) })
        ai.sushrut.designsystem.SushrutChip(stringResource(R.string.chat_elderly), ui.elderly, { vm.setElderly(true) })
        Spacer(Modifier.width(Spacing.sm))
        ai.sushrut.designsystem.SushrutChip(stringResource(R.string.chat_direct), ui.style != "detailed", { vm.setStyle("direct") })
        ai.sushrut.designsystem.SushrutChip(stringResource(R.string.chat_detailed), ui.style == "detailed", { vm.setStyle("detailed") })
        Spacer(Modifier.width(Spacing.sm))
        Box {
            ai.sushrut.designsystem.SushrutChip(stringResource(R.string.chat_voice, ui.voiceName), false, { voiceMenu = true })
            androidx.compose.material3.DropdownMenu(voiceMenu, { voiceMenu = false }) {
                listOf("Aoede" to "♀", "Kore" to "♀", "Leda" to "♀", "Zephyr" to "♀", "Charon" to "♂", "Puck" to "♂", "Fenrir" to "♂").forEach { (n, g) ->
                    androidx.compose.material3.DropdownMenuItem(text = { Text("$n $g") }, onClick = { voiceMenu = false; vm.setVoice(n) })
                }
            }
        }
        ai.sushrut.designsystem.SushrutChip("📷 " + stringResource(R.string.chat_photo), false, onPhoto)
    }
}

/** Visited consultation stages, the active one highlighted. */
@Composable
private fun StageStrip(cards: TurnCards?, lang: String) {
    val visited = cards?.stagesVisited.orEmpty()
    if (visited.isEmpty()) return
    val c = Sushrut.colors
    val labelLang = if (lang in setOf("en", "bn", "hi")) lang else "en"
    val row = rememberLazyListState()
    val activeIndex = visited.indexOf(cards?.activeStage).coerceAtLeast(0)
    LaunchedEffect(activeIndex, visited.size) { row.animateScrollToItem(activeIndex) }
    LazyRow(state = row, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        items(visited, key = { it }) { st ->
            val active = st == cards?.activeStage
            val m = Sushrut.motion
            val bg by androidx.compose.animation.animateColorAsState(if (active) c.accent else c.surfaceSunken, m.tween(MotionTokens.MICRO), label = "stageBg")
            val fg by androidx.compose.animation.animateColorAsState(if (active) c.onAccent else c.textMuted, m.tween(MotionTokens.MICRO), label = "stageFg")
            Text(
                ClassificationData.STAGE_LABELS[st]?.get(labelLang) ?: st,
                style = Sushrut.type.labelSmall, color = fg,
                modifier = Modifier.animateItem(
                    fadeInSpec = if (m.reduced) androidx.compose.animation.core.snap() else tween(MotionTokens.CARD),
                    placementSpec = if (m.reduced) androidx.compose.animation.core.snap() else androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 400f))
                    .clip(CircleShape).background(bg).padding(horizontal = Spacing.md, vertical = Spacing.xs),
            )
        }
    }
}

/**
 * The conversation with its cards. Each card is shown on the turn where it first appears or changes, so the
 * list stays readable; the latest question offers quick replies while the consultation is open.
 */
fun LazyListScope.turnItems(turns: List<ChatTurn>, interactive: Boolean, onReply: (String) -> Unit) {
    var prev: TurnCards? = null
    val lastAssistant = turns.indexOfLast { it.role == "assistant" }
    turns.forEachIndexed { i, t ->
        if (t.role == "user") {
            item(t.id) { Bubble(t.text, mine = true) }
        } else {
            val cards = t.cards
            val before = prev
            val isLast = i == lastAssistant
            item(t.id) {
                // The reply, then each card it brings, appear one after another (a short stagger, card-tempo)
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    var n = 0
                    @Composable fun step(content: @Composable () -> Unit) = AppearIn(t.id, n++, content)
                    // The question card below shows the closing question, so the bubble doesn't repeat it
                    val q = cards?.question?.text
                    val shown = if (q != null && t.text.trimEnd().endsWith(q)) t.text.trimEnd().removeSuffix(q).trimEnd() else t.text
                    // ...and an emergency reply that is exactly the emergency card's text is shown once, in the card
                    val dupOfEmergency = cards?.emergency?.messages?.joinToString(" ")?.trim() == shown.trim()
                    if (shown.isNotBlank() && !dupOfEmergency) step { Bubble(shown, mine = false) }
                    cards?.aiNote?.let { note -> step { AiNote(note) } }
                    if (cards != null) {
                        cards.emergency?.let { e -> step { EmergencyCardView(e) } }
                        if (cards.symptoms.isNotEmpty() && (isLast || cards.symptoms != before?.symptoms)) step { SymptomsCardView(cards.symptoms) }
                        if (cards.conditions.isNotEmpty() && cards.conditions != before?.conditions) step { ConditionsCardView(cards.conditions) }
                        // Repeat the doctor only when the recommendation itself changes (not its explanation wording)
                        cards.doctor?.takeIf { d -> before?.doctor?.let { b -> b.title != d.title || b.tier != d.tier || b.urgency != d.urgency } ?: true }
                            ?.let { d -> step { DoctorCardView(d) } }
                        if (cards.tests.isNotEmpty() && cards.tests != before?.tests) step { TestsCardView(cards.tests) }
                        if (cards.carePlan.isNotEmpty() && cards.carePlan != before?.carePlan) step { CarePlanCardView(cards.carePlan) }
                        if (cards.selfCare.isNotEmpty() || cards.watchFor.isNotEmpty()) step { SelfCareCardView(cards.selfCare, cards.watchFor) }
                        if (cards.sources.isNotEmpty()) step { SourcesCardView(cards.sources) }
                        cards.question?.let { qc -> step { QuestionCardView(qc, enabled = interactive && isLast, onReply = onReply) } }
                    }
                }
            }
            if (cards != null) prev = cards
        }
    }
}

/**
 * Fades and lifts content in once, [index] × 70 ms after its turn appears. Remembered per turn and position across
 * scrolling (rememberSaveable), so scrolling back through History never replays it; reduced motion shows it at once.
 */
@Composable
private fun AppearIn(turnId: String, index: Int, content: @Composable () -> Unit) {
    val reduced = Sushrut.motion.reduced
    var shown by rememberSaveable(turnId, index) { mutableStateOf(reduced) }
    LaunchedEffect(turnId, index) {
        if (!shown) { kotlinx.coroutines.delay(70L * index); shown = true }
    }
    AnimatedVisibility(shown, enter = if (reduced) fadeIn(tween(0))
        else fadeIn(tween(MotionTokens.CARD)) + slideInVertically(tween(MotionTokens.CARD, easing = FastOutSlowInEasing)) { it / 10 }) { content() }
}

/** Why the AI didn't write this reply (consent off, not set up, offline …) — the device answered instead. */
@Composable
private fun AiNote(text: String) {
    Text(text, style = Sushrut.type.labelMedium, color = Sushrut.colors.textMuted, modifier = Modifier.padding(horizontal = Spacing.sm))
}

/** Renders `**bold**` from the model's reply (its single most important phrase). */
private fun boldMarkup(s: String) = androidx.compose.ui.text.buildAnnotatedString {
    val parts = s.split("**")
    parts.forEachIndexed { i, part ->
        if (i % 2 == 1 && i < parts.lastIndex) withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(part) }
        else append(if (i % 2 == 1) "**$part" else part)
    }
}

@Composable
private fun Bubble(text: String, mine: Boolean, draft: Boolean = false) {
    val c = Sushrut.colors
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Text(
            if (mine) androidx.compose.ui.text.AnnotatedString(text) else boldMarkup(text),
            style = Sushrut.type.bodyLarge, color = if (mine) c.onAccent else if (draft) c.textMuted else c.text,
            modifier = Modifier.widthIn(max = 520.dp)
                .clip(RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl, bottomStart = if (mine) Radius.xl else Radius.sm, bottomEnd = if (mine) Radius.sm else Radius.xl))
                .background(if (mine) c.accent else c.surface)
                .then(if (mine) Modifier else Modifier.border(1.dp, c.outline, RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl, bottomStart = Radius.sm, bottomEnd = Radius.xl)))
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
        )
    }
}

/** The voice controls: the orb follows the real microphone level and the conversation state. */
@Composable
private fun VoicePanel(v: ai.sushrut.app.voice.VoiceUi, controller: ai.sushrut.app.voice.VoiceController) {
    val c = Sushrut.colors
    val label = when (v.state) {
        VoiceState.LISTENING -> if (v.noSpeech) R.string.voice_no_speech else R.string.voice_listening
        VoiceState.SPEECH_DETECTED -> R.string.voice_hearing
        VoiceState.TRANSCRIBING -> R.string.voice_transcribing
        VoiceState.UNDERSTANDING -> R.string.consult_thinking
        VoiceState.SPEAKING -> R.string.voice_speaking
        VoiceState.INTERRUPTED -> R.string.voice_interrupted
        VoiceState.PAUSED -> R.string.voice_paused
        VoiceState.ERROR -> R.string.voice_error
        VoiceState.IDLE -> R.string.voice_listening
    }
    val orb = when (v.state) {
        VoiceState.LISTENING, VoiceState.SPEECH_DETECTED, VoiceState.INTERRUPTED -> OrbState.LISTENING
        VoiceState.TRANSCRIBING, VoiceState.UNDERSTANDING -> OrbState.THINKING
        VoiceState.SPEAKING -> OrbState.SPEAKING
        VoiceState.ERROR -> OrbState.ERROR
        else -> OrbState.IDLE
    }
    Column(Modifier.fillMaxWidth().padding(Spacing.md), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        VoiceOrb(orb, if (orb == OrbState.LISTENING || orb == OrbState.SPEAKING) v.level else 0f, size = 96.dp, label = stringResource(label))
        if (orb == OrbState.LISTENING) ai.sushrut.designsystem.VoiceWaveform(v.levels, Modifier.padding(horizontal = Spacing.xl), height = 28.dp)
        Text(stringResource(label), style = Sushrut.type.titleMedium, color = c.text,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        v.heard?.let { Text("“$it”", style = Sushrut.type.bodyMedium, color = c.textMuted, maxLines = 2) }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            when (v.state) {
                VoiceState.SPEAKING -> ai.sushrut.designsystem.SushrutButton(stringResource(R.string.voice_interrupt), controller::interrupt, Modifier.weight(1f))
                VoiceState.PAUSED -> ai.sushrut.designsystem.SushrutButton(stringResource(R.string.voice_resume), controller::resume, Modifier.weight(1f))
                VoiceState.ERROR -> ai.sushrut.designsystem.SushrutButton(stringResource(R.string.voice_retry), { controller.stop(); controller.start() }, Modifier.weight(1f))
                else -> {
                    ai.sushrut.designsystem.SushrutButton(stringResource(R.string.voice_pause), controller::pause, Modifier.weight(1f),
                        tone = ai.sushrut.designsystem.ButtonTone.SECONDARY)
                    ai.sushrut.designsystem.SushrutButton(stringResource(R.string.voice_repeat), controller::repeatLast, Modifier.weight(1f),
                        tone = ai.sushrut.designsystem.ButtonTone.SECONDARY)
                }
            }
            ai.sushrut.designsystem.SushrutButton(stringResource(R.string.voice_stop), controller::stop, Modifier.weight(1f),
                tone = ai.sushrut.designsystem.ButtonTone.QUIET)
        }
    }
}

@Composable
private fun InputBar(value: String, onChange: (String) -> Unit, enabled: Boolean, onSend: () -> Unit, onMic: () -> Unit,
                     busy: Boolean = false, onStop: () -> Unit = {}) {
    val c = Sushrut.colors
    val sendLabel = stringResource(R.string.consult_send)
    val micLabel = stringResource(R.string.consult_mic)
    Row(Modifier.fillMaxWidth().padding(Spacing.md), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(c.surfaceSunken).clickable(role = Role.Button, onClick = onMic)
            .semantics { contentDescription = micLabel }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Mic, contentDescription = null, tint = c.textMuted)
        }
        Box(Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(Radius.xl)).background(c.surface)
            .border(1.dp, c.outline, RoundedCornerShape(Radius.xl)).padding(horizontal = Spacing.lg, vertical = Spacing.md),
            contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(stringResource(R.string.consult_input_hint), style = Sushrut.type.bodyLarge, color = c.textMuted)
            BasicTextField(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, maxLines = 5,
                textStyle = Sushrut.type.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { if (value.isNotBlank()) onSend() }))
        }
        if (busy) {
            // Stop the answer being written (the website's stop button)
            val stopLabel = stringResource(R.string.chat_stop)
            Box(Modifier.size(56.dp).clip(CircleShape).background(c.dangerSoft).clickable(role = Role.Button, onClick = onStop)
                .semantics { contentDescription = stopLabel }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Stop, contentDescription = null, tint = c.danger)
            }
            return@Row
        }
        val canSend = enabled && value.isNotBlank()
        Box(Modifier.size(56.dp).clip(CircleShape).background(if (canSend) c.accent else c.surfaceSunken)
            .clickable(enabled = canSend, role = Role.Button, onClick = onSend).semantics { contentDescription = sendLabel },
            contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = if (canSend) c.onAccent else c.textMuted)
        }
    }
}
