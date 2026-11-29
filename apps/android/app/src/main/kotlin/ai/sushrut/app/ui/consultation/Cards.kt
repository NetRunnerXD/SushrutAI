package ai.sushrut.app.ui.consultation

import ai.sushrut.app.R
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.conversation.ConsultationSummary
import ai.sushrut.conversation.DoctorCard
import ai.sushrut.conversation.EmergencyCard
import ai.sushrut.conversation.QuestionCard
import ai.sushrut.conversation.SymptomChip
import ai.sushrut.conversation.TestDto
import ai.sushrut.designsystem.ButtonTone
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

@Composable
private fun CardHeader(icon: ImageVector, title: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(title, style = Sushrut.type.titleMedium, color = Sushrut.colors.text, modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun Bullet(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Box(Modifier.padding(top = 10.dp).size(6.dp).background(Sushrut.colors.textMuted, CircleShape))
        Text(text, style = Sushrut.type.bodyMedium, color = Sushrut.colors.text)
    }
}

/** Emergency / mental-health card: the dial buttons open the dialer, never auto-call. */
@Composable
fun EmergencyCardView(card: EmergencyCard) {
    val ctx = LocalContext.current
    val c = Sushrut.colors
    val mental = card.kind == "mental_health"
    // One gentle attention pulse when an emergency card appears (none with reduced motion)
    val reduced = Sushrut.motion.reduced
    val pulse = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(if (reduced || mental) 1f else 0.94f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!reduced && !mental) pulse.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 300f))
    }
    SushrutCard(Modifier.fillMaxWidth().graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }, tint = if (mental) c.infoSoft else c.dangerSoft) {
        CardHeader(Icons.Filled.Warning, stringResource(if (mental) R.string.card_mental_health else R.string.card_emergency), if (mental) c.info else c.danger)
        card.messages.forEach { Text(it, style = Sushrut.type.bodyLarge, color = c.text) }
        card.callNumbers.forEach { n ->
            SushrutButton(stringResource(R.string.call_number, n), { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))) },
                Modifier.fillMaxWidth(), Icons.Filled.Call, if (mental) ButtonTone.PRIMARY else ButtonTone.DANGER)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SymptomsCardView(symptoms: List<SymptomChip>) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth()) {
        CardHeader(Icons.Filled.Checklist, stringResource(R.string.card_symptoms), c.accent)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            symptoms.forEach { s ->
                Column(Modifier.background(c.accentSoft, RoundedCornerShape(Radius.md)).padding(horizontal = Spacing.md, vertical = Spacing.sm)) {
                    Text(s.label, style = Sushrut.type.labelLarge, color = c.text)
                    listOfNotNull(s.detail, s.severity).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = Sushrut.type.labelSmall, color = c.textMuted)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuestionCardView(q: QuestionCard, enabled: Boolean, onReply: (String) -> Unit) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth(), tint = c.accentSoft) {
        CardHeader(Icons.Filled.HelpOutline, stringResource(R.string.card_question), c.accent)
        Text(q.text, style = Sushrut.type.bodyLarge, color = c.text)
        q.reason?.let { Text(stringResource(R.string.card_why_asking, it), style = Sushrut.type.labelMedium, color = c.textMuted) }
        if (enabled && q.quickReplies.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                q.quickReplies.forEach { r -> SushrutChip(r, false, { onReply(r) }) }
            }
        }
    }
}

@Composable
fun ConditionsCardView(conditions: List<ConditionDto>) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth()) {
        CardHeader(Icons.Filled.Checklist, stringResource(R.string.card_conditions), c.info)
        conditions.forEach { k ->
            val arrow = when (k.trend) { "up" -> " ↑"; "down" -> " ↓"; "new" -> " •"; else -> "" }
            Text(k.name + arrow, style = Sushrut.type.bodyLarge, color = if (k.status == "less_likely") c.textMuted else c.text)
        }
    }
}

@Composable
fun DoctorCardView(d: DoctorCard) {
    val c = Sushrut.colors
    val tone = when (d.urgency) { "emergency" -> c.dangerSoft; "priority" -> c.warnSoft; else -> null }
    SushrutCard(Modifier.fillMaxWidth(), tint = tone) {
        CardHeader(Icons.Filled.MedicalServices, stringResource(R.string.card_doctor), c.accent)
        Text(d.title, style = Sushrut.type.titleLarge, color = c.text)
        Text(d.department + " · " + d.tierLabel, style = Sushrut.type.labelMedium, color = c.textMuted)
        Text(d.timing, style = Sushrut.type.bodyMedium, color = if (d.urgency == "routine") c.text else c.warn)
        Text(d.why, style = Sushrut.type.bodyMedium, color = c.text)
        if (d.confidence == "best_guess") Text(stringResource(R.string.card_doctor_best_guess), style = Sushrut.type.labelMedium, color = c.textMuted)
        d.alternative?.let { Text(stringResource(R.string.card_alternative, it), style = Sushrut.type.labelMedium, color = c.textMuted) }
        if (d.carry.isNotEmpty()) { SectionLabel(stringResource(R.string.card_carry)); d.carry.take(4).forEach { Bullet(it) } }
        if (d.warningSigns.isNotEmpty() && d.tier != "emergency") {
            SectionLabel(stringResource(R.string.card_warning_signs)); d.warningSigns.take(4).forEach { Bullet(it) }
        }
    }
}

@Composable
fun TestsCardView(tests: List<TestDto>) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth()) {
        CardHeader(Icons.Filled.Science, stringResource(R.string.card_tests), c.accent)
        listOf("Urgent" to R.string.tests_urgent, "Routine" to R.string.tests_first, "Conditional" to R.string.tests_if_needed).forEach { (p, label) ->
            val group = tests.filter { it.priority == p }
            if (group.isNotEmpty()) {
                SectionLabel(stringResource(label))
                group.forEach { t ->
                    Column(Modifier.fillMaxWidth().background(c.surfaceSunken, RoundedCornerShape(Radius.md)).padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(t.name, style = Sushrut.type.labelLarge, color = if (p == "Urgent") c.danger else c.text)
                        Text(t.why, style = Sushrut.type.bodyMedium, color = c.text)
                        Text(stringResource(R.string.interpreted_by, t.interpretedBy), style = Sushrut.type.labelSmall, color = c.textMuted)
                        t.note?.let { Text(it, style = Sushrut.type.labelSmall, color = c.warn) }
                    }
                }
            }
        }
    }
}

/** Numbered next steps drawn as a simple timeline. */
@Composable
fun CarePlanCardView(steps: List<String>) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth()) {
        CardHeader(Icons.Filled.Checklist, stringResource(R.string.card_care_plan), c.ok)
        steps.forEachIndexed { i, s ->
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Box(Modifier.size(28.dp).background(c.okSoft, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = Sushrut.type.labelMedium, color = c.ok)
                }
                Text(s, style = Sushrut.type.bodyMedium, color = c.text, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The AI's practical home-care steps and warning signs (no medicines — guarded before display). */
@Composable
fun SelfCareCardView(selfCare: List<String>, watchFor: List<String>) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth()) {
        if (selfCare.isNotEmpty()) {
            CardHeader(Icons.Filled.Checklist, stringResource(R.string.card_self_care), c.ok)
            selfCare.forEach { Bullet(it) }
        }
        if (watchFor.isNotEmpty()) {
            SectionLabel(stringResource(R.string.card_watch_for))
            watchFor.forEach { Bullet(it) }
        }
    }
}

/** What the answer is based on: numbered sources, each opening in the browser. */
@Composable
fun SourcesCardView(sources: List<ai.sushrut.conversation.SourceDto>) {
    val c = Sushrut.colors
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    SushrutCard(Modifier.fillMaxWidth()) {
        SectionLabel(stringResource(R.string.card_sources))
        sources.forEach { s ->
            val label = (if (s.n > 0) "[${s.n}] " else "") + s.title
            if (s.url != null) androidx.compose.material3.TextButton(onClick = { uri.openUri(s.url!!) }) {
                Text(label, style = Sushrut.type.bodyMedium, color = c.accent)
            } else Text(label, style = Sushrut.type.bodyMedium, color = c.textMuted)
        }
    }
}

@Composable
fun SummaryCardView(s: ConsultationSummary, onDone: (() -> Unit)?) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth(), tint = c.okSoft) {
        CardHeader(Icons.Filled.Checklist, stringResource(R.string.summary_title), c.ok)
        if (s.emergency) Text(stringResource(R.string.history_emergency), style = Sushrut.type.titleMedium, color = c.danger)
        if (s.symptoms.isNotEmpty()) { SectionLabel(stringResource(R.string.summary_symptoms)); s.symptoms.forEach { Bullet(it.label + (it.detail?.let { d -> " ($d)" } ?: "")) } }
        s.doctor?.let { SectionLabel(stringResource(R.string.summary_doctor)); Bullet(it + (s.timing?.let { t -> " — $t" } ?: "")) }
        if (s.tests.isNotEmpty()) { SectionLabel(stringResource(R.string.summary_tests)); s.tests.forEach { Bullet(it) } }
        Text(stringResource(R.string.disclaimer), style = Sushrut.type.labelMedium, color = c.textMuted)
        if (onDone != null) SushrutButton(stringResource(R.string.done), onDone, Modifier.fillMaxWidth())
    }
}
