package ai.sushrut.app.ui.consultation

import ai.sushrut.app.R
import ai.sushrut.conversation.ConditionDto
import ai.sushrut.conversation.ConsultationSummary
import ai.sushrut.conversation.DoctorCard
import ai.sushrut.conversation.EmergencyCard
import ai.sushrut.conversation.SymptomChip
import ai.sushrut.conversation.TestDto
import ai.sushrut.conversation.TurnCards
import ai.sushrut.designsystem.AccentCard
import ai.sushrut.designsystem.ButtonTone
import ai.sushrut.designsystem.Haptic
import ai.sushrut.designsystem.Radius
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutButton
import ai.sushrut.designsystem.glass
import ai.sushrut.designsystem.pressable
import ai.sushrut.designsystem.rememberHaptics
import ai.sushrut.designsystem.tiltPress
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId

/*
 * The consultation's insight cards. Each one is born from the answer it belongs to (a springy drop from the thread),
 * starts as a one-line summary and opens in place with its details and actions. Cards for the same thing update in
 * place as the answer streams (keyed by kind), tip toward your finger when pressed, and older answers fold their
 * cards into chips. Colours say what a card is at a glance: sage what you told us, peach possibilities, sky the
 * doctor, amber tests, green care, coral an emergency.
 */

/** The kinds of card, in the order they appear under an answer. */
object Kinds {
    const val EMERGENCY = "emergency"; const val SYMPTOMS = "symptoms"; const val CONDITIONS = "conditions"
    const val DOCTOR = "doctor"; const val TESTS = "tests"; const val PLAN = "plan"; const val CARE = "care"; const val PROHIBITED_FOOD = "prohibited_food"; const val SOURCES = "sources"
}

/** Which cards a turn shows: each card on the turn where it first appears or changes, so the stream stays short. */
fun cardKinds(cards: TurnCards?, before: TurnCards?): List<String> {
    if (cards == null) return emptyList()
    val out = ArrayList<String>(8)
    if (cards.emergency != null) out += Kinds.EMERGENCY
    if (cards.conditions.isNotEmpty() && cards.conditions.map { it.name } != before?.conditions?.map { it.name }) out += Kinds.CONDITIONS
    // [before] is everything already shown: the doctor and tests appear once, and again only when they materially change
    if (ai.sushrut.conversation.CardDiff.doctorNews(cards.doctor, before?.doctor)) out += Kinds.DOCTOR
    if (ai.sushrut.conversation.CardDiff.testsNews(cards.tests, before?.tests.orEmpty())) out += Kinds.TESTS
    if (cards.selfCare.isNotEmpty() || cards.watchFor.isNotEmpty()) out += Kinds.CARE
    if (cards.prohibitedFood.isNotEmpty()) out += Kinds.PROHIBITED_FOOD
    if (cards.symptoms.isNotEmpty() && cards.symptoms.map { it.name } != before?.symptoms?.map { it.name }) out += Kinds.SYMPTOMS
    if (cards.carePlan.isNotEmpty() && cards.carePlan != before?.carePlan && cards.doctor == null && before?.doctor == null) out += Kinds.PLAN
    if (cards.sources.isNotEmpty()) out += Kinds.SOURCES
    return out
}

/** The kinds in [kinds] that replace a card shown earlier (they carry a soft "Updated" mark). */
fun updatedKinds(kinds: List<String>, cards: TurnCards?, before: TurnCards?): Set<String> {
    if (cards == null || before == null) return emptySet()
    return buildSet {
        if (Kinds.DOCTOR in kinds && ai.sushrut.conversation.CardDiff.isUpdate(cards, before, doctor = true)) add(Kinds.DOCTOR)
        if (Kinds.TESTS in kinds && ai.sushrut.conversation.CardDiff.isUpdate(cards, before, doctor = false)) add(Kinds.TESTS)
    }
}

/** Everything the consultation has worked out so far: the latest of each card (the Care board). */
fun boardOf(turns: List<ai.sushrut.conversation.ChatTurn>, extra: TurnCards? = null): TurnCards? {
    val all = turns.mapNotNull { it.cards } + listOfNotNull(extra)
    if (all.isEmpty()) return null
    fun <T> last(f: (TurnCards) -> T?): T? = all.asReversed().firstNotNullOfOrNull(f)
    return TurnCards(
        emergency = all.lastOrNull()?.emergency,
        symptoms = all.flatMap { it.symptoms }.reversed().distinctBy { it.name }.reversed(),
        conditions = last { it.conditions.ifEmpty { null } } ?: emptyList(),
        doctor = last { it.doctor },
        tests = last { it.tests.ifEmpty { null } } ?: emptyList(),
        carePlan = last { it.carePlan.ifEmpty { null } } ?: emptyList(),
        selfCare = last { it.selfCare.ifEmpty { null } } ?: emptyList(),
        watchFor = last { it.watchFor.ifEmpty { null } } ?: emptyList(),
        prohibitedFood = last { it.prohibitedFood.ifEmpty { null } } ?: emptyList(),
        stagesVisited = last { it.stagesVisited.ifEmpty { null } } ?: emptyList(),
        activeStage = last { it.activeStage },
    )
}

/** What a card can do in the app: real actions, wired by the screen. */
@Immutable
class CardActions(
    val ask: (String) -> Unit = {},
    val emergency: () -> Unit = {},
)

@Immutable
private data class Look(val accent: Color, val icon: ImageVector, val kicker: Int)

@Composable
private fun look(kind: String, cards: TurnCards): Look {
    val c = Sushrut.colors
    return when (kind) {
        Kinds.EMERGENCY -> if (cards.emergency?.kind == "mental_health") Look(c.info, Icons.Filled.Psychology, R.string.card_mental_health)
            else Look(c.danger, Icons.Filled.Warning, R.string.card_emergency)
        Kinds.SYMPTOMS -> Look(c.accent, Icons.Filled.Person, R.string.card_symptoms)
        Kinds.CONDITIONS -> Look(c.iris, Icons.Filled.Psychology, R.string.card_conditions)
        Kinds.DOCTOR -> Look(when (cards.doctor?.urgency) { "emergency" -> c.danger; "priority" -> c.warn; else -> c.info }, Icons.Filled.MedicalServices, R.string.card_doctor)
        Kinds.TESTS -> Look(c.warn, Icons.Filled.Science, R.string.card_tests)
        Kinds.PLAN -> Look(c.ok, Icons.Filled.Checklist, R.string.card_care_plan)
        Kinds.CARE -> Look(c.ok, Icons.Filled.Spa, if (cards.selfCare.isNotEmpty()) R.string.card_self_care else R.string.card_watch_for)
        Kinds.PROHIBITED_FOOD -> Look(c.warn, Icons.Filled.Warning, R.string.card_prohibited_food)
        else -> Look(c.textMuted, Icons.AutoMirrored.Filled.MenuBook, R.string.card_sources)
    }
}

/** The one-line summary a folded card shows. */
@Composable
private fun summaryOf(kind: String, cards: TurnCards): Pair<String, String?> = when (kind) {
    Kinds.EMERGENCY -> (cards.emergency?.messages?.firstOrNull() ?: "") to null
    Kinds.SYMPTOMS -> cards.symptoms.firstOrNull()?.let { it.label + (it.detail?.let { d -> " · $d" } ?: "") }.orEmpty() to
        (if (cards.symptoms.size > 1) "+${cards.symptoms.size - 1}" else null)
    Kinds.CONDITIONS -> cards.conditions.firstOrNull()?.name.orEmpty() to cards.conditions.drop(1).firstOrNull()?.name
    Kinds.DOCTOR -> (cards.doctor?.let { doctorName(it) }.orEmpty()) to cards.doctor?.let { doctorWhen(it) }
    Kinds.TESTS -> stringResource(R.string.card_n_tests, cards.tests.size) to cards.tests.take(2).joinToString(", ") { it.name }
    Kinds.PLAN -> stringResource(R.string.card_n_steps, cards.carePlan.size) to cards.carePlan.firstOrNull()
    Kinds.CARE -> if (cards.selfCare.isNotEmpty()) stringResource(R.string.card_n_steps, cards.selfCare.size) to cards.selfCare.first()
        else stringResource(R.string.card_n_signs, cards.watchFor.size) to cards.watchFor.firstOrNull()
    Kinds.PROHIBITED_FOOD -> stringResource(R.string.card_n_foods, cards.prohibitedFood.size) to cards.prohibitedFood.firstOrNull()
    else -> cards.sources.firstOrNull()?.title.orEmpty() to (if (cards.sources.size > 1) "+${cards.sources.size - 1}" else null)
}

/**
 * Born from the answer: drops from the thread with a spring (scale 0.86 → 1 from its top-left corner, a little
 * overshoot), [index] × 90 ms after its answer. Plays once per [key] (kept across scrolling). Values are read only
 * in graphicsLayer, so the entrance never recomposes the card.
 */
fun Modifier.born(key: String, index: Int, enabled: Boolean = true): Modifier = composed {
    val reduced = Sushrut.motion.reduced
    var done by rememberSaveable(key) { mutableStateOf(reduced || !enabled) }
    val p = remember(key) { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(key) {
        if (!done) {
            delay(90L * index)
            p.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f))
            done = true
        }
    }
    graphicsLayer {
        val v = p.value
        alpha = v.coerceIn(0f, 1f)
        val s = 0.86f + 0.14f * v
        scaleX = s; scaleY = s
        translationY = (1f - v) * -14.dp.toPx()
        transformOrigin = TransformOrigin(0.08f, 0f)
    }
}

/**
 * One insight card: a medallion, the kicker and a one-line summary; tap to open it in place (spring), press to feel
 * it tilt. [glow] lights the edge while the answer about it is still arriving.
 */
@Composable
fun InsightCard(kind: String, cards: TurnCards, expanded: Boolean, onToggle: () -> Unit, actions: CardActions,
                modifier: Modifier = Modifier, glow: Float = 0f) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    val lk = look(kind, cards)
    val haptics = rememberHaptics()
    val shape = RoundedCornerShape(Radius.lg + 2.dp)
    val turn by animateFloatAsState(if (expanded) 180f else 0f, if (m.reduced) tween(0) else spring(dampingRatio = 0.55f, stiffness = 420f), label = "chev")
    val g by animateFloatAsState(glow, m.tween(360), label = "glow")
    val (title, sub) = summaryOf(kind, cards)
    val openLabel = stringResource(if (expanded) R.string.card_collapse else R.string.card_expand)
    Column(modifier.fillMaxWidth().tiltPress(haptic = null).glass(shape, lk.accent, glow = g)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .pressable(pressedScale = 1f, haptic = null) { haptics.play(Haptic.TAP); onToggle() }
            .semantics { stateDescription = openLabel }
            .padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(lk.accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(lk.icon, null, tint = lk.accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(stringResource(lk.kicker).uppercase(), style = Sushrut.type.labelSmall, color = lk.accent, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = Sushrut.type.titleSmall, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    sub?.let { Text(" · $it", style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            if (kind == Kinds.CONDITIONS) MiniLikelihood(cards.conditions)
            Box(Modifier.size(32.dp).graphicsLayer { rotationZ = turn }.clip(CircleShape).background(c.surfaceSunken), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.ExpandMore, null, tint = c.textMuted, modifier = Modifier.size(20.dp))
            }
        }
        AnimatedVisibility(expanded,
            enter = if (m.reduced) fadeIn(tween(0)) else expandVertically(spring(dampingRatio = 0.85f, stiffness = 380f), expandFrom = Alignment.Top) + fadeIn(tween(220, 60)),
            exit = if (m.reduced) fadeOut(tween(0)) else shrinkVertically(spring(dampingRatio = 1f, stiffness = 520f), shrinkTowards = Alignment.Top) + fadeOut(tween(140))) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (kind) {
                    Kinds.EMERGENCY -> cards.emergency?.let { EmergencyBody(it, actions) }
                    Kinds.SYMPTOMS -> SymptomsBody(cards.symptoms)
                    Kinds.CONDITIONS -> ConditionsBody(cards.conditions, actions)
                    Kinds.DOCTOR -> cards.doctor?.let { DoctorBody(it, cards.tests) }
                    Kinds.TESTS -> TestsBody(cards.tests)
                    Kinds.PLAN -> Checklist(cards.carePlan, c.ok)
                    Kinds.CARE -> CareBody(cards.selfCare, cards.watchFor)
                    Kinds.PROHIBITED_FOOD -> Checklist(cards.prohibitedFood, c.warn)
                    else -> SourcesBody(cards.sources)
                }
            }
        }
    }
}

/** Three tiny bars: how the top possibilities compare, readable while the card is folded. */
@Composable
private fun MiniLikelihood(conditions: List<ConditionDto>) {
    val c = Sushrut.colors
    Row(Modifier.height(18.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
        conditions.take(3).forEachIndexed { i, k ->
            val h = if (k.status == "less_likely") 0.3f else (1f - i * 0.28f).coerceAtLeast(0.3f)
            Box(Modifier.width(5.dp).fillMaxHeight(h).clip(CircleShape).background(if (i == 0) c.iris else c.iris.copy(alpha = 0.45f)))
        }
    }
}

/** A row of card actions (each a 44 dp pill; the first is the main one). */
@Composable
private fun Actions(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun RowScope.Action(text: String, icon: ImageVector, primary: Boolean = false, onClick: () -> Unit) {
    val c = Sushrut.colors
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
        .then(if (primary) Modifier.background(Brush.linearGradient(listOf(c.accent.copy(alpha = 0.85f), c.accent))) else Modifier.background(c.surfaceSunken))
        .pressable(pressedScale = 0.94f, onClick = onClick).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = if (primary) c.onAccent else c.text, modifier = Modifier.size(18.dp))
        Text(" $text", style = Sushrut.type.labelMedium, color = if (primary) c.onAccent else c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Bullet(text: String, dot: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Box(Modifier.padding(top = 8.dp).size(6.dp).background(dot, CircleShape))
        Text(text, style = Sushrut.type.bodyMedium, color = Sushrut.colors.text)
    }
}

@Composable
private fun EmergencyBody(card: EmergencyCard, actions: CardActions) {
    val ctx = LocalContext.current
    val c = Sushrut.colors
    val mental = card.kind == "mental_health"
    card.messages.forEach { Text(it, style = Sushrut.type.bodyLarge, color = c.text) }
    card.callNumbers.forEach { n ->
        SushrutButton(stringResource(R.string.call_number, n), { open(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))) },
            Modifier.fillMaxWidth(), Icons.Filled.Call, if (mental) ButtonTone.PRIMARY else ButtonTone.DANGER)
    }
    if (!mental) SushrutButton(stringResource(R.string.card_hospitals), actions.emergency, Modifier.fillMaxWidth(), Icons.Filled.LocalHospital, ButtonTone.SECONDARY)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SymptomsBody(symptoms: List<SymptomChip>) {
    val c = Sushrut.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        symptoms.forEach { s ->
            val severe = s.severity?.lowercase()?.let { "sev" in it || "high" in it } == true
            Row(Modifier.clip(RoundedCornerShape(Radius.md)).background(if (severe) c.warnSoft else c.accentSoft)
                .padding(horizontal = Spacing.md, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Box(Modifier.size(7.dp).background(if (severe) c.warn else c.accent, CircleShape))
                Column {
                    Text(s.label, style = Sushrut.type.labelMedium, color = c.text)
                    listOfNotNull(s.detail, s.severity).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                        Text(it, style = Sushrut.type.bodySmall, color = c.textMuted)
                    }
                }
            }
        }
    }
}

/** Possibilities, most likely first, with springy likelihood bars; tap one to ask about it. */
@Composable
private fun ConditionsBody(conditions: List<ConditionDto>, actions: CardActions) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    conditions.forEachIndexed { i, k ->
        val less = k.status == "less_likely"
        val target = if (less) 0.22f else (0.9f - i * 0.17f).coerceIn(0.3f, 0.9f)
        var go by rememberSaveable(k.name) { mutableStateOf(m.reduced) }
        LaunchedEffect(k.name) { delay(80L + 70L * i); go = true }
        val fill by animateFloatAsState(if (go) target else 0f, m.gentleSpring(), label = "likely")
        val askText = stringResource(R.string.card_ask_about, k.name)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.md)).pressable(pressedScale = 0.98f) { actions.ask(askText) }
            .padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(k.name, style = Sushrut.type.titleSmall, color = if (less) c.textMuted else c.text, modifier = Modifier.weight(1f))
                val arrow = when (k.trend) { "up" -> "↑"; "down" -> "↓"; else -> "" }
                if (arrow.isNotEmpty()) Text(arrow, style = Sushrut.type.labelLarge, color = if (k.trend == "down") c.textMuted else c.iris)
                Text("  " + stringResource(R.string.card_ask), style = Sushrut.type.labelMedium, color = c.accent)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(c.irisSoft)) {
                Box(Modifier.fillMaxWidth(fill).fillMaxHeight().clip(CircleShape).background(Brush.horizontalGradient(listOf(c.blush, c.iris))))
            }
            if (k.supporting.isNotEmpty()) Text(k.supporting.take(3).joinToString(" · "), style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 2)
        }
    }
}

/** The doctor's plain title: "Neurologist", never "Neurologist — DM Neurology". */
internal fun doctorName(d: DoctorCard) = d.doctorTitle.ifBlank { d.title.substringBefore(" — ") }

/** How soon, short enough for a pill. */
@Composable
internal fun doctorWhen(d: DoctorCard) = stringResource(when (d.urgency) {
    "emergency" -> R.string.when_emergency; "priority" -> R.string.when_priority; else -> R.string.when_routine })

/** One short reason: the symptom pattern the rules matched (the engine's long sentence stays in Details / Share). */
internal fun doctorReason(d: DoctorCard): String {
    val cut = listOf(" — this fits", " points clearly to", ". A ").map { d.why.indexOf(it) }.filter { it > 0 }.minOrNull()
    val r = (if (cut != null) d.why.substring(0, cut) else d.why.substringBefore(". ")).trim().trimEnd('.', ';')
    return r.replace("; ", ", ").replaceFirstChar { it.uppercase() }
}

/** Who to see, how soon and why — the same four lines every time — with Remind me (calendar), Nearby (maps) and Share. */
@Composable
private fun DoctorBody(d: DoctorCard, tests: List<TestDto>) {
    val c = Sushrut.colors
    val ctx = LocalContext.current
    val accent = when (d.urgency) { "emergency" -> c.danger; "priority" -> c.warn; else -> c.info }
    val name = doctorName(d)
    val tier = when (d.tier) { "dm_mch" -> stringResource(R.string.tier_super); "md_ms_dnb" -> stringResource(R.string.tier_specialist); else -> stringResource(R.string.tier_gp) }
    val qual = d.qualification.ifBlank { d.department }.replace(" / ", " or ")
    val soon = doctorWhen(d)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name, style = Sushrut.type.titleLarge, color = c.text)
        Text("$qual · $tier", style = Sushrut.type.bodySmall, color = c.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Row(Modifier.clip(CircleShape).background(accent.copy(alpha = 0.12f)).padding(horizontal = Spacing.md, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Filled.Schedule, null, tint = accent, modifier = Modifier.size(16.dp))
        Text(soon, style = Sushrut.type.labelMedium, color = accent)
    }
    Text(stringResource(R.string.card_why_short, doctorReason(d)), style = Sushrut.type.bodyMedium, color = c.text, maxLines = 3,
        overflow = TextOverflow.Ellipsis)
    val visit = stringResource(R.string.card_visit_title, name)
    val subject = stringResource(R.string.card_share_subject)
    val share = buildString {
        appendLine(visit); appendLine("$qual · $tier"); appendLine(d.timing); appendLine(d.why)
        if (tests.isNotEmpty()) appendLine("Tests: " + tests.joinToString { it.name })
        if (d.carry.isNotEmpty()) appendLine("Carry: " + d.carry.joinToString())
    }
    Actions {
        Action(stringResource(R.string.card_remind), Icons.Filled.Event, primary = true) { remind(ctx, visit, share, d.urgency) }
        Action(stringResource(R.string.card_nearby), Icons.Filled.Place) { nearby(ctx, name) }
        Action(stringResource(R.string.card_share), Icons.Filled.Share) { shareText(ctx, subject, share) }
    }
    // The rest (exact timing advice, an alternative, what to carry) folds away under Details
    if (d.alternative != null || d.carry.isNotEmpty()) {
        var more by rememberSaveable(d.title) { mutableStateOf(false) }
        Text(stringResource(if (more) R.string.card_hide_details else R.string.card_details), style = Sushrut.type.labelMedium, color = c.textMuted,
            modifier = Modifier.clip(CircleShape).pressable { more = !more }.padding(horizontal = 4.dp, vertical = 8.dp))
        AnimatedVisibility(more, enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 380f)) + fadeIn(),
            exit = shrinkVertically(spring(stiffness = 600f)) + fadeOut()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(d.timing, style = Sushrut.type.bodySmall, color = c.textMuted)
                d.alternative?.let { Text(stringResource(R.string.card_alternative, it), style = Sushrut.type.bodySmall, color = c.textMuted) }
                if (d.carry.isNotEmpty()) { SectionLabel(stringResource(R.string.card_carry)); d.carry.take(4).forEach { Bullet(it, accent) } }
            }
        }
    }
}

@Composable
private fun TestsBody(tests: List<TestDto>) {
    val c = Sushrut.colors
    val ctx = LocalContext.current
    listOf("Urgent" to R.string.tests_urgent, "Routine" to R.string.tests_first, "Conditional" to R.string.tests_if_needed).forEach { (p, label) ->
        val group = tests.filter { it.priority == p }
        if (group.isNotEmpty()) {
            SectionLabel(stringResource(label))
            group.forEach { t ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.md)).background(c.surfaceSunken.copy(alpha = 0.7f)).padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(t.name, style = Sushrut.type.titleSmall, color = if (p == "Urgent") c.danger else c.text)
                    Text(t.why, style = Sushrut.type.bodyMedium, color = c.text)
                    Text(stringResource(R.string.interpreted_by, t.interpretedBy), style = Sushrut.type.bodySmall, color = c.textMuted)
                    t.note?.let { Text(it, style = Sushrut.type.bodySmall, color = c.warn) }
                }
            }
        }
    }
    val names = tests.joinToString { it.name }
    val title = stringResource(R.string.card_tests_title, names)
    val subject = stringResource(R.string.card_share_subject)
    Actions {
        Action(stringResource(R.string.card_remind), Icons.Filled.Event, primary = true) { remind(ctx, title, tests.joinToString("\n") { "${it.name}: ${it.why}" }, "routine") }
        Action(stringResource(R.string.card_share), Icons.Filled.Share) { shareText(ctx, subject, title + "\n" + tests.joinToString("\n") { "• ${it.name}" }) }
    }
}

/** Steps to tick off (spring fill, colour shift, a haptic); a personal aid on this screen, not part of the record. */
@Composable
private fun Checklist(steps: List<String>, accent: Color) {
    val c = Sushrut.colors
    val m = Sushrut.motion
    steps.forEachIndexed { i, s ->
        var done by rememberSaveable(s) { mutableStateOf(false) }
        val fill by animateColorAsState(if (done) accent else accent.copy(alpha = 0.14f), m.stateSpring(), label = "stepFill")
        val ink by animateColorAsState(if (done) c.textMuted else c.text, m.stateSpring(), label = "stepInk")
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(Radius.md))
            .pressable(role = Role.Checkbox, pressedScale = 0.98f) { done = !done }
            .semantics { stateDescription = if (done) "done" else "to do" },
            horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
                if (done) Icon(Icons.Filled.Check, null, tint = c.onAccent, modifier = Modifier.size(16.dp))
                else Text("${i + 1}", style = Sushrut.type.labelMedium, color = accent)
            }
            Text(s, style = Sushrut.type.bodyMedium.copy(textDecoration = if (done) TextDecoration.LineThrough else null), color = ink, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun CareBody(selfCare: List<String>, watchFor: List<String>) {
    val c = Sushrut.colors
    if (selfCare.isNotEmpty()) Checklist(selfCare, c.ok)
    if (watchFor.isNotEmpty()) {
        if (selfCare.isNotEmpty()) SectionLabel(stringResource(R.string.card_watch_for))
        watchFor.forEach { Bullet(it, c.danger) }
    }
}

@Composable
private fun SourcesBody(sources: List<ai.sushrut.conversation.SourceDto>) {
    val c = Sushrut.colors
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    sources.forEach { s ->
        val label = (if (s.n > 0) "[${s.n}] " else "") + s.title
        if (s.url != null) Text(label, style = Sushrut.type.bodyMedium, color = c.accent,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(Radius.sm)).pressable(pressedScale = 0.98f) { uri.openUri(s.url!!) }.padding(vertical = 10.dp))
        else Text(label, style = Sushrut.type.bodyMedium, color = c.textMuted)
    }
}

// ---- real actions

private fun open(ctx: Context, intent: Intent) {
    runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
        android.widget.Toast.makeText(ctx, ctx.getString(R.string.card_no_app), android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** A calendar entry (the person picks the time): tomorrow 10:00, or in 2 days for a routine visit. */
private fun remind(ctx: Context, title: String, notes: String, urgency: String) {
    val day = LocalDate.now().plusDays(if (urgency == "routine") 2 else 1)
    val start = day.atTime(10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    open(ctx, Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, title).putExtra(CalendarContract.Events.DESCRIPTION, notes)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 3_600_000L))
}

private fun nearby(ctx: Context, what: String) =
    open(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode("$what near me"))))

private fun shareText(ctx: Context, subject: String, text: String) =
    open(ctx, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text.trim()), subject))

/** Emergency / mental-health card in full (History and the board). */
@Composable
fun EmergencyCardView(card: EmergencyCard, onNearby: () -> Unit = {}) {
    InsightCard(Kinds.EMERGENCY, TurnCards(emergency = card), expanded = true, onToggle = {}, actions = CardActions(emergency = onNearby),
        glow = if (card.kind == "mental_health") 0.3f else 1f)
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
