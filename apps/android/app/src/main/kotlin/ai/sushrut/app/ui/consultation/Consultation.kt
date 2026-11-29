package ai.sushrut.app.ui.consultation

import androidx.compose.material.icons.filled.Stop
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.sharedHero
import ai.sushrut.app.ui.common.sharedOrb
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.rise
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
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
    // Per-word reveal only for replies that arrive while you watch: not the ones loaded with the screen, and not
    // a reply that already streamed in as a draft (its words were revealed then)
    var seenIds by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(ui.loading) { if (!ui.loading && seenIds == null) seenIds = ui.turns.map { it.id }.toSet() }
    var streamedAt by remember { mutableStateOf(-1) }
    androidx.compose.runtime.SideEffect { if (ui.busy && ui.draft != null) streamedAt = ui.turns.size }
    val list = rememberLazyListState()
    val count = ui.turns.size + (if (ui.busy) 1 else 0) + (if (ui.summary != null) 1 else 0)
    // Re-run when a reply replaces the "checking" row too (the item count alone doesn't change then)
    LaunchedEffect(ui.turns.size, ui.busy, ui.summary) { if (count > 0) list.animateScrollToItem(count - 1) }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        // Top bar: back, the orb (flown in from Home), who you're talking to and what it's doing, SOS, more
        var menu by remember { mutableStateOf(false) }
        val status = when {
            ui.busy && ui.draft != null -> R.string.chat_status_answering
            ui.busy -> R.string.chat_status_thinking
            else -> R.string.chat_status_ready
        }
        val headOrb = when {
            voice.state == VoiceState.LISTENING || voice.state == VoiceState.SPEECH_DETECTED -> OrbState.LISTENING
            voice.state == VoiceState.SPEAKING || (ui.busy && ui.draft != null) -> OrbState.SPEAKING
            ui.busy || voice.state == VoiceState.UNDERSTANDING || voice.state == VoiceState.TRANSCRIBING -> OrbState.THINKING
            else -> OrbState.IDLE
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            BackButton(onBack)
            if (ui.turns.isNotEmpty() || ui.busy) VoiceOrb(headOrb, if (headOrb == OrbState.LISTENING) voice.level else 0f, Modifier.sharedOrb(), size = 44.dp)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.app_name), style = Sushrut.type.titleLarge, color = c.text, maxLines = 1)
                androidx.compose.animation.AnimatedContent(status, label = "status",
                    transitionSpec = { (fadeIn(tween(240)) + slideInVertically { it / 2 }) togetherWith androidx.compose.animation.fadeOut(tween(160)) }) { st ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (st == R.string.chat_status_ready) c.ok else c.iris))
                        Text(stringResource(st), style = Sushrut.type.labelMedium, color = c.textMuted)
                    }
                }
            }
            Text(stringResource(R.string.sos), style = Sushrut.type.labelLarge, color = c.danger,
                modifier = Modifier.sharedHero("hero-sos").clip(CircleShape).background(c.dangerSoft)
                    .pressable(haptic = ai.sushrut.designsystem.Haptic.ALERT, onClick = onEmergency)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm))
            Box {
                ai.sushrut.designsystem.GlassIconButton({ menu = true }, size = 42.dp) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more), tint = c.text)
                }
                androidx.compose.material3.DropdownMenu(menu, { menu = false },
                    shape = RoundedCornerShape(Radius.lg), containerColor = c.surfaceRaised) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(stringResource(R.string.nav_history), color = c.text) },
                        leadingIcon = { Icon(Icons.Filled.History, null, tint = c.accent) }, onClick = { menu = false; onHistory() })
                    if (ui.turns.isNotEmpty()) androidx.compose.material3.DropdownMenuItem(text = { Text(stringResource(R.string.chat_new), color = c.text) },
                        leadingIcon = { Icon(Icons.Filled.Add, null, tint = c.accent) }, onClick = { menu = false; onNewChat() })
                    if (ui.turns.isNotEmpty() && ui.summary == null) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.consult_end), color = c.text) },
                        leadingIcon = { Icon(Icons.Filled.TaskAlt, null, tint = c.ok) }, onClick = { menu = false; confirmEnd = true })
                }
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
                onReply = { haptics.play(ai.sushrut.designsystem.Haptic.TAP); vm.send(it) },
                animate = { i, t -> seenIds?.let { t.id !in it } == true && i != streamedAt })
            if (ui.busy) ui.draft?.let { d -> item("draft") { Bubble(d, mine = false, draft = true, animate = true) } }
            if (ui.busy && ui.draft == null) item("busy") { ThinkingBubble() }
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
    Column(Modifier.fillMaxWidth().padding(top = Spacing.md), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
        Box(Modifier.sharedOrb().clip(CircleShape).pressable(enabled = !voiceOn, haptic = ai.sushrut.designsystem.Haptic.CONFIRM, onClick = onTalk)) {
            VoiceOrb(if (voiceOn) OrbState.LISTENING else OrbState.IDLE, 0f, size = 200.dp, label = stringResource(R.string.talk_cta), halo = true)
        }
        Text(stringResource(if (voiceOn) R.string.chat_speak_now else R.string.consult_empty), style = Sushrut.type.headlineSmall,
            color = c.text, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.rise(1, "empty-title"))
        ai.sushrut.designsystem.SectionLabel(stringResource(R.string.chat_try), Modifier.rise(2, "empty-try"))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            listOf(R.string.sugg_fever, R.string.sugg_headache, R.string.sugg_stomach, R.string.sugg_cough, R.string.sugg_joint,
                R.string.sugg_diet, R.string.sugg_bp, R.string.sugg_sleep).forEachIndexed { i, id ->
                val text = stringResource(id)
                ai.sushrut.designsystem.SushrutChip(text, false, { onSuggestion(text) }, Modifier.rise(3 + i, "sugg-$id"))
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
fun LazyListScope.turnItems(turns: List<ChatTurn>, interactive: Boolean, onReply: (String) -> Unit,
                            animate: (Int, ChatTurn) -> Boolean = { _, _ -> false }) {
    var prev: TurnCards? = null
    val lastAssistant = turns.indexOfLast { it.role == "assistant" }
    turns.forEachIndexed { i, t ->
        if (t.role == "user") {
            item(t.id) { Box(Modifier.rise(key = t.id, distance = 10f)) { Bubble(t.text, mine = true) } }
        } else {
            val cards = t.cards
            val before = prev
            val isLast = i == lastAssistant
            val reveal = animate(i, t)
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
                    if (shown.isNotBlank() && !dupOfEmergency) step { Bubble(shown, mine = false, animate = reveal) }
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

/**
 * Chat bubbles in organic shapes: yours is a sage gradient pebble on the right; SushrutAI's is frosted cream on the
 * left with a small peach orb mark. Its words blur in one by one as they arrive ([animate]).
 */
@Composable
private fun Bubble(text: String, mine: Boolean, draft: Boolean = false, animate: Boolean = false) {
    val c = Sushrut.colors
    val shape = if (mine) RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl, bottomStart = Radius.xl, bottomEnd = 8.dp)
                else RoundedCornerShape(topStart = 8.dp, topEnd = Radius.xl, bottomStart = Radius.xl, bottomEnd = Radius.xl)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        if (mine) Text(text, style = Sushrut.type.bodyLarge, color = c.onAccent,
            modifier = Modifier.widthIn(max = 300.dp)
                .shadow(8.dp, shape, ambientColor = c.accent.copy(alpha = 0.3f), spotColor = c.accent.copy(alpha = 0.35f))
                .clip(shape).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(lerp(c.accent, androidx.compose.ui.graphics.Color.White, 0.14f), c.accent)))
                .padding(horizontal = Spacing.lg, vertical = Spacing.md))
        else Column(Modifier.widthIn(max = 340.dp).glass(shape, c.blush, strength = if (draft) 0.6f else 1f).padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ai.sushrut.designsystem.StreamingText(text, Sushrut.type.bodyLarge, c.text, animate = animate, boldColor = c.iris)
        }
    }
}

/** While the answer is being prepared: a breathing mini orb and a shimmering skeleton of a reply. */
@Composable
private fun ThinkingBubble() {
    val c = Sushrut.colors
    val label = stringResource(R.string.consult_thinking)
    Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite; contentDescription = label },
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        VoiceOrb(OrbState.THINKING, 0.2f, size = 40.dp)
        Column(Modifier.widthIn(max = 280.dp).fillMaxWidth()
            .glass(RoundedCornerShape(topStart = 8.dp, topEnd = Radius.xl, bottomStart = Radius.xl, bottomEnd = Radius.xl), c.blush, strength = 0.6f)
            .padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ai.sushrut.designsystem.SkeletonBlock(Modifier.fillMaxWidth(0.92f))
            ai.sushrut.designsystem.SkeletonBlock(Modifier.fillMaxWidth(0.75f))
            ai.sushrut.designsystem.SkeletonBlock(Modifier.fillMaxWidth(0.5f))
        }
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

/**
 * The composer: one frosted pill holding the mic (a soft gradient bubble), the text field and a send control that
 * springs between muted, ready (sage, scales up) and stop (coral) — every press with a haptic tick.
 */
@Composable
private fun InputBar(value: String, onChange: (String) -> Unit, enabled: Boolean, onSend: () -> Unit, onMic: () -> Unit,
                     busy: Boolean = false, onStop: () -> Unit = {}) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val sendLabel = stringResource(R.string.consult_send)
    val micLabel = stringResource(R.string.consult_mic)
    val stopLabel = stringResource(R.string.chat_stop)
    val canSend = enabled && value.isNotBlank()
    val mode = when { busy -> 2; canSend -> 1; else -> 0 }
    val bg by androidx.compose.animation.animateColorAsState(when (mode) { 2 -> c.dangerSoft; 1 -> c.accent; else -> c.surfaceSunken }, m.stateSpring(), label = "sendBg")
    val fg by androidx.compose.animation.animateColorAsState(when (mode) { 2 -> c.danger; 1 -> c.onAccent; else -> c.textMuted }, m.stateSpring(), label = "sendFg")
    val sc by androidx.compose.animation.core.animateFloatAsState(if (mode == 1) 1f else 0.9f, m.pressSpring(), label = "sendScale")
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm)
        .glass(RoundedCornerShape(Radius.xxl)).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Box(Modifier.size(48.dp).clip(CircleShape)
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(c.blush, c.sage)))
            .pressable(haptic = ai.sushrut.designsystem.Haptic.CONFIRM, onClick = onMic).semantics { contentDescription = micLabel },
            contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Mic, contentDescription = null, tint = c.text)
        }
        Box(Modifier.weight(1f).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(stringResource(R.string.consult_input_hint), style = Sushrut.type.bodyLarge, color = c.textMuted, maxLines = 1)
            BasicTextField(value, onChange, Modifier.fillMaxWidth(), enabled = enabled, maxLines = 5,
                textStyle = Sushrut.type.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { if (value.isNotBlank()) onSend() }))
        }
        Box(Modifier.size(48.dp).graphicsLayer { scaleX = sc; scaleY = sc }.clip(CircleShape).background(bg)
            .pressable(enabled = mode != 0, onClick = if (mode == 2) onStop else onSend)
            .semantics { contentDescription = if (mode == 2) stopLabel else sendLabel }, contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedContent(mode == 2, label = "sendIcon",
                transitionSpec = { (fadeIn(tween(180)) + androidx.compose.animation.scaleIn(initialScale = 0.6f)) togetherWith androidx.compose.animation.fadeOut(tween(120)) }) { stop ->
                Icon(if (stop) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = fg)
            }
        }
    }
}
