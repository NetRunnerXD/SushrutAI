package ai.sushrut.app.ui.consultation

import androidx.compose.foundation.layout.wrapContentWidth
import ai.sushrut.app.R
import ai.sushrut.app.ui.common.BackButton
import ai.sushrut.app.ui.common.ConfirmDialog
import ai.sushrut.app.ui.common.sharedHero
import ai.sushrut.app.ui.common.sharedOrb
import ai.sushrut.app.voice.LiveCards
import ai.sushrut.app.voice.VoiceController
import ai.sushrut.app.voice.VoiceUi
import ai.sushrut.clinical.data.ClassificationData
import ai.sushrut.conversation.ChatTurn
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.conversation.TurnCards
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutChip
import ai.sushrut.designsystem.StreamingText
import ai.sushrut.designsystem.VoiceOrb
import ai.sushrut.designsystem.VoiceWaveform
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.rememberHaptics
import ai.sushrut.designsystem.rise
import ai.sushrut.voice.VoiceState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.draw.shadow
import androidx.compose.material.icons.filled.KeyboardArrowDown
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/*
 * The consultation, redesigned as a focused conversation canvas:
 *  - a sticky context header (orb, live status, SOS) with a stage hairline and a Care board rail that sums up
 *    what has been worked out so far (tap it for the full board);
 *  - a bottom-anchored stream: your words, then each answer as short "ink" text with Tell me more, and the
 *    insight cards it brings, born one by one from the answer's thread as they become known;
 *  - older answers fold their cards into chips that open in place;
 *  - a smart dock above the composer holding the next question and its one-tap answers;
 *  - a composer that morphs mic → send → stop, with photo and answer settings one tap away;
 *  - Live talk: the composer becomes a caption dock showing both sides word by word, the orb following real audio.
 */

private const val CT_USER = 1
private const val CT_ANSWER = 2
private const val CT_PAST = 3
private const val CT_OTHER = 4

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConsultationScreen(onBack: () -> Unit, onEmergency: () -> Unit, onNewChat: () -> Unit = {}, onHistory: () -> Unit = {},
                       onPhoto: () -> Unit = {}, vm: ConsultationViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val voice by vm.voice.ui.collectAsStateWithLifecycle()
    val meter = vm.voice.meter
    var input by rememberSaveable { mutableStateOf("") }
    var confirmEnd by remember { mutableStateOf(false) }
    var board by rememberSaveable { mutableStateOf(false) }
    var tune by rememberSaveable { mutableStateOf(false) }
    val ctx = LocalContext.current
    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted -> if (granted) vm.voice.start() }
    val startVoice: () -> Unit = remember(vm) {
        {
            if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) vm.voice.start()
            else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    val haptics = rememberHaptics()
    val send: (String) -> Unit = remember(vm) { { t -> haptics.play(Haptic.TAP); vm.send(t) } }
    val actions = remember(vm) { CardActions(ask = send, emergency = onEmergency) }

    // Haptics: a tick when the answer lands, a distinct alert for an emergency, a confirm when voice starts
    val lastReply = ui.turns.lastOrNull { it.role == "assistant" }
    var hapticFor by rememberSaveable { mutableStateOf(lastReply?.id) }
    LaunchedEffect(lastReply?.id) {
        val r = lastReply ?: return@LaunchedEffect
        if (r.id != hapticFor) {
            hapticFor = r.id
            haptics.play(if (r.cards?.emergency?.kind == "emergency") Haptic.ALERT else Haptic.REPLY)
        }
    }
    LaunchedEffect(voice.state) {
        if (voice.state == VoiceState.INTERRUPTED || voice.state == VoiceState.LISTENING && voice.heard == null && !meter.hasSamples)
            haptics.play(Haptic.CONFIRM)
    }
    // Voice first: a new consultation starts listening as soon as it opens (once; typing stays one tap away)
    var autoStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(ui.loading) {
        if (!ui.loading && !autoStarted && ui.turns.isEmpty() && ui.summary == null) { autoStarted = true; startVoice() }
    }
    DisposableEffect(Unit) { onDispose { vm.voice.stop() } }

    // Answers that arrive while you watch are revealed; the ones loaded with the screen show at once
    var seenIds by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(ui.loading) { if (!ui.loading && seenIds == null) seenIds = ui.turns.map { it.id }.toSet() }
    // Which cards are open, per turn and kind; the newest answer opens its lead card
    val open = remember { mutableStateMapOf<String, Boolean>() }

    val voiceOn = voice.state != VoiceState.IDLE
    val boardCards = remember(ui.turns, ui.draftCards, ui.livePreview) { boardOf(ui.turns, ui.draftCards ?: ui.livePreview) }
    val status = when {
        voice.state == VoiceState.LISTENING || voice.state == VoiceState.SPEECH_DETECTED -> R.string.chat_status_listening
        voice.state == VoiceState.SPEAKING -> R.string.chat_status_speaking
        ui.busy && ui.draft != null -> R.string.chat_status_answering
        ui.busy || voice.state == VoiceState.UNDERSTANDING || voice.state == VoiceState.TRANSCRIBING -> R.string.chat_status_thinking
        else -> R.string.chat_status_ready
    }
    val headOrb = when (status) {
        R.string.chat_status_listening -> OrbState.LISTENING
        R.string.chat_status_speaking, R.string.chat_status_answering -> OrbState.SPEAKING
        R.string.chat_status_thinking -> OrbState.THINKING
        else -> OrbState.IDLE
    }
    // Live: the interview's next question stays in the dock while you talk (to be answered aloud)
    val liveQ = voice.liveQuestion?.takeIf { voice.live && voiceOn && ui.summary == null }
        ?.let { ai.sushrut.conversation.QuestionCard(null, it, "free") }
    val question = ui.turns.lastOrNull()?.takeIf { it.role == "assistant" }?.cards?.question
        ?.takeIf { ui.summary == null && !ui.busy && !voiceOn } ?: liveQ

    Column(Modifier.fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = ai.sushrut.designsystem.ContentMaxWidth).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        // One orb carries the shared element at a time: the big empty-state orb while it is on screen, else the header's
        // (both at once, under the same key, made the orb glitch as the live talk opened)
        val emptyShown = ui.turns.isEmpty() && !ui.loading && !ui.busy && !(voice.live && (voice.liveUser.isNotBlank() || voice.liveReply.isNotBlank()))
        ChatHeader(status, headOrb, { meter.level }, showOrb = !emptyShown && (ui.turns.isNotEmpty() || ui.busy || voiceOn), onBack = onBack,
            onEmergency = onEmergency, onHistory = onHistory, onNewChat = onNewChat.takeIf { ui.turns.isNotEmpty() },
            onEnd = { confirmEnd = true }.takeIf { ui.turns.isNotEmpty() && ui.summary == null })
        StageLine(boardCards, ui.language)
        if (boardCards != null) CareRail(boardCards, onOpen = { haptics.play(Haptic.TAP); board = true })

        val list = rememberLazyListState()
        // Follow the conversation: stay pinned to the newest content while you are near it; once you scroll up to
        // read, nothing moves and a "Latest" pill offers the way back.
        var follow by remember { mutableStateOf(true) }
        val nearBottom by remember { derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < 160 } }
        LaunchedEffect(list) {
            snapshotFlow { nearBottom to list.isScrollInProgress }.collect { (near, scrolling) ->
                if (near) follow = true else if (scrolling && list.lastScrolledForward) follow = false   // reverse layout: forward = up, into older turns
            }
        }
        val boardBefore = remember(ui.turns) { boardOf(ui.turns) }
        val liveCards = remember(ui.livePreview, voice.liveCards) { mergeLive(ui.livePreview, voice.liveCards) }
        val liveRow = voice.liveId?.takeIf { voice.live && (voice.liveUser.isNotBlank() || voice.liveReply.isNotBlank()) }
            ?.let { LiveRow(it, voice.liveUser, voice.liveReply.ifBlank { null }, liveCards) }
        // Anything new at the bottom (a sent message, the pending answer, live captions, the final turn, the summary)
        val head = listOfNotNull(ui.summary?.let { "summary" }, liveRow?.id,
            ui.draftId.takeIf { ui.busy }, ui.turns.lastOrNull()?.id).joinToString()
        val growth = (ui.draft?.length ?: 0) / 40 + (ui.draftCards?.let { cardKinds(it, null).size } ?: 0) + voice.liveReply.length / 40 + open.size
        LaunchedEffect(head) { if (follow && ui.turns.isNotEmpty()) list.animateScrollToItem(0) }
        LaunchedEffect(growth) { if (follow && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset > 0) list.animateScrollToItem(0) }
        val imeShown = WindowInsets.isImeVisible
        LaunchedEffect(imeShown) { if (imeShown && follow) list.animateScrollToItem(0) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = list, reverseLayout = true, modifier = Modifier.fillMaxSize().fadingEdges(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, top = Spacing.lg, bottom = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md, Alignment.Bottom),
        ) {
            // reverse layout: the newest item first, so the stream stays pinned to the bottom while it grows
            ui.summary?.let { s -> item("summary", CT_OTHER) { SummaryCardView(s, onDone = onBack) } }
            if (ui.busy) {
                val id = ui.draftId ?: "pending"
                item(id, CT_ANSWER) {
                    AnswerBlock(id, text = ui.draft, cards = ui.draftCards, before = boardBefore, writing = true, reveal = true,
                        open = open, actions = actions, provider = null)
                }
            }
            streamItems(ui.turns, open, actions, revealFor = { t -> seenIds?.let { t.id !in it } == true }, latestIsLive = !ui.busy,
                live = liveRow)
            if (emptyShown) item("empty", CT_OTHER) {
                EmptyState(voiceOn = voiceOn, orb = if (voiceOn) headOrb else OrbState.IDLE, level = { meter.level }, onTalk = startVoice, onSuggestion = send,
                    modifier = Modifier.fillParentMaxHeight().animateItem(fadeInSpec = tween(220), fadeOutSpec = tween(200)))
            }
        }
        val scope = rememberCoroutineScope()
        androidx.compose.animation.AnimatedVisibility(!nearBottom && ui.turns.isNotEmpty(), Modifier.align(Alignment.BottomCenter).padding(bottom = Spacing.md),
            enter = fadeIn(tween(160)) + scaleIn(spring(dampingRatio = 0.6f, stiffness = 500f), initialScale = 0.7f),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.8f)) {
            Row(Modifier.heightIn(min = 40.dp).shadow(10.dp, CircleShape).clip(CircleShape).background(Sushrut.colors.surfaceRaised)
                .pressable(haptic = Haptic.TAP) { follow = true; scope.launch { list.animateScrollToItem(0) } }.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.KeyboardArrowDown, null, tint = Sushrut.colors.accent, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.chat_jump_latest), style = Sushrut.type.labelMedium, color = Sushrut.colors.text)
            }
        }
        }

        voice.message?.let { Text(it, style = Sushrut.type.bodySmall, color = Sushrut.colors.warn, modifier = Modifier.padding(horizontal = Spacing.xl, vertical = 4.dp)) }
        if (ui.summary == null) {
            val focus = remember { FocusRequester() }
            var shownQ by remember { mutableStateOf(question) }
            if (question != null) shownQ = question
            AnimatedVisibility(question != null,
                enter = expandVertically(spring(dampingRatio = 0.8f, stiffness = 380f), expandFrom = Alignment.Bottom) + fadeIn(),
                exit = shrinkVertically(spring(stiffness = 600f), shrinkTowards = Alignment.Bottom) + fadeOut(tween(120))) {
                shownQ?.let { q -> QuestionDock(q, onReply = send, onType = { runCatching { focus.requestFocus() } }, spoken = q.key == null && q.quickReplies.isEmpty() && voiceOn) }
            }
            AnimatedContent(voiceOn, label = "composer", transitionSpec = {
                (fadeIn(tween(220, 80)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = 360f)) { it / 3 }) togetherWith
                    (fadeOut(tween(120)) + slideOutVertically(tween(180)) { it / 4 }) using SizeTransform(clip = false)
            }) { on ->
                if (on) VoiceDock(voice, { meter.level }, { meter.levels }, remember(vm.voice) { VoiceDockActions(vm.voice::interrupt, vm.voice::resume, { vm.voice.stop(); vm.voice.start() }, vm.voice::pause, vm.voice::stop) })
                else Composer(input, { input = it }, enabled = !ui.loading, busy = ui.busy, focus = focus,
                    onSend = { send(input); input = "" }, onMic = startVoice, onStop = vm::stopAnswer,
                    onPhoto = onPhoto, onTune = { tune = true })
            }
        }
    }
    if (board && boardCards != null) {
        ModalBottomSheet({ board = false }, sheetState = rememberModalBottomSheetState(),
            containerColor = Sushrut.colors.background, shape = RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl)) {
            CareBoard(boardCards, actions, onEnd = { board = false; confirmEnd = true }.takeIf { ui.turns.isNotEmpty() && ui.summary == null })
        }
    }
    if (tune) {
        ModalBottomSheet({ tune = false }, containerColor = Sushrut.colors.background, shape = RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl)) {
            TuneSheet(ui, vm)
        }
    }
    if (confirmEnd) ConfirmDialog(stringResource(R.string.end_confirm_title), stringResource(R.string.end_confirm_body),
        stringResource(R.string.consult_end), { confirmEnd = false; vm.end() }, { confirmEnd = false })
}

/** Soft fades where the stream meets the header and the dock (one offscreen layer for the whole list). */
private fun Modifier.fadingEdges(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val f = 18.dp.toPx()
        drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), 0f, f), blendMode = BlendMode.DstOut)
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), size.height - f, size.height), blendMode = BlendMode.DstOut)
    }

// ---------------------------------------------------------------- header

@Composable
internal fun ChatHeader(status: Int, orb: OrbState, level: () -> Float, showOrb: Boolean, onBack: () -> Unit, onEmergency: () -> Unit,
                       onHistory: () -> Unit, onNewChat: (() -> Unit)?, onEnd: (() -> Unit)?) {
    val c = Sushrut.colors
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = Spacing.md, end = Spacing.sm, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        BackButton(onBack)
        androidx.compose.animation.AnimatedVisibility(showOrb, enter = fadeIn(tween(200)) + scaleIn(spring(dampingRatio = 0.7f, stiffness = 420f), initialScale = 0.6f),
            exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.7f)) {
            VoiceOrb(orb, level, Modifier.sharedOrb(), size = 40.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.app_name), style = Sushrut.type.titleLarge, color = c.text, maxLines = 1)
            AnimatedContent(status, label = "status", transitionSpec = {
                (fadeIn(tween(220)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = 500f)) { it / 2 }) togetherWith fadeOut(tween(120))
            }) { st ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (st == R.string.chat_status_ready) c.ok else c.iris))
                    Text(stringResource(st), style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 1)
                }
            }
        }
        Text(stringResource(R.string.sos), style = Sushrut.type.labelMedium, color = c.danger,
            modifier = Modifier.sharedHero("hero-sos").heightIn(min = 40.dp).clip(CircleShape).background(c.dangerSoft)
                .pressable(haptic = Haptic.ALERT, onClick = onEmergency).padding(horizontal = 14.dp, vertical = 10.dp))
        Box {
            Box(Modifier.size(44.dp).clip(CircleShape).pressable(onClick = { menu = true }), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more), tint = c.text)
            }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(Radius.lg), containerColor = c.surfaceRaised) {
                DropdownMenuItem(text = { Text(stringResource(R.string.nav_history), color = c.text) },
                    leadingIcon = { Icon(Icons.Filled.History, null, tint = c.accent) }, onClick = { menu = false; onHistory() })
                onNewChat?.let { f -> DropdownMenuItem(text = { Text(stringResource(R.string.chat_new), color = c.text) },
                    leadingIcon = { Icon(Icons.Filled.Add, null, tint = c.accent) }, onClick = { menu = false; f() }) }
                onEnd?.let { f -> DropdownMenuItem(text = { Text(stringResource(R.string.consult_end), color = c.text) },
                    leadingIcon = { Icon(Icons.Filled.TaskAlt, null, tint = c.ok) }, onClick = { menu = false; f() }) }
            }
        }
    }
}

/** The consultation's stages as a segmented hairline: done in sage, the current one half-lit and springing along. */
@Composable
private fun StageLine(cards: TurnCards?, lang: String) {
    val visited = cards?.stagesVisited.orEmpty()
    if (visited.isEmpty()) return
    val c = Sushrut.colors
    val labelLang = if (lang in setOf("en", "bn", "hi")) lang else "en"
    val active = cards?.activeStage
    val label = stringResource(R.string.chat_stage, ClassificationData.STAGE_LABELS[active]?.get(labelLang) ?: active.orEmpty())
    val segs = visited.size + 1
    val activeIndex = visited.indexOf(active).let { if (it < 0) visited.size - 1 else it }
    val pS = androidx.compose.animation.core.animateFloatAsState(activeIndex.toFloat(), Sushrut.motion.gentleSpring(), label = "stage")
    Box(Modifier.fillMaxWidth().padding(horizontal = Spacing.xl).height(3.dp).semantics { contentDescription = label }
        .drawBehind {
            val p = pS.value
            val gap = 4.dp.toPx(); val w = (size.width - gap * (segs - 1)) / segs
            val r = CornerRadius(size.height)
            for (i in 0 until segs) {
                val x = i * (w + gap)
                drawRoundRect(c.outline, Offset(x, 0f), Size(w, size.height), r)
                val lit = when { i < p - 0.01f -> 1f; i <= p + 0.99f -> 0.55f * (1f - (i - p).coerceIn(0f, 1f)); else -> 0f }
                if (lit > 0f) drawRoundRect(c.accent, Offset(x, 0f), Size(w * lit, size.height), r)
            }
        })
}

/** What has been worked out so far, as pills; tap any for the Care board. */
@Composable
private fun CareRail(cards: TurnCards, onOpen: () -> Unit) {
    val c = Sushrut.colors
    val testsLabel = stringResource(R.string.card_n_tests, cards.tests.size)
    val pills = buildList {
        cards.symptoms.take(3).forEach { add(Triple(c.accent, it.label, it.detail)) }
        cards.conditions.firstOrNull()?.let { add(Triple(c.iris, it.name, null)) }
        cards.doctor?.let { add(Triple(c.info, it.doctorTitle.ifBlank { it.title }, null)) }
        if (cards.tests.isNotEmpty()) add(Triple(c.warn, testsLabel, null))
    }.distinctBy { it.second }
    LazyRow(Modifier.fillMaxWidth().padding(top = Spacing.sm), contentPadding = PaddingValues(horizontal = Spacing.lg),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        item("board") {
            Row(Modifier.height(36.dp).clip(CircleShape).background(c.text).pressable(onClick = onOpen).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Dashboard, null, tint = c.background, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.chat_care_board), style = Sushrut.type.labelMedium, color = c.background)
            }
        }
        items(pills, key = { it.second }) { (accent, label, detail) ->
            Row(Modifier.animateItem().height(36.dp).glass(CircleShape).pressable(onClick = onOpen).padding(start = 10.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                Text(label, style = Sushrut.type.labelMedium, color = c.text, maxLines = 1)
                detail?.let { Text(it, style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 1) }
            }
        }
    }
}

// ---------------------------------------------------------------- stream

/**
 * The conversation, newest first for the reverse-layout chat ([reversed]); History shows it in reading order.
 * The latest answer shows its cards; older answers fold theirs into chips.
 */
/** A live exchange still being spoken; [id] is the exchange id its saved turns will reuse. */
class LiveRow(val id: String, val user: String, val reply: String?, val cards: TurnCards?)

fun LazyListScope.streamItems(turns: List<ChatTurn>, open: MutableMap<String, Boolean>, actions: CardActions,
                              revealFor: (ChatTurn) -> Boolean = { false }, latestIsLive: Boolean = true, reversed: Boolean = true,
                              live: LiveRow? = null) {
    val lastAssistant = turns.indexOfLast { it.role == "assistant" }
    // What was already on screen before each answer: the latest of every card so far (not only the previous answer's),
    // so a doctor or test told once is never shown again unless it changes
    val prevCards = arrayOfNulls<TurnCards>(turns.size)
    var prev: TurnCards? = null
    turns.forEachIndexed { i, t -> prevCards[i] = prev; if (t.role == "assistant" && t.cards != null) prev = ai.sushrut.conversation.CardDiff.board(prev, t.cards) }
    // The live exchange goes through the very same item calls as its saved turns (same keys, same call site), so when it
    // is saved the items keep their state: no flash, no re-reveal, the answer's orb doesn't restart
    val row = live?.takeIf { l -> turns.none { it.id == liveReplyId(l.id) || it.id == liveUserId(l.id) } }
    if (reversed && row != null) {
        if (row.reply != null || row.cards != null) answerItem(liveReplyId(row.id), row.reply, row.cards, prev, writing = true, reveal = true, open, actions, "live")
        if (row.user.isNotBlank()) userItem(liveUserId(row.id), row.user, live = true)
    }
    val order = if (reversed) turns.indices.reversed() else turns.indices
    for (i in order) {
        val t = turns[i]
        if (t.role == "user") userItem(t.id, t.text, live = false)
        else if (i == lastAssistant && latestIsLive)
            answerItem(t.id, t.text, t.cards, prevCards[i], writing = false, reveal = revealFor(t), open, actions, t.cards?.answeredBy)
        else item(t.id, CT_PAST) { PastAnswer(t, prevCards[i], open, actions) }
    }
}

private fun LazyListScope.userItem(id: String, text: String, live: Boolean) =
    item(id, CT_USER) { UserBubble(text, Modifier.rise(key = id, distance = 10f), live = live) }

private fun LazyListScope.answerItem(id: String, text: String?, cards: TurnCards?, before: TurnCards?, writing: Boolean, reveal: Boolean,
                                     open: MutableMap<String, Boolean>, actions: CardActions, provider: String?) =
    item(id, CT_ANSWER) { AnswerBlock(id, text, cards, before, writing, reveal, open, actions, provider) }

/** History: the same stream in reading order. */
fun LazyListScope.turnItems(turns: List<ChatTurn>, interactive: Boolean, onReply: (String) -> Unit,
                            animate: (Int, ChatTurn) -> Boolean = { _, _ -> false }) {
    streamItems(turns, historyOpen, CardActions(ask = onReply), reversed = false)
}

private val historyOpen = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()

/** The question is shown in the dock, so the answer doesn't repeat it. */
private fun visibleText(text: String?, cards: TurnCards?): String {
    val t = text?.trimEnd().orEmpty()
    val q = cards?.question?.text
    val shown = if (q != null && t.endsWith(q)) t.removeSuffix(q).trimEnd() else t
    val dupOfEmergency = cards?.emergency?.messages?.joinToString(" ")?.trim() == shown.trim()
    return if (dupOfEmergency) "" else shown
}

@Composable
private fun UserBubble(text: String, modifier: Modifier = Modifier, live: Boolean = false) {
    val c = Sushrut.colors
    val shape = RoundedCornerShape(topStart = Radius.xl, topEnd = Radius.xl, bottomStart = Radius.xl, bottomEnd = 8.dp)
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Box(Modifier.widthIn(max = (maxWidth * 0.82f).coerceAtMost(520.dp)).clip(shape)
            .background(Brush.linearGradient(listOf(c.accent.copy(alpha = if (live) 0.7f else 0.86f), c.accent)))
            .padding(horizontal = Spacing.lg, vertical = 11.dp)) {
            if (live) StreamingText(text, Sushrut.type.bodyLarge, c.onAccent, animate = true, nib = c.onAccent.copy(alpha = 0.8f))
            else Text(text, style = Sushrut.type.bodyLarge, color = c.onAccent)
        }
    }
}

/** Who is answering: a small orb mark (alive only while it writes) and the engine that wrote it. */
@Composable
private fun AnswerMark(writing: Boolean, provider: String?) {
    val c = Sushrut.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (writing) VoiceOrb(OrbState.THINKING, 0f, size = 28.dp)
        else Box(Modifier.size(28.dp).padding(4.dp).clip(CircleShape)
            .background(Brush.radialGradient(listOf(c.blush, c.sage.copy(alpha = 0.8f), c.lilac.copy(alpha = 0.6f)))))
        Text(stringResource(R.string.app_name), style = Sushrut.type.labelMedium, color = c.text)
        val engine = when (provider) { "firebase" -> "Gemini"; "live" -> "Gemini Live"; "server" -> "Sushrut AI server"; else -> null }
        engine?.let {
            Text(it, style = Sushrut.type.bodySmall, color = c.accent,
                modifier = Modifier.clip(CircleShape).background(c.accentSoft).padding(horizontal = 8.dp, vertical = 1.dp))
        }
    }
}

/**
 * One answer: short ink text (+ Tell me more / Copy), then its cards threaded underneath, born one by one as they
 * become known. While [writing], cards update in place (keyed by kind) and new ones join the thread.
 */
@Composable
private fun AnswerBlock(id: String, text: String?, cards: TurnCards?, before: TurnCards?, writing: Boolean, reveal: Boolean,
                        open: MutableMap<String, Boolean>, actions: CardActions, provider: String?) {
    val c = Sushrut.colors
    val shown = visibleText(text, cards)
    val kinds = cardKinds(cards, before)
    val updated = remember(cards, before) { updatedKinds(kinds, cards, before) }
    val lead = when { Kinds.EMERGENCY in kinds -> Kinds.EMERGENCY; Kinds.DOCTOR in kinds -> Kinds.DOCTOR; else -> kinds.firstOrNull() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AnswerMark(writing, provider)
        if (shown.isNotBlank()) StreamingText(shown, Sushrut.type.bodyLarge, c.text, Modifier.padding(horizontal = 2.dp),
            animate = reveal, boldColor = c.iris)
        else if (writing) WritingShimmer()
        cards?.aiNote?.let { Text(it, style = Sushrut.type.bodySmall, color = c.textMuted, modifier = Modifier.padding(horizontal = 2.dp)) }
        if (!writing && shown.isNotBlank()) AnswerTools(id, shown, cards?.more)
        if (kinds.isNotEmpty() && cards != null) CardThread {
            kinds.forEachIndexed { i, k ->
                val key = "$id:$k"
                androidx.compose.runtime.key(k) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (k in updated) UpdatedMark(key)
                        InsightCard(k, cards, expanded = open[key] ?: (k == lead), onToggle = { open[key] = !(open[key] ?: (k == lead)) },
                            actions = actions, modifier = Modifier.born(key, i), glow = if (writing && k == kinds.last()) 0.5f else 0f)
                    }
                }
            }
        }
    }
}

/** "Updated": a changed doctor or tests card is marked with a dot that pulses twice, then rests. */
@Composable
private fun UpdatedMark(key: String) {
    val c = Sushrut.colors
    val reduced = Sushrut.motion.reduced
    val pulse = remember(key) { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(key) {
        if (!reduced) repeat(2) { pulse.animateTo(1f, tween(420)); pulse.animateTo(0.35f, tween(420)) }
        pulse.animateTo(1f, tween(300))
    }
    Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).graphicsLayer { val v = pulse.value; alpha = v; scaleX = 0.7f + 0.5f * v; scaleY = 0.7f + 0.5f * v }
            .clip(CircleShape).background(c.accent))
        Text(stringResource(R.string.chat_card_updated), style = Sushrut.type.labelMedium, color = c.accent)
    }
}

/** The cards' thread: a soft peach-to-sage line on the left that each card hangs from. */
@Composable
private fun CardThread(content: @Composable () -> Unit) {
    val c = Sushrut.colors
    Column(Modifier.fillMaxWidth().padding(start = 14.dp).drawBehind {
        val x = -8.dp.toPx()
        drawLine(Brush.verticalGradient(listOf(c.blush, c.sage.copy(alpha = 0.5f))), Offset(x, 0f), Offset(x, (size.height - 24.dp.toPx()).coerceAtLeast(0f)),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    }, verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/** Tell me more (the fuller explanation, opened in place) and Copy. */
@Composable
private fun AnswerTools(id: String, text: String, more: String?) {
    val c = Sushrut.colors
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    val copied = stringResource(R.string.chat_copied)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimatedVisibility(expanded && more != null,
            enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 380f)) + fadeIn(tween(200, 80)),
            exit = shrinkVertically(spring(stiffness = 600f)) + fadeOut(tween(120))) {
            more?.let { Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.md)).background(c.surfaceSunken.copy(alpha = 0.6f)).padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StreamingText(it, Sushrut.type.bodyMedium, c.text, animate = true, boldColor = c.iris)
                Text(stringResource(R.string.chat_more_note), style = Sushrut.type.bodySmall, color = c.textMuted)
            } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (more != null) {
                val turn by animateFloatAsState(if (expanded) 180f else 0f, spring(dampingRatio = 0.55f, stiffness = 420f), label = "more")
                Row(Modifier.heightIn(min = 36.dp).clip(CircleShape).background(c.accentSoft).pressable { expanded = !expanded }
                    .padding(start = 14.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (expanded) R.string.chat_show_less else R.string.chat_tell_more), style = Sushrut.type.labelMedium, color = c.accent)
                    Icon(Icons.Filled.ExpandMore, null, tint = c.accent, modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = turn })
                }
            }
            Row(Modifier.heightIn(min = 36.dp).clip(CircleShape).background(c.surfaceSunken.copy(alpha = 0.7f))
                .pressable { clip.setText(AnnotatedString(text.replace("**", ""))); android.widget.Toast.makeText(ctx, copied, android.widget.Toast.LENGTH_SHORT).show() }
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.ContentCopy, null, tint = c.textMuted, modifier = Modifier.size(15.dp))
                Text(stringResource(R.string.chat_copy), style = Sushrut.type.labelMedium, color = c.textMuted)
            }
        }
    }
}

/** Before the first words: soft shimmering lines. */
@Composable
private fun WritingShimmer() {
    val label = stringResource(R.string.consult_thinking)
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite; contentDescription = label }.padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        ai.sushrut.designsystem.SkeletonBlock(Modifier.fillMaxWidth(0.9f))
        ai.sushrut.designsystem.SkeletonBlock(Modifier.fillMaxWidth(0.7f))
    }
}

/** An earlier answer: muted text and its cards as chips; a chip opens that card right there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PastAnswer(t: ChatTurn, before: TurnCards?, open: MutableMap<String, Boolean>, actions: CardActions) {
    val c = Sushrut.colors
    val shown = visibleText(t.text, t.cards)
    val kinds = cardKinds(t.cards, before)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (shown.isNotBlank()) Text(ai.sushrut.designsystem.boldAnnotated(shown, c.iris), style = Sushrut.type.bodyMedium, color = c.textMuted,
            modifier = Modifier.padding(horizontal = 2.dp))
        t.cards?.question?.let { q -> Text(q.text, style = Sushrut.type.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = c.textMuted,
            modifier = Modifier.padding(horizontal = 2.dp)) }
        val cards = t.cards
        if (kinds.isNotEmpty() && cards != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                kinds.forEach { k ->
                    val key = "${t.id}:$k"
                    val on = open[key] == true
                    val bg by animateColorAsState(if (on) c.accentSoft else c.surfaceSunken.copy(alpha = 0.8f), Sushrut.motion.stateSpring(), label = "chip")
                    Row(Modifier.heightIn(min = 32.dp).clip(CircleShape).background(bg).pressable { open[key] = !on }.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(kindColor(k)))
                        Text(kindLabel(k, cards), style = Sushrut.type.bodySmall, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 200.dp))
                    }
                }
            }
            kinds.filter { open["${t.id}:$it"] == true }.forEach { k ->
                androidx.compose.runtime.key(k) {
                    val key = "${t.id}:$k"
                    InsightCard(k, cards, expanded = true, onToggle = { open[key] = false }, actions = actions, modifier = Modifier.born("past-$key", 0))
                }
            }
        }
    }
}

@Composable
private fun kindColor(kind: String): Color {
    val c = Sushrut.colors
    return when (kind) {
        Kinds.EMERGENCY -> c.danger; Kinds.SYMPTOMS -> c.accent; Kinds.CONDITIONS -> c.iris
        Kinds.DOCTOR -> c.info; Kinds.TESTS -> c.warn; Kinds.PLAN, Kinds.CARE -> c.ok; else -> c.textMuted
    }
}

@Composable
private fun kindLabel(kind: String, cards: TurnCards): String = when (kind) {
    Kinds.SYMPTOMS -> cards.symptoms.joinToString(", ") { it.label }
    Kinds.CONDITIONS -> cards.conditions.firstOrNull()?.name ?: stringResource(R.string.card_conditions)
    Kinds.DOCTOR -> cards.doctor?.let { doctorName(it) } ?: stringResource(R.string.card_doctor)
    Kinds.TESTS -> stringResource(R.string.card_n_tests, cards.tests.size)
    Kinds.EMERGENCY -> stringResource(R.string.card_emergency)
    Kinds.CARE -> stringResource(R.string.card_self_care)
    Kinds.PLAN -> stringResource(R.string.card_care_plan)
    else -> stringResource(R.string.card_sources)
}

private fun mergeLive(preview: TurnCards?, live: LiveCards?): TurnCards? {
    if (preview == null && live == null) return null
    val base = preview ?: TurnCards()
    if (live == null) return base
    return base.copy(conditions = live.conditions.map { ConditionDto(it) }, selfCare = live.selfCare, watchFor = live.watchFor)
}

// ---------------------------------------------------------------- empty, dock, composer

/** Voice first: an orb to talk, then things to tap or say. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyState(voiceOn: Boolean, orb: OrbState, level: () -> Float, onTalk: () -> Unit, onSuggestion: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    Column(modifier.fillMaxWidth().padding(vertical = Spacing.lg), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.lg, Alignment.CenterVertically)) {
        Box(Modifier.sharedOrb().clip(CircleShape).pressable(enabled = !voiceOn, haptic = Haptic.CONFIRM, onClick = onTalk)) {
            VoiceOrb(orb, level, size = 168.dp, label = stringResource(R.string.talk_cta), halo = true)
        }
        Text(stringResource(if (voiceOn) R.string.chat_speak_now else R.string.consult_empty), style = Sushrut.type.headlineSmall,
            color = c.text, textAlign = TextAlign.Center, modifier = Modifier.rise(1, "empty-title").padding(horizontal = Spacing.lg))
        SectionLabel(stringResource(R.string.chat_try), Modifier.rise(2, "empty-try").padding(horizontal = Spacing.lg))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            listOf(R.string.sugg_fever, R.string.sugg_headache, R.string.sugg_stomach, R.string.sugg_cough, R.string.sugg_joint,
                R.string.sugg_diet, R.string.sugg_bp, R.string.sugg_sleep).forEachIndexed { i, id ->
                val text = stringResource(id)
                SushrutChip(text, false, { onSuggestion(text) }, Modifier.rise(3 + i, "sugg-$id"))
            }
        }
    }
}

/** The next question sits above the composer with its one-tap answers (and a keyboard to type one). */
@Composable
private fun QuestionDock(q: ai.sushrut.conversation.QuestionCard, onReply: (String) -> Unit, onType: () -> Unit, spoken: Boolean = false) {
    val c = Sushrut.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.md).padding(top = Spacing.xs)
        .glass(RoundedCornerShape(Radius.lg + 2.dp), c.accent, glow = 0.35f).padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.chat_next_question).uppercase(), style = Sushrut.type.labelSmall, color = c.accent)
        AnimatedContent(q.text, label = "q", transitionSpec = {
            (fadeIn(tween(220, 60)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = 420f)) { it / 2 }) togetherWith fadeOut(tween(100))
        }) { text -> Text(text, style = Sushrut.type.titleLarge.copy(fontSize = Sushrut.type.titleMedium.fontSize, lineHeight = Sushrut.type.titleMedium.lineHeight), color = c.text) }
        q.reason?.let { Text(stringResource(R.string.card_why_asking, it), style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 2) }
        if (spoken) { Text(stringResource(R.string.chat_answer_aloud), style = Sushrut.type.bodySmall, color = c.textMuted); return@Column }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
            items(q.quickReplies, key = { it }) { r -> SushrutChip(r, false, { onReply(r) }) }
            item("type") {
                val label = stringResource(R.string.chat_type_answer)
                Box(Modifier.size(48.dp).padding(4.dp).clip(CircleShape).background(c.surfaceSunken).pressable(onClick = onType)
                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Keyboard, null, tint = c.text, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/**
 * The composer: one frosted pill — add a photo, the field, answer settings, and a control that morphs between
 * mic (empty), send (typed) and stop (answer being written), with a spring and a haptic tick.
 */
@Composable
private fun Composer(value: String, onChange: (String) -> Unit, enabled: Boolean, busy: Boolean, focus: FocusRequester,
                     onSend: () -> Unit, onMic: () -> Unit, onStop: () -> Unit, onPhoto: () -> Unit, onTune: () -> Unit) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val mode = when { busy -> 2; value.isNotBlank() && enabled -> 1; else -> 0 }
    val bg by animateColorAsState(if (mode == 2) c.dangerSoft else c.accent, m.stateSpring(), label = "actBg")
    var attach by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm)
        .glass(RoundedCornerShape(Radius.xl)).padding(6.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            val label = stringResource(R.string.chat_attach)
            Box(Modifier.size(44.dp).clip(CircleShape).background(c.surfaceSunken).pressable { attach = true }.semantics { contentDescription = label },
                contentAlignment = Alignment.Center) { Icon(Icons.Filled.Add, null, tint = c.text) }
            DropdownMenu(attach, { attach = false }, shape = RoundedCornerShape(Radius.lg), containerColor = c.surfaceRaised) {
                DropdownMenuItem(text = { Text(stringResource(R.string.chat_attach_doc), color = c.text) },
                    leadingIcon = { Icon(Icons.Filled.AddPhotoAlternate, null, tint = c.accent) }, onClick = { attach = false; onPhoto() })
            }
        }
        Box(Modifier.weight(1f).heightIn(min = 44.dp).padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(stringResource(R.string.consult_input_hint), style = Sushrut.type.bodyLarge, color = c.textMuted, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            BasicTextField(value, onChange, Modifier.fillMaxWidth().focusRequester(focus), enabled = enabled, maxLines = 5,
                textStyle = Sushrut.type.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { if (value.isNotBlank()) onSend() }))
        }
        AnimatedVisibility(mode == 0, enter = fadeIn() + scaleIn(initialScale = 0.6f), exit = fadeOut(tween(90)) + scaleOut(targetScale = 0.6f)) {
            val label = stringResource(R.string.chat_tune)
            Box(Modifier.size(44.dp).clip(CircleShape).pressable(onClick = onTune).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Tune, null, tint = c.textMuted, modifier = Modifier.size(22.dp))
            }
        }
        val actLabel = stringResource(when (mode) { 2 -> R.string.chat_stop; 1 -> R.string.consult_send; else -> R.string.consult_mic })
        Box(Modifier.size(48.dp).clip(CircleShape).background(Brush.linearGradient(listOf(bg.copy(alpha = 0.82f), bg)))
            .pressable(haptic = if (mode == 0) Haptic.CONFIRM else Haptic.TAP, onClick = when (mode) { 2 -> onStop; 1 -> onSend; else -> onMic })
            .semantics { contentDescription = actLabel }, contentAlignment = Alignment.Center) {
            AnimatedContent(mode, label = "act", transitionSpec = {
                (fadeIn(tween(160)) + scaleIn(spring(dampingRatio = 0.5f, stiffness = 600f), initialScale = 0.4f)) togetherWith
                    (fadeOut(tween(90)) + scaleOut(targetScale = 0.4f))
            }) { md ->
                Icon(when (md) { 2 -> Icons.Filled.Stop; 1 -> Icons.AutoMirrored.Filled.Send; else -> Icons.Filled.Mic }, null,
                    tint = if (md == 2) c.danger else c.onAccent, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/**
 * Voice: a caption dock. Your words and Sushrut AI's appear as they are spoken (Gemini Live transcribes both), the orb
 * and waveform follow the real audio (read in their draw phase), and pause / resume / end sit at thumb height.
 */
internal class VoiceDockActions(val interrupt: () -> Unit, val resume: () -> Unit, val retry: () -> Unit, val pause: () -> Unit, val stop: () -> Unit)

@Composable
internal fun VoiceDock(v: VoiceUi, level: () -> Float, levels: () -> List<Float>, controller: VoiceDockActions) {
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
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.sm)
        .glass(RoundedCornerShape(Radius.xl), if (orb == OrbState.SPEAKING) c.iris else c.accent, glow = 0.45f)
        .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Captions: Live shows both sides word by word; turn-by-turn voice shows what was heard
        val you = v.liveUser.ifBlank { v.heard.orEmpty() }
        if (you.isNotBlank() && v.liveReply.isBlank()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.chat_you).uppercase(), style = Sushrut.type.labelSmall, color = c.textMuted)
            Text(you, style = Sushrut.type.bodyLarge, color = c.accent, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (v.liveReply.isNotBlank()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.live_said), style = Sushrut.type.labelMedium, color = c.iris)
            // the newest words stay in view: a long reply shows its end
            val tail = v.liveReply.let { if (it.length > 200) "…" + it.takeLast(200).substringAfter(' ') else it }
            StreamingText(tail, Sushrut.type.titleMedium, c.text, animate = true, boldColor = c.iris)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            VoiceOrb(orb, level, size = 64.dp, label = stringResource(label))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(label), style = Sushrut.type.labelMedium, color = c.text, maxLines = 1,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (orb == OrbState.LISTENING || orb == OrbState.SPEAKING) VoiceWaveform(levels, height = 26.dp, bars = 28)
            }
            when (v.state) {
                VoiceState.SPEAKING -> DockButton(Icons.Filled.Stop, stringResource(R.string.voice_interrupt), c.surfaceSunken, c.text, controller.interrupt)
                VoiceState.PAUSED -> DockButton(Icons.Filled.PlayArrow, stringResource(R.string.voice_resume), c.accentSoft, c.accent, controller.resume)
                VoiceState.ERROR -> DockButton(Icons.Filled.Refresh, stringResource(R.string.voice_retry), c.accentSoft, c.accent, controller.retry)
                else -> DockButton(Icons.Filled.Pause, stringResource(R.string.voice_pause), c.surfaceSunken, c.text, controller.pause)
            }
            DockButton(Icons.Filled.Close, stringResource(R.string.live_end), c.dangerSoft, c.danger, controller.stop)
        }
    }
}

@Composable
private fun DockButton(icon: ImageVector, label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).background(bg).pressable(onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) { Icon(icon, null, tint = fg, modifier = Modifier.size(22.dp)) }
}

// ---------------------------------------------------------------- sheets

/** The Care board: the latest of every card in one place, with their actions. */
@Composable
private fun CareBoard(cards: TurnCards, actions: CardActions, onEnd: (() -> Unit)?) {
    val c = Sushrut.colors
    val kinds = cardKinds(cards, null).filter { it != Kinds.SOURCES }
    val open = remember { mutableStateMapOf<String, Boolean>() }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg).padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.chat_care_board), style = Sushrut.type.headlineSmall, color = c.text)
        Text(stringResource(R.string.chat_care_board_hint), style = Sushrut.type.bodyMedium, color = c.textMuted)
        Spacer(Modifier.height(4.dp))
        kinds.forEachIndexed { i, k ->
            InsightCard(k, cards, expanded = open[k] ?: (i < 2), onToggle = { open[k] = !(open[k] ?: (i < 2)) }, actions = actions,
                modifier = Modifier.born("board:$k", i))
        }
        onEnd?.let { ai.sushrut.designsystem.SushrutButton(stringResource(R.string.consult_end), it, Modifier.fillMaxWidth().padding(top = Spacing.sm),
            Icons.Filled.TaskAlt, ai.sushrut.designsystem.ButtonTone.SECONDARY) }
    }
}

/** Answer settings: who it is for, how answers are written, the Live voice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TuneSheet(ui: ConsultationUi, vm: ConsultationViewModel) {
    val c = Sushrut.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).padding(bottom = Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(stringResource(R.string.chat_tune), style = Sushrut.type.headlineSmall, color = c.text)
        SectionLabel(stringResource(R.string.chat_tune_who))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SushrutChip(stringResource(R.string.chat_general), !ui.elderly, { vm.setElderly(false) })
            SushrutChip(stringResource(R.string.chat_elderly), ui.elderly, { vm.setElderly(true) })
        }
        SectionLabel(stringResource(R.string.chat_tune_style))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            SushrutChip(stringResource(R.string.chat_direct), ui.style != "detailed", { vm.setStyle("direct") })
            SushrutChip(stringResource(R.string.chat_detailed), ui.style == "detailed", { vm.setStyle("detailed") })
        }
        SectionLabel(stringResource(R.string.chat_tune_voice))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            listOf("Aoede" to "♀", "Kore" to "♀", "Leda" to "♀", "Zephyr" to "♀", "Charon" to "♂", "Puck" to "♂", "Fenrir" to "♂").forEach { (n, g) ->
                SushrutChip("$n $g", ui.voiceName == n, { vm.setVoice(n) })
            }
        }
    }
}
