package ai.sushrut.app.ui.scan

import ai.sushrut.ai.MedicinePrice
import ai.sushrut.ai.Pricing
import ai.sushrut.app.R
import ai.sushrut.clinical.LabPanels
import ai.sushrut.data.Dosing
import ai.sushrut.data.LabValue
import ai.sushrut.data.Readings
import ai.sushrut.data.RxMedicine
import ai.sushrut.designsystem.SectionLabel
import ai.sushrut.designsystem.Spacing
import ai.sushrut.designsystem.Sushrut
import ai.sushrut.designsystem.SushrutCard
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.WbTwilight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The price of one prescribed medicine while it is looked up on the server. */
sealed interface PriceState {
    data object Loading : PriceState
    data class Found(val price: MedicinePrice) : PriceState
    data object None : PriceState
}

internal fun rupees(v: Double): String = String.format(Locale.ROOT, if (v < 10) "%.2f" else "%.0f", v)

@Composable
internal fun slotLabel(s: Dosing.Slot): String = stringResource(when (s) {
    Dosing.Slot.MORNING -> R.string.slot_morning
    Dosing.Slot.AFTERNOON -> R.string.slot_afternoon
    Dosing.Slot.NIGHT -> R.string.slot_night
    Dosing.Slot.BEDTIME -> R.string.slot_bedtime
})

@Composable
internal fun mealLabel(m: Dosing.Meal): String = stringResource(when (m) {
    Dosing.Meal.BEFORE -> R.string.meal_before
    Dosing.Meal.AFTER -> R.string.meal_after
    Dosing.Meal.WITH -> R.string.meal_with
    Dosing.Meal.EMPTY -> R.string.meal_empty
})

private fun slotIcon(s: Dosing.Slot): ImageVector = when (s) {
    Dosing.Slot.MORNING -> Icons.Filled.WbTwilight
    Dosing.Slot.AFTERNOON -> Icons.Filled.WbSunny
    Dosing.Slot.NIGHT -> Icons.Filled.NightsStay
    Dosing.Slot.BEDTIME -> Icons.Filled.Bedtime
}

/**
 * When in the day to take a medicine: a tile for each time of day (lit with how much when it is taken then) and
 * before or after food. While checking, tapping a tile or a food choice changes it (and the reminder times with it).
 */
@Composable
internal fun WhenToTake(m: RxMedicine, editable: Boolean, onChange: (RxMedicine) -> Unit) {
    val c = Sushrut.colors
    val s = Dosing.schedule(m)
    SectionLabel(stringResource(R.string.dose_when))
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Dosing.Slot.entries.forEach { slot ->
            val dose = s.doses.firstOrNull { it.slot == slot }
            val on = dose != null
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.weight(1f).clip(shape)
                    .background(if (on) c.accentSoft else c.surfaceSunken)
                    .border(1.dp, if (on) c.accent else c.outline, shape)
                    .then(if (editable) Modifier.clickable(role = Role.Checkbox) {
                        val next = if (on) s.slots - slot else s.slots + slot
                        onChange(m.copy(slots = next.sorted().map { it.key }.ifEmpty { listOf("none") }))
                    } else Modifier)
                    .padding(vertical = Spacing.sm, horizontal = Spacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(slotIcon(slot), contentDescription = null, tint = if (on) c.accent else c.textMuted, modifier = Modifier.size(20.dp))
                Text(slotLabel(slot), style = Sushrut.type.labelSmall, color = if (on) c.text else c.textMuted, maxLines = 1, textAlign = TextAlign.Center)
                Text(dose?.amount ?: "–", style = Sushrut.type.titleMedium, color = if (on) c.text else c.textMuted)
            }
        }
    }
    if (s.doses.isEmpty()) Text(stringResource(R.string.dose_not_written), style = Sushrut.type.bodyMedium, color = c.warn)
    if (editable) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            listOf(Dosing.Meal.BEFORE, Dosing.Meal.AFTER, Dosing.Meal.EMPTY).forEach { meal ->
                MealPill(mealLabel(meal), s.meal == meal, Modifier.weight(1f)) {
                    onChange(m.copy(meal = if (s.meal == meal) "" else meal.key))
                }
            }
        }
    } else s.meal?.let { Text(mealLabel(it), style = Sushrut.type.bodyMedium, color = c.text) }
}

@Composable
private fun MealPill(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Sushrut.colors
    val shape = RoundedCornerShape(50)
    Text(text, style = Sushrut.type.labelMedium, color = if (selected) c.onAccent else c.text, maxLines = 2, textAlign = TextAlign.Center,
        modifier = modifier.clip(shape).background(if (selected) c.accent else c.surfaceSunken).border(1.dp, if (selected) c.accent else c.outline, shape)
            .clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = Spacing.sm, vertical = Spacing.sm))
}

/** A dose line for a reminder's notification: how much, and before or after food ("½ · After food"). */
@Composable
internal fun doseLine(m: RxMedicine): String {
    val s = Dosing.schedule(m)
    val amounts = s.doses.map { it.amount }.distinct()
    return listOfNotNull(amounts.singleOrNull()?.takeIf { it != "1" }, s.meal?.let { mealLabel(it) }).joinToString(" · ")
}

/**
 * What one prescribed medicine costs: each, the MRP of the pack, the whole course, and the cheapest medicine with the
 * same salts and strength (Jan Aushadhi first) with what it would save. Switching is the doctor's or pharmacist's call.
 */
@Composable
internal fun PriceBlock(m: RxMedicine, price: PriceState?, onAll: (() -> Unit)?) {
    val c = Sushrut.colors
    when {
        m.productId.isBlank() -> { if (m.matchBand == "confirm") Text(stringResource(R.string.price_not_linked), style = Sushrut.type.bodyMedium, color = c.textMuted); return }
        price == null -> return
        price == PriceState.Loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            CircularProgressIndicator(Modifier.size(16.dp), color = c.accent, strokeWidth = 2.dp)
            Text(stringResource(R.string.price_loading), style = Sushrut.type.bodyMedium, color = c.textMuted)
        }
        price == PriceState.None -> Text(stringResource(R.string.price_none), style = Sushrut.type.bodyMedium, color = c.textMuted)
        price is PriceState.Found -> {
            val p = price.price.product
            val perDay = Dosing.schedule(m).perDay
            Column(Modifier.fillMaxWidth().background(c.surfaceSunken, RoundedCornerShape(14.dp)).padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Icon(Icons.Filled.Sell, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
                    Text(listOfNotNull(p.perUnit?.let { stringResource(R.string.cat_per_unit, rupees(it)) }, p.mrp?.let { stringResource(R.string.cat_mrp, rupees(it)) })
                        .joinToString(" · "), style = Sushrut.type.titleMedium, color = c.text, modifier = Modifier.weight(1f))
                    if (p.janAushadhi) Text(stringResource(R.string.cat_janaushadhi), style = Sushrut.type.labelMedium, color = c.ok)
                }
                val course = Pricing.course(p.perUnit, perDay, m.durationDays, p.form)
                if (course != null) Text(stringResource(R.string.price_course, rupees(course), m.durationDays!!), style = Sushrut.type.bodyMedium, color = c.textMuted)
                price.price.cheaper?.let { ch ->
                    Text(stringResource(R.string.price_cheaper, ch.name, rupees(ch.perUnit!!)), style = Sushrut.type.bodyMedium, color = c.ok)
                    val cheapCourse = Pricing.course(ch.perUnit, perDay, m.durationDays, ch.form)
                    if (course != null && cheapCourse != null && course - cheapCourse >= 1)
                        Text(stringResource(R.string.price_save, rupees(course - cheapCourse)), style = Sushrut.type.bodyMedium, color = c.ok)
                    Text(stringResource(R.string.price_switch_note), style = Sushrut.type.labelMedium, color = c.textMuted)
                }
                if (onAll != null) Text(stringResource(R.string.cat_open), style = Sushrut.type.labelLarge, color = c.accent,
                    modifier = Modifier.clickable(role = Role.Button, onClick = onAll).padding(vertical = Spacing.xs))
            }
        }
    }
}

/** The whole prescription's cost for the days written, and with the cheapest same-salt choices. */
@Composable
internal fun RxTotal(meds: List<RxMedicine>, prices: Map<String, PriceState>) {
    val c = Sushrut.colors
    var total = 0.0; var cheapest = 0.0; var priced = 0
    meds.forEach { m ->
        val p = (prices[m.productId] as? PriceState.Found)?.price ?: return@forEach
        val perDay = Dosing.schedule(m).perDay
        val course = Pricing.course(p.product.perUnit, perDay, m.durationDays, p.product.form) ?: return@forEach
        priced++; total += course
        cheapest += p.cheaper?.let { Pricing.course(it.perUnit, perDay, m.durationDays, it.form) }?.coerceAtMost(course) ?: course
    }
    if (priced == 0) return
    SushrutCard(Modifier.fillMaxWidth(), tint = c.infoSoft) {
        Text(stringResource(R.string.rx_total_title), style = Sushrut.type.labelLarge, color = c.textMuted)
        Text(stringResource(R.string.rx_total_body, rupees(total)), style = Sushrut.type.titleLarge, color = c.text)
        if (total - cheapest >= 1) Text(stringResource(R.string.rx_total_cheaper, rupees(cheapest)), style = Sushrut.type.bodyLarge, color = c.ok)
        if (priced < meds.size) Text(stringResource(R.string.rx_total_partial, priced, meds.size), style = Sushrut.type.bodyMedium, color = c.textMuted)
        Text(stringResource(R.string.rx_price_note), style = Sushrut.type.labelMedium, color = c.textMuted)
    }
}

/** Reminder times labelled with their time of day ("Morning 7:30 AM, Night 7:30 PM"). */
@Composable
internal fun reminderTimes(m: RxMedicine): String {
    val fmt = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
    val names = Dosing.Slot.entries.associateWith { slotLabel(it) }
    return Dosing.times(m).joinToString(", ") { "${names.getValue(Dosing.Slot.around(it))} ${fmt.format(it)}" }
}

// ---------------------------------------------------------------- lab report

internal fun labRow(v: LabValue) = LabPanels.Row(v.test, Readings.number(v.value), v.refLow, v.refHigh, v.flag, v.check)

@Composable
internal fun panelLabel(p: LabPanels.Panel): String = stringResource(when (p) {
    LabPanels.Panel.BLOOD_COUNT -> R.string.lab_panel_blood_count
    LabPanels.Panel.SUGAR -> R.string.lab_panel_sugar
    LabPanels.Panel.KIDNEY -> R.string.lab_panel_kidney
    LabPanels.Panel.LIVER -> R.string.lab_panel_liver
    LabPanels.Panel.LIPIDS -> R.string.lab_panel_lipids
    LabPanels.Panel.THYROID -> R.string.lab_panel_thyroid
    LabPanels.Panel.VITAMINS -> R.string.lab_panel_vitamins
    LabPanels.Panel.MINERALS -> R.string.lab_panel_minerals
    LabPanels.Panel.INFLAMMATION -> R.string.lab_panel_inflammation
    LabPanels.Panel.URINE -> R.string.lab_panel_urine
    LabPanels.Panel.OTHER -> R.string.lab_panel_other
})

/** The report at a glance: how many values, how many outside their range, how many to check, and what to do next. */
@Composable
internal fun LabSummary(lab: String, date: String, r: LabPanels.Report) {
    val c = Sushrut.colors
    SushrutCard(Modifier.fillMaxWidth(), tint = when { r.far > 0 -> c.dangerSoft; r.outside > 0 -> c.warnSoft; else -> c.okSoft }) {
        if (lab.isNotBlank() || date.isNotBlank())
            Text(listOf(lab, date).filter { it.isNotBlank() }.joinToString(" · "), style = Sushrut.type.labelLarge, color = c.textMuted)
        Text(listOfNotNull(stringResource(R.string.scan_results_count, r.total),
            r.outside.takeIf { it > 0 }?.let { stringResource(R.string.scan_abnormal, it) }).joinToString(" · "),
            style = Sushrut.type.titleLarge, color = if (r.outside > 0) c.warn else c.text)
        Text(stringResource(when { r.far > 0 -> R.string.lab_next_far; r.outside > 0 -> R.string.lab_next_outside; else -> R.string.lab_next_normal }),
            style = Sushrut.type.bodyLarge, color = c.text)
        if (r.check > 0) Text(stringResource(R.string.lab_check_count, r.check), style = Sushrut.type.bodyMedium, color = c.warn)
    }
}

/** A panel's heading: its name and how many of its values are outside their range. */
@Composable
internal fun PanelHeading(g: LabPanels.Group) {
    val c = Sushrut.colors
    Row(Modifier.fillMaxWidth().padding(top = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Text(panelLabel(g.panel), style = Sushrut.type.titleMedium, color = c.text, modifier = Modifier.weight(1f))
        if (g.outside > 0) Text(stringResource(R.string.scan_abnormal, g.outside), style = Sushrut.type.labelMedium, color = c.warn)
    }
}

/**
 * Where a value sits on its range: the middle half of the bar is the usual range (green), either side is below or
 * above it, and a dot marks the value (amber outside the range, red when far out).
 */
@Composable
internal fun RangeBar(v: LabPanels.Value) {
    val c = Sushrut.colors
    val pos = v.position ?: return
    val dot = when { v.far -> c.danger; v.status.outside -> c.warn; else -> c.ok }
    Canvas(Modifier.fillMaxWidth().height(14.dp)) {
        val h = 6.dp.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2)
        drawRoundRect(c.outline, Offset(0f, y), Size(size.width, h), r)
        val (from, to) = when {
            v.row.low != null && v.row.high != null -> 0.25f to 0.75f
            v.row.high != null -> 0f to 0.75f
            else -> 0.25f to 1f
        }
        drawRoundRect(c.ok.copy(alpha = 0.55f), Offset(size.width * from, y), Size(size.width * (to - from), h), r)
        val x = (size.width * pos.toFloat()).coerceIn(size.height / 2, size.width - size.height / 2)
        drawCircle(c.surface, size.height / 2, Offset(x, size.height / 2))
        drawCircle(dot, size.height / 2 - 2.dp.toPx(), Offset(x, size.height / 2))
    }
}

/** "35% above the range" for a value outside it. */
@Composable
internal fun howFarText(v: LabPanels.Value): String? {
    val pct = v.percentOutside ?: return null
    return when (v.status) {
        LabPanels.Status.HIGH -> stringResource(R.string.lab_above, pct)
        LabPanels.Status.LOW -> stringResource(R.string.lab_below, pct)
        else -> null
    }
}

/** What a medicine contains ("Contains Metformin 500 mg"): from the medicine list, else from its priced product. */
@Composable
internal fun Contains(m: RxMedicine, prices: Map<String, PriceState>) {
    val salts = m.salts.ifBlank { (prices[m.productId] as? PriceState.Found)?.price?.product?.composition.orEmpty() }
    if (salts.isNotBlank()) Text(stringResource(R.string.scan_contains, salts), style = Sushrut.type.bodyMedium, color = Sushrut.colors.text)
}
