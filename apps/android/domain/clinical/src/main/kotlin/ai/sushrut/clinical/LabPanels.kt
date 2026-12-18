package ai.sushrut.clinical

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A lab report laid out to be read: values grouped by panel (blood count, sugar, kidney, liver, ...), panels with a
 * value outside its range first, and for each value where it sits on its range (for a bar) and how far out it is.
 * The same rules as the server's readout (services/api/app/clinical/readout.py: panel_of, status_of, bar_position,
 * how_far), so a report reads alike on the phone and the website. A range only says whether a number is usual: it
 * names no diagnosis.
 */
object LabPanels {
    const val FAR_FACTOR = 2.0

    enum class Panel(val key: String, pattern: String?) {
        BLOOD_COUNT("blood_count", "h(a)?emoglobin|\\bhb\\b|wbc|leu[ck]ocyte|platelet|\\brbc\\b|erythrocyte|\\bpcv\\b|" +
            "h(a)?ematocrit|\\bmcv\\b|\\bmch|\\brdw\\b|\\bmpv\\b|neutrophil|lymphocyte|eosinophil|monocyte|basophil|\\besr\\b|" +
            "sedimentation|\\btlc\\b|\\bdlc\\b"),
        SUGAR("sugar", "glucose|sugar|hba1c|glycated|glycosylated|\\bfbs\\b|\\bppbs\\b|\\brbs\\b"),
        KIDNEY("kidney", "creatinine|urea|\\bbun\\b|uric acid|egfr|\\bgfr\\b|sodium|potassium|chloride|bicarbonate|electrolyte"),
        LIVER("liver", "bilirubin|sgpt|sgot|\\balt\\b|\\bast\\b|alkaline phosphatase|\\balp\\b|\\bggt\\b|gamma|albumin|globulin|" +
            "total protein|a/g ratio"),
        LIPIDS("lipids", "cholesterol|\\bhdl\\b|\\bldl\\b|\\bvldl\\b|triglyceride|lipid"),
        THYROID("thyroid", "\\btsh\\b|thyroid|\\bt3\\b|\\bt4\\b|thyroxine|triiodothyronine"),
        VITAMINS("vitamins", "vitamin|cobalamin|folate|ferritin|\\biron\\b|\\btibc\\b|transferrin"),
        MINERALS("minerals", "calcium|phosphorus|magnesium"),
        INFLAMMATION("inflammation", "\\bcrp\\b|c.reactive"),
        URINE("urine", "urine|urinary|pus cell|epithelial|cast|crystal|specific gravity"),
        OTHER("other", null);

        val regex: Regex? = pattern?.let { Regex(it, RegexOption.IGNORE_CASE) }
    }

    enum class Status { HIGH, LOW, CHECK, NORMAL, NO_RANGE, NO_VALUE;
        val outside: Boolean get() = this == HIGH || this == LOW
    }

    /** One row as read: [check] is a plausibility mark ("" when it reads as possible). */
    data class Row(val name: String, val value: Double?, val low: Double?, val high: Double?, val flag: String? = null, val check: String = "")

    data class Value(val index: Int, val row: Row, val panel: Panel, val status: Status, val position: Double?,
                     val percentOutside: Int?, val far: Boolean)

    data class Group(val panel: Panel, val values: List<Value>) {
        val outside: Int get() = values.count { it.status.outside }
    }

    data class Report(val panels: List<Group>, val total: Int, val outside: Int, val far: Int, val check: Int)

    fun panelOf(name: String): Panel = Panel.entries.firstOrNull { it.regex?.containsMatchIn(name) == true } ?: Panel.OTHER

    /** The report's own H/L wins over the range. */
    fun status(value: Double?, low: Double?, high: Double?, flag: String?): Status {
        when (flag?.uppercase()?.take(1)) { "H" -> return Status.HIGH; "L" -> return Status.LOW }
        if (value == null) return Status.NO_VALUE
        if (high != null && value > high) return Status.HIGH
        if (low != null && value < low) return Status.LOW
        if (low == null && high == null) return Status.NO_RANGE
        return Status.NORMAL
    }

    /** Where the value sits on a bar whose middle half is the usual range (0..1, clamped); null without a range. */
    fun barPosition(value: Double?, low: Double?, high: Double?): Double? {
        value ?: return null
        val p = when {
            low != null && high != null && high > low -> 0.25 + 0.5 * (value - low) / (high - low)
            high != null && high > 0 -> 0.75 * value / high                         // "up to X": the left three quarters
            low != null && low > 0 -> if (value < low) 0.25 * value / low else 0.25 + 0.5 * minOf(1.0, (value - low) / low)
            else -> return null
        }
        return (Math.round(p.coerceIn(0.0, 1.0) * 1000) / 1000.0)
    }

    /** Percent beyond the nearest limit, and whether it is far out (at least double the top or at most half the bottom). */
    fun howFar(status: Status, value: Double?, low: Double?, high: Double?): Pair<Int?, Boolean> {
        value ?: return null to false
        if (status == Status.HIGH && high != null && high != 0.0) return ((value - high) / abs(high) * 100).roundToInt() to (value >= FAR_FACTOR * high)
        if (status == Status.LOW && low != null && low != 0.0) return ((low - value) / abs(low) * 100).roundToInt() to (value <= low / FAR_FACTOR)
        return null to false
    }

    private fun order(s: Status) = when (s) { Status.HIGH, Status.LOW -> 0; Status.CHECK -> 1; Status.NORMAL -> 2; Status.NO_RANGE -> 3; Status.NO_VALUE -> 4 }

    fun value(index: Int, r: Row): Value {
        val st = if (r.check.isNotBlank()) Status.CHECK else status(r.value, r.low, r.high, r.flag)
        val (pct, far) = howFar(st, r.value, r.low, r.high)
        return Value(index, r, panelOf(r.name), st, if (st == Status.CHECK) null else barPosition(r.value, r.low, r.high), pct, far)
    }

    /** Panels in the order a report prints them, those with a value outside its range first; within a panel the
     *  values outside their range first, then those to check, then the rest. [Value.index] is the row's place in [rows]. */
    fun report(rows: List<Row>): Report {
        val values = rows.mapIndexed(::value)
        val groups = values.groupBy { it.panel }.map { (p, vs) -> Group(p, vs.sortedBy { order(it.status) }) }
            .sortedWith(compareBy({ it.outside == 0 }, { it.panel.ordinal }))
        val outside = values.filter { it.status.outside }
        return Report(groups, values.size, outside.size, outside.count { it.far }, values.count { it.status == Status.CHECK })
    }
}
