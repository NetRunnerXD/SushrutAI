package ai.sushrut.app.overlay

import ai.sushrut.app.R
import ai.sushrut.app.toPalette
import ai.sushrut.app.voice.VoiceUi
import ai.sushrut.data.AppSettings
import ai.sushrut.data.OrbChoice
import ai.sushrut.data.ThemeChoice
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.MotionTokens
import ai.sushrut.designsystem.OrbState
import ai.sushrut.designsystem.OrbStyle
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutTheme
import ai.sushrut.designsystem.ThemeMode
import ai.sushrut.designsystem.VoiceOrb
import ai.sushrut.designsystem.rememberHaptics
import ai.sushrut.voice.VoiceState
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

/** Wraps overlay Compose trees with the user's exact palette, theme mode, orb style, and locale. */
@Composable
internal fun OverlayThemeHost(settings: AppSettings, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val current = LocalConfiguration.current
    val localizedCtx = remember(base, current, settings.language) {
        val conf = Configuration(current).apply { setLocale(Locale.forLanguageTag(settings.language)) }
        val res = base.createConfigurationContext(conf).resources
        OverlayLocaleContext(base, res)
    }
    CompositionLocalProvider(
        LocalContext provides localizedCtx,
        LocalConfiguration provides localizedCtx.resources.configuration,
    ) {
        SushrutTheme(
            mode = when (settings.theme) {
                ThemeChoice.SYSTEM -> ThemeMode.SYSTEM
                ThemeChoice.LIGHT -> ThemeMode.LIGHT
                ThemeChoice.DARK -> ThemeMode.DARK
                ThemeChoice.HIGH_CONTRAST -> ThemeMode.HIGH_CONTRAST
            },
            palette = settings.palette.toPalette(),
            orbStyle = if (settings.orb == OrbChoice.CLASSIC) OrbStyle.CLASSIC else OrbStyle.NEURAL,
            textScale = settings.effectiveTextScale,
            reducedMotion = settings.reducedMotion,
            content = content,
        )
    }
}

private class OverlayLocaleContext(base: Context, private val res: Resources) : ContextWrapper(base) {
    override fun getResources(): Resources = res
}

/**
 * The floating animated assistant bubble rendered inside the compact WindowManager overlay.
 * Per-frame breathing glow and touch scale live in drawBehind / graphicsLayer with zero layout churn.
 */
@Composable
internal fun OverlayBubble(
    orbState: OrbState,
    amplitude: () -> Float,
    tucked: Boolean,
    inDismissZone: Boolean,
    onTap: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (dx: Float, dy: Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val c = Sushrut.colors
    val reduced = Sushrut.motion.reduced
    val haptics = rememberHaptics()
    var pressed by remember { mutableStateOf(false) }

    val pulseTransition = rememberInfiniteTransition(label = "overlayBubblePulse")
    val breath by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (reduced) 1 else 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )

    val scale by animateFloatAsState(
        targetValue = when {
            inDismissZone -> 0.84f
            pressed -> 0.92f
            tucked -> 0.94f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "bubbleScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (tucked && !pressed) 0.84f else 1f,
        animationSpec = tween(MotionTokens.MICRO),
        label = "bubbleAlpha",
    )

    val glowColor = when {
        inDismissZone -> c.danger
        orbState == OrbState.LISTENING -> c.accent
        orbState == OrbState.SPEAKING -> c.accent2
        orbState == OrbState.THINKING -> c.lilac
        else -> c.accent
    }
    val bubbleLabel = stringResource(R.string.overlay_bubble_cd)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(76.dp)
            .semantics { contentDescription = bubbleLabel }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
            }
            .drawBehind {
                val radius = size.minDimension * (0.44f + 0.06f * if (reduced) 0.5f else breath)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowColor.copy(alpha = 0.42f), glowColor.copy(alpha = 0f)),
                        center = Offset(size.width / 2f, size.height / 2f),
                        radius = radius * 1.15f,
                    ),
                    radius = radius * 1.15f,
                )
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        haptics.play(Haptic.TAP)
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { onTap() },
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        pressed = true
                        haptics.play(Haptic.TAP)
                        onDragStart()
                    },
                    onDragEnd = {
                        pressed = false
                        onDragEnd()
                    },
                    onDragCancel = {
                        pressed = false
                        onDragEnd()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDragDelta(dragAmount.x, dragAmount.y)
                    },
                )
            },
    ) {
        // Frosted circular medallion carrying the real Sushrut VoiceOrb
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(c.surfaceRaised.copy(alpha = if (c.isDark) 0.92f else 0.96f))
                .border(
                    width = if (inDismissZone) 2.dp else 1.25.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            if (inDismissZone) c.danger else glowColor.copy(alpha = 0.78f),
                            if (inDismissZone) c.danger else c.outline.copy(alpha = 0.45f),
                        )
                    ),
                    shape = CircleShape,
                ),
        ) {
            VoiceOrb(
                state = orbState,
                amplitude = amplitude,
                size = 54.dp,
                label = bubbleLabel,
                halo = false,
            )
        }

        // Active status dot when voice or thinking is running while collapsed
        if (orbState != OrbState.IDLE) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 8.dp)
                    .size(11.dp)
                    .clip(CircleShape)
                    .background(if (orbState == OrbState.ERROR) c.danger else c.ok)
                    .border(1.5.dp, c.surfaceRaised, CircleShape),
            )
        }
    }
}

/**
 * Bottom-center dismiss target shown while the user drags the floating bubble.
 */
@Composable
internal fun OverlayDismissTarget(visible: Boolean, active: Boolean) {
    val c = Sushrut.colors
    val haptics = rememberHaptics()
    LaunchedEffect(active) {
        if (active) haptics.play(Haptic.CONFIRM)
    }
    val scale by animateFloatAsState(
        targetValue = when {
            !visible -> 0.65f
            active -> 1.16f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "dismissScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(180),
        label = "dismissAlpha",
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(bottom = 24.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (active) c.danger else c.surfaceRaised.copy(alpha = 0.94f))
                .border(
                    width = 1.5.dp,
                    color = if (active) c.danger else c.outline,
                    shape = CircleShape,
                ),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.overlay_dismiss),
                tint = if (active) Color.White else c.text,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.overlay_dismiss),
            style = Sushrut.type.labelMedium,
            color = if (active) c.danger else c.text,
            modifier = Modifier
                .clip(CircleShape)
                .background(c.surfaceRaised.copy(alpha = 0.9f))
                .padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/**
 * Expanded floating mini panel: orb, live voice talk button, quick-question field,
 * short reply caption/card, collapse action, and "Open Sushrut AI" deep-link button.
 */
@Composable
internal fun OverlayMiniPanel(
    sessionUi: OverlaySessionUi,
    voiceUi: VoiceUi,
    amplitude: () -> Float,
    onToggleVoice: () -> Unit,
    onSendQuestion: (String) -> Unit,
    onOpenApp: () -> Unit,
    onCollapse: () -> Unit,
    onDismissMicNotice: () -> Unit,
) {
    val c = Sushrut.colors
    val reduced = Sushrut.motion.reduced
    val haptics = rememberHaptics()
    var input by remember { mutableStateOf("") }

    // Spring-morph entrance animation when expanding from the bubble
    val morph = remember { Animatable(if (reduced) 1f else 0.86f) }
    val fade = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduced) {
            morph.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMedium))
        }
    }
    LaunchedEffect(Unit) {
        if (!reduced) {
            fade.animateTo(1f, tween(MotionTokens.MICRO))
        }
    }

    val voiceActive = voiceUi.state !in setOf(VoiceState.IDLE, VoiceState.ERROR)
    val orbState = overlayOrbState(voiceUi.state, sessionUi.busy)
    val statusText = when {
        voiceUi.state == VoiceState.LISTENING || voiceUi.state == VoiceState.SPEECH_DETECTED ->
            stringResource(R.string.overlay_state_listening)
        voiceUi.state == VoiceState.TRANSCRIBING || voiceUi.state == VoiceState.UNDERSTANDING || sessionUi.busy ->
            stringResource(R.string.overlay_state_thinking)
        voiceUi.state == VoiceState.SPEAKING ->
            stringResource(R.string.overlay_state_speaking)
        voiceUi.state == VoiceState.ERROR ->
            voiceUi.message ?: stringResource(R.string.overlay_state_ready)
        else -> stringResource(R.string.overlay_state_ready)
    }

    val activeCaption = when {
        voiceUi.liveReply.isNotBlank() -> voiceUi.liveReply
        !sessionUi.draft.isNullOrBlank() -> sessionUi.draft
        !sessionUi.lastReply.isNullOrBlank() -> sessionUi.lastReply
        else -> null
    }
    val activeUserLine = when {
        voiceUi.liveUser.isNotBlank() -> voiceUi.liveUser
        !voiceUi.heard.isNullOrBlank() && voiceActive -> voiceUi.heard
        !sessionUi.lastQuestion.isNullOrBlank() -> sessionUi.lastQuestion
        else -> null
    }

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = c.surfaceRaised.copy(alpha = if (c.isDark) 0.95f else 0.98f),
        border = BorderStroke(
            width = 1.25.dp,
            brush = Brush.linearGradient(
                listOf(c.accent.copy(alpha = 0.55f), c.outline.copy(alpha = 0.55f))
            ),
        ),
        shadowElevation = 18.dp,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = morph.value
                scaleY = morph.value
                alpha = fade.value
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top bar: living orb + title/state + Open & Collapse actions
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(c.accentSoft.copy(alpha = 0.6f))
                        .clickable {
                            haptics.play(Haptic.CONFIRM)
                            onToggleVoice()
                        },
                ) {
                    VoiceOrb(
                        state = orbState,
                        amplitude = amplitude,
                        size = 42.dp,
                        label = stringResource(R.string.overlay_voice_talk),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = Sushrut.type.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusText,
                        style = Sushrut.type.bodyMedium,
                        color = if (voiceActive) c.accent else c.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = {
                        haptics.play(Haptic.TAP)
                        onCollapse()
                    },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.overlay_collapse),
                        tint = c.textMuted,
                    )
                }
            }

            // Mic permission notice if user tapped voice without RECORD_AUDIO granted yet
            if (sessionUi.micPermissionNeeded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.warnSoft)
                        .border(1.dp, c.warn.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.overlay_mic_needed),
                            style = Sushrut.type.bodyMedium,
                            color = c.text,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.overlay_open_app),
                                style = Sushrut.type.labelLarge,
                                color = c.accent,
                                modifier = Modifier.clickable {
                                    haptics.play(Haptic.TAP)
                                    onDismissMicNotice()
                                    onOpenApp()
                                },
                            )
                            Text(
                                text = stringResource(R.string.overlay_not_now),
                                style = Sushrut.type.labelLarge,
                                color = c.textMuted,
                                modifier = Modifier.clickable { onDismissMicNotice() },
                            )
                        }
                    }
                }
            }

            // Reply caption / card area (no blur on scrolling items!)
            val scrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 76.dp, max = 188.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        if (sessionUi.emergency != null) c.dangerSoft else c.surfaceSunken
                    )
                    .border(
                        width = 1.dp,
                        color = if (sessionUi.emergency != null) c.danger.copy(alpha = 0.45f) else c.outline.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(18.dp),
                    )
                    .padding(12.dp)
                    .verticalScroll(scrollState),
            ) {
                AnimatedContent(
                    targetState = Triple(activeUserLine, activeCaption, sessionUi.busy),
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(initialScale = 0.98f, animationSpec = tween(180))) togetherWith
                            (fadeOut(tween(120)) + scaleOut(targetScale = 0.98f, animationSpec = tween(120)))
                    },
                    label = "overlayReply",
                ) { (q, reply, busy) ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!q.isNullOrBlank()) {
                            Text(
                                text = q,
                                style = Sushrut.type.labelMedium,
                                color = c.accent,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        when {
                            !reply.isNullOrBlank() -> {
                                Text(
                                    text = reply,
                                    style = Sushrut.type.bodyMedium,
                                    color = c.text,
                                )
                            }
                            busy -> {
                                Text(
                                    text = stringResource(R.string.overlay_state_thinking),
                                    style = Sushrut.type.bodyMedium,
                                    color = c.textMuted,
                                )
                            }
                            else -> {
                                Text(
                                    text = stringResource(R.string.overlay_greeting),
                                    style = Sushrut.type.bodyMedium,
                                    color = c.textMuted,
                                )
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    QuickChip(
                                        label = stringResource(R.string.overlay_chip_symptoms),
                                        onClick = {
                                            haptics.play(Haptic.TAP)
                                            onSendQuestion(it)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    QuickChip(
                                        label = stringResource(R.string.overlay_chip_medicine),
                                        onClick = {
                                            haptics.play(Haptic.TAP)
                                            onSendQuestion(it)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Quick-question text input + Live voice toggle button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.overlay_input_hint),
                            style = Sushrut.type.bodyMedium,
                            color = c.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    shape = CircleShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.accent,
                        unfocusedBorderColor = c.outline,
                        focusedContainerColor = c.surface,
                        unfocusedContainerColor = c.surface,
                        focusedTextColor = c.text,
                        unfocusedTextColor = c.text,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        val text = input.trim()
                        if (text.isNotEmpty()) {
                            haptics.play(Haptic.TAP)
                            onSendQuestion(text)
                            input = ""
                        }
                    }),
                    modifier = Modifier.weight(1f),
                )

                val canSend = input.isNotBlank() && !sessionUi.busy
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                canSend -> c.accent
                                voiceActive -> c.danger
                                else -> c.accentSoft
                            }
                        )
                        .clickable {
                            if (canSend) {
                                haptics.play(Haptic.TAP)
                                onSendQuestion(input.trim())
                                input = ""
                            } else {
                                haptics.play(Haptic.CONFIRM)
                                onToggleVoice()
                            }
                        },
                ) {
                    Icon(
                        imageVector = when {
                            canSend -> Icons.AutoMirrored.Filled.Send
                            voiceActive -> Icons.Default.Stop
                            else -> Icons.Default.Mic
                        },
                        contentDescription = stringResource(
                            when {
                                canSend -> R.string.overlay_send
                                voiceActive -> R.string.overlay_voice_stop
                                else -> R.string.overlay_voice_talk
                            }
                        ),
                        tint = when {
                            canSend -> c.onAccent
                            voiceActive -> Color.White
                            else -> c.accent
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Bottom action row: Live Voice pill + Open Sushrut AI deep-link
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                SushrutButton(
                    text = stringResource(if (voiceActive) R.string.overlay_voice_stop else R.string.overlay_voice_talk),
                    onClick = {
                        haptics.play(Haptic.CONFIRM)
                        onToggleVoice()
                    },
                    modifier = Modifier.weight(1f),
                    tone = if (voiceActive) ButtonTone.DANGER else ButtonTone.PRIMARY,
                )
                SushrutButton(
                    text = stringResource(R.string.overlay_open_app),
                    onClick = {
                        haptics.play(Haptic.TAP)
                        onOpenApp()
                    },
                    modifier = Modifier.weight(1f),
                    tone = ButtonTone.SECONDARY,
                )
            }
        }
    }
}

@Composable
private fun QuickChip(label: String, onClick: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = Sushrut.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(CircleShape)
            .background(c.surface)
            .border(1.dp, c.outline, CircleShape)
            .clickable { onClick(label) }
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            style = Sushrut.type.labelMedium,
            color = c.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
