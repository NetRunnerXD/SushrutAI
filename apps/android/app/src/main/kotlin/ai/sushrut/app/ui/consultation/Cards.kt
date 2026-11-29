package ai.sushrut.app.ui.consultation

import ai.sushrut.app.R
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.conversation.ConsultationSummary
import ai.sushrut.conversation.DoctorCard
import ai.sushrut.conversation.EmergencyCard
import ai.sushrut.conversation.QuestionCard
import ai.sushrut.conversation.SymptomChip
import ai.sushrut.conversation.TestDto
import ai.sushrut.designsystem.AccentCard
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.IconMedallion
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.rememberHaptics
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.SushrutCard
import ai.sushrut.designsystem.SushrutChip
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration

/*
 * The consultation's AI cards, Soft Wellness style. Every card is an [AccentCard]: frosted cream lit by one hue that
 * tells you what it is at a glance — sage for what you told us and the next question, peach for possibilities,
 * sky for the doctor, amber for tests, green for the plan, coral for an emergency.
 */

@Composable
private fun Bullet(text: String, dot: Color = Sushrut.colors.textMuted) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Box(Modifier.padding(top = 9.dp).size(6.dp).background(dot, CircleShape))
        Text(text, style = Sushrut.type.bodyMedium, color = Sushrut.colors.text)
    }
}

/** Emergency / mental-health card: the dial buttons open the dialer, never auto-call. Arrives with a firm pulse. */
@Composable
fun EmergencyCardView(card: EmergencyCard) {
    val ctx = LocalContext.current
    val c = Sushrut.colors
    val mental = card.kind == "mental_health"
    val reduced = Sushrut.motion.reduced
    val pulse = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(if (reduced || mental) 1f else 0.94f) }
    LaunchedEffect(Unit) {
        if (!reduced && !mental) pulse.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 300f))
    }
    val accent = if (mental) c.info else c.danger
    AccentCard(accent, stringResource(if (mental) R.string.card_mental_health else R.string.card_emergency),
        Modifier.graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }, glow = if (mental) 0.3f else 1f,
        trailing = { Icon(Icons.Filled.Warning, null, tint = accent, modifier = Modifier.size(18.dp)) }) {
        card.messages.forEach { Text(it, style = Sushrut.type.bodyLarge, color = c.text) }
        card.callNumbers.forEach { n ->
            SushrutButton(stringResource(R.string.call_number, n), { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))) },
                Modifier.fillMaxWidth(), Icons.Filled.Call, if (mental) ButtonTone.PRIMARY else ButtonTone.DANGER)
        }
    }
}

/** What you've told us so far, as soft sage pebbles with detail and severity. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SymptomsCardView(symptoms: List<SymptomChip>) {
    val c = Sushrut.colors
    AccentCard(c.accent, stringResource(R.string.card_symptoms), trailing = { CountBadge(symptoms.size, c.accent) }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            symptoms.forEach { s ->
                val severe = s.severity?.lowercase()?.let { "sev" in it || "high" in it } == true
                Row(Modifier.clip(RoundedCornerShape(Radius.lg)).background(if (severe) c.warnSoft else c.accentSoft)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Box(Modifier.size(8.dp).background(if (severe) c.warn else c.accent, CircleShape))
                    Column {
                        Text(s.label, style = Sushrut.type.labelLarge, color = c.text)
                        listOfNotNull(s.detail, s.severity).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                            Text(it, style = Sushrut.type.labelMedium, color = c.textMuted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CountBadge(n: Int, accent: Color) {
    Text("$n", style = Sushrut.type.labelMedium, color = accent,
        modifier = Modifier.clip(CircleShape).background(accent.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 2.dp))
}

/** The next question, with tap-to-answer replies (haptic tick, then the reply is sent). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuestionCardView(q: QuestionCard, enabled: Boolean, onReply: (String) -> Unit) {
    val c = Sushrut.colors
    AccentCard(c.accent, stringResource(R.string.card_question), glow = if (enabled) 0.55f else 0f,
        trailing = { Icon(Icons.Filled.HelpOutline, null, tint = c.accent, modifier = Modifier.size(18.dp)) }) {
        Text(q.text, style = Sushrut.type.titleLarge, color = c.text)
        q.reason?.let { Text(stringResource(R.string.card_why_asking, it), style = Sushrut.type.labelMedium, color = c.textMuted) }
        if (enabled && q.quickReplies.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                q.quickReplies.forEach { r -> SushrutChip(r, false, { onReply(r) }) }
            }
        }
    }
}

/**
 * Possibilities, most likely first: each row has a soft likelihood bar that fills with a spring (more likely →
 * fuller, warmer); trend arrows show what changed since the last answer. "Less likely" ones are muted.
 */
@Composable
fun ConditionsCardView(conditions: List<ConditionDto>) {
    val c = Sushrut.colors
    AccentCard(c.iris, stringResource(R.string.card_conditions)) {
        conditions.forEachIndexed { i, k ->
            val less = k.status == "less_likely"
            val arrow = when (k.trend) { "up" -> " ↑"; "down" -> " ↓"; "new" -> " •"; else -> "" }
            val target = if (less) 0.22f else (0.9f - i * 0.16f).coerceIn(0.3f, 0.9f)
            val reducedM = Sushrut.motion.reduced
            var go by rememberSaveable(k.name) { mutableStateOf(reducedM) }
            LaunchedEffect(k.name) { kotlinx.coroutines.delay(120L + 80L * i); go = true }
            val fill by animateFloatAsState(if (go) target else 0f, Sushrut.motion.gentleSpring(), label = "likely")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(k.name, style = Sushrut.type.bodyLarge, color = if (less) c.textMuted else c.text, modifier = Modifier.weight(1f))
                    if (arrow.isNotEmpty()) Text(arrow.trim(), style = Sushrut.type.labelLarge, color = if (k.trend == "down") c.textMuted else c.iris)
                }
                Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(c.irisSoft)) {
                    Box(Modifier.fillMaxWidth(fill).fillMaxHeight().clip(CircleShape)
                        .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(c.blush, c.iris))))
                }
            }
        }
    }
}

/** Who to see, how soon and why — the urgency colours the whole card. */
@Composable
fun DoctorCardView(d: DoctorCard) {
    val c = Sushrut.colors
    val accent = when (d.urgency) { "emergency" -> c.danger; "priority" -> c.warn; else -> c.info }
    AccentCard(accent, stringResource(R.string.card_doctor), glow = if (d.urgency == "emergency") 0.8f else 0f) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
            IconMedallion(Icons.Filled.MedicalServices, accent, size = 48.dp)
            Column(Modifier.weight(1f)) {
                Text(d.title, style = Sushrut.type.titleLarge, color = c.text)
                Text(d.department + " · " + d.tierLabel, style = Sushrut.type.labelMedium, color = c.textMuted)
            }
        }
        Text(d.timing, style = Sushrut.type.labelLarge, color = if (d.urgency == "routine") c.info else accent,
            modifier = Modifier.clip(CircleShape).background(accent.copy(alpha = 0.12f)).padding(horizontal = Spacing.md, vertical = 6.dp))
        Text(d.why, style = Sushrut.type.bodyMedium, color = c.text)
        if (d.confidence == "best_guess") Text(stringResource(R.string.card_doctor_best_guess), style = Sushrut.type.labelMedium, color = c.textMuted)
        d.alternative?.let { Text(stringResource(R.string.card_alternative, it), style = Sushrut.type.labelMedium, color = c.textMuted) }
        if (d.carry.isNotEmpty()) { SectionLabel(stringResource(R.string.card_carry)); d.carry.take(4).forEach { Bullet(it, accent) } }
        if (d.warningSigns.isNotEmpty() && d.tier != "emergency") {
            SectionLabel(stringResource(R.string.card_warning_signs)); d.warningSigns.take(4).forEach { Bullet(it, c.danger) }
        }
    }
}

@Composable
fun TestsCardView(tests: List<TestDto>) {
    val c = Sushrut.colors
    AccentCard(c.warn, stringResource(R.string.card_tests), trailing = { Icon(Icons.Filled.Science, null, tint = c.warn, modifier = Modifier.size(18.dp)) }) {
        listOf("Urgent" to R.string.tests_urgent, "Routine" to R.string.tests_first, "Conditional" to R.string.tests_if_needed).forEach { (p, label) ->
            val group = tests.filter { it.priority == p }
            if (group.isNotEmpty()) {
                SectionLabel(stringResource(label))
                group.forEach { t ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.lg)).background(c.surfaceSunken.copy(alpha = 0.7f)).padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(t.name, style = Sushrut.type.labelLarge, color = if (p == "Urgent") c.danger else c.text)
                        Text(t.why, style = Sushrut.type.bodyMedium, color = c.text)
                        Text(stringResource(R.string.interpreted_by, t.interpretedBy), style = Sushrut.type.labelMedium, color = c.textMuted)
                        t.note?.let { Text(it, style = Sushrut.type.labelMedium, color = c.warn) }
                    }
                }
            }
        }
    }
}

/**
 * Next steps as a checklist: tap a step to tick it off (spring fill, colour shift, a soft haptic). Ticks are kept
 * per step on this screen only — they are a personal aid, not part of the medical record.
 */
@Composable
fun CarePlanCardView(steps: List<String>) {
    val c = Sushrut.colors
    AccentCard(c.ok, stringResource(R.string.card_care_plan)) {
        steps.forEachIndexed { i, s ->
            var done by rememberSaveable(s) { mutableStateOf(false) }
            val m = Sushrut.motion
            val fill by animateColorAsState(if (done) c.ok else c.okSoft, m.stateSpring(), label = "stepFill")
            val ink by animateColorAsState(if (done) c.textMuted else c.text, m.stateSpring(), label = "stepInk")
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.md))
                .pressable(role = Role.Checkbox, pressedScale = 0.98f) { done = !done }
                .semantics { stateDescription = if (done) "done" else "to do" }
                .padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
                    if (done) Icon(Icons.Filled.Check, null, tint = c.onAccent, modifier = Modifier.size(16.dp))
                    else Text("${i + 1}", style = Sushrut.type.labelMedium, color = c.ok)
                }
                Text(s, style = Sushrut.type.bodyMedium.copy(textDecoration = if (done) TextDecoration.LineThrough else null), color = ink, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The AI's practical home-care steps and warning signs (no medicines — guarded before display). */
@Composable
fun SelfCareCardView(selfCare: List<String>, watchFor: List<String>) {
    val c = Sushrut.colors
    AccentCard(c.ok, stringResource(if (selfCare.isNotEmpty()) R.string.card_self_care else R.string.card_watch_for),
        trailing = { Icon(Icons.Filled.Spa, null, tint = c.ok, modifier = Modifier.size(18.dp)) }) {
        selfCare.forEach { Bullet(it, c.ok) }
        if (watchFor.isNotEmpty()) {
            if (selfCare.isNotEmpty()) SectionLabel(stringResource(R.string.card_watch_for))
            watchFor.forEach { Bullet(it, c.danger) }
        }
    }
}

/** What the answer is based on: numbered sources, each opening in the browser. */
@Composable
fun SourcesCardView(sources: List<ai.sushrut.conversation.SourceDto>) {
    val c = Sushrut.colors
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    AccentCard(c.textMuted, stringResource(R.string.card_sources), trailing = { Icon(Icons.Filled.MenuBook, null, tint = c.textMuted, modifier = Modifier.size(18.dp)) }) {
        sources.forEach { s ->
            val label = (if (s.n > 0) "[${s.n}] " else "") + s.title
            if (s.url != null) Text(label, style = Sushrut.type.bodyMedium, color = c.accent,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.sm)).pressable(role = Role.Button, pressedScale = 0.98f) { uri.openUri(s.url!!) }.padding(vertical = 6.dp))
            else Text(label, style = Sushrut.type.bodyMedium, color = c.textMuted)
        }
    }
}

/** End-of-visit summary: a calm green card to keep, with the disclaimer. */
@Composable
fun SummaryCardView(s: ConsultationSummary, onDone: (() -> Unit)?) {
    val c = Sushrut.colors
    AccentCard(c.ok, stringResource(R.string.summary_title), glow = 0.4f,
        trailing = { Icon(Icons.Filled.Checklist, null, tint = c.ok, modifier = Modifier.size(18.dp)) }) {
        if (s.emergency) Text(stringResource(R.string.history_emergency), style = Sushrut.type.titleMedium, color = c.danger)
        if (s.symptoms.isNotEmpty()) { SectionLabel(stringResource(R.string.summary_symptoms)); s.symptoms.forEach { Bullet(it.label + (it.detail?.let { d -> " ($d)" } ?: ""), c.accent) } }
        s.doctor?.let { SectionLabel(stringResource(R.string.summary_doctor)); Bullet(it + (s.timing?.let { t -> " — $t" } ?: ""), c.info) }
        if (s.tests.isNotEmpty()) { SectionLabel(stringResource(R.string.summary_tests)); s.tests.forEach { Bullet(it, c.warn) } }
        Text(stringResource(R.string.disclaimer), style = Sushrut.type.labelMedium, color = c.textMuted)
        if (onDone != null) SushrutButton(stringResource(R.string.done), onDone, Modifier.fillMaxWidth())
    }
}
