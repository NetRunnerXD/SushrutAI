package ai.sushrut.clinical

import ai.sushrut.clinical.data.ExtractData as X
import ai.sushrut.clinical.data.TemporalData as T
import ai.sushrut.clinical.data.VitalsData as V
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.round

/** Ports of `clinical/temporal.py`, `assistant/actions.py::parse_vitals` and `clinical/extract.py::extract_deterministic`. */

data class Temporal(
    val reportedOnset: String? = null,
    val durationText: String? = null,
    val durationDays: Double? = null,
    val frequency: String? = null,
    val progression: String = "unknown",
    val isApproximate: Boolean = false,
    val isTemporalUncertain: Boolean = true,
)

data class Symptom(
    val name: String,
    val originalStatement: String,
    val location: String?,
    val severity: String,
    val triggers: List<String>,
    val relievingFactors: List<String>,
    val functionalImpact: String?,
    val temporal: Temporal,
    val present: Boolean,
) {
    val duration: String? get() = temporal.durationText
    val frequency: String? get() = temporal.frequency
    val progression: String get() = temporal.progression
}

data class Vital(val type: String, val value: Double, val unit: String, val isEstimate: Boolean)
data class Medication(val reportedName: String, val normalizedName: String?, val unidentified: Boolean,
                      val prescribedOrSelf: String, val effectiveness: String)
data class HistoryItem(val category: String, val normalizedName: String)

data class Extraction(
    val normalizedText: String,
    val symptoms: List<Symptom>,
    val negatedSymptoms: List<Symptom>,
    val medications: List<Medication>,
    val allergies: List<String>,
    val history: List<HistoryItem>,
    val vitals: List<Vital>,
    val ageYears: Double?,
    val occupation: String?,
    val hydration: String?,
)

internal fun pyRound(x: Double, digits: Int): Double {
    val f = Math.pow(10.0, digits.toDouble())
    return round(x * f) / f
}

internal fun translate(s: String, from: String, to: String): String {
    val sb = StringBuilder(s.length)
    for (ch in s) { val i = from.indexOf(ch); sb.append(if (i >= 0) to[i] else ch) }
    return sb.toString()
}

object TemporalExtractor {
    // Same tables as temporal.py (including its mixed Devanagari/Bengali digit row).
    private const val BN = "০১২৩৪৫৬৭৮৯"
    private const val HI = "०१२३४৫६७८९"
    private const val ASCII = "0123456789"

    private fun normDigits(t: String) = translate(translate(t, BN, ASCII), HI, ASCII)

    fun progression(text: String): String = when {
        T.RESOLVED.containsMatchIn(text) -> "resolved"
        T.WORSENING.containsMatchIn(text) -> "worsening"
        T.IMPROVING.containsMatchIn(text) -> "improving"
        T.STABLE.containsMatchIn(text) -> "stable"
        else -> "unknown"
    }

    fun frequency(text: String): String? =
        T.FREQUENCY.filter { it.pattern.containsMatchIn(text) }.map { it.label }.takeIf { it.isNotEmpty() }?.joinToString(", ")

    private fun toDays(amount: Double, unit: String) = when (unit) {
        "minutes" -> amount / (24 * 60); "hours" -> amount / 24.0; "weeks" -> amount * 7.0
        "months" -> amount * 30.0; "years" -> amount * 365.0; else -> amount
    }

    private fun daysBetween(from: LocalDateTime, to: LocalDateTime) =
        pyRound(maxOf(0.0, ChronoUnit.SECONDS.between(from, to) / 86400.0), 2)

    fun extract(text: String, ref: LocalDateTime): Temporal {
        val t = normDigits(text)
        val prog = progression(t)
        val freq = frequency(t)
        if (T.YESTERDAY_MORNING.containsMatchIn(t)) {
            val onset = ref.minusDays(1).withHour(8).withMinute(0).withSecond(0).withNano(0)
            val d = daysBetween(onset, ref)
            return Temporal("yesterday morning", "since yesterday morning (~$d days)", d, freq, prog, true, false)
        }
        if (T.YESTERDAY_NIGHT.containsMatchIn(t)) {
            val onset = ref.minusDays(1).withHour(21).withMinute(0).withSecond(0).withNano(0)
            return Temporal("last night", "since last night", daysBetween(onset, ref), freq, prog, true, false)
        }
        if (T.THIS_MORNING.containsMatchIn(t)) {
            val onset = ref.withHour(8).withMinute(0).withSecond(0).withNano(0)
            return Temporal("this morning", "since this morning", daysBetween(onset, ref), freq, prog, true, false)
        }
        T.DURATION_EXACT.find(t)?.let { m ->
            val rawNum = m.group(1).lowercase()
            val unit = T.UNIT_MAP[m.group(2).lowercase()] ?: "days"
            val amount = rawNum.asNumberOrNull() ?: T.NUM_WORDS[rawNum] ?: 0.0
            if (amount > 0 && amount <= 3650) {
                val days = pyRound(toDays(amount, unit), 2)
                val tooBroad = unit == "years" && amount >= 1
                val amtText = if (amount % 1.0 == 0.0) amount.toLong().toString() else amount.toString()
                return Temporal(m.group().trim(), "$amtText $unit", days, freq, prog,
                    isApproximate = tooBroad || unit == "weeks" || unit == "months", isTemporalUncertain = tooBroad)
            }
        }
        if (T.YESTERDAY.containsMatchIn(t)) return Temporal("yesterday", "1 day", 1.0, freq, prog, true, false)
        if (T.TODAY.containsMatchIn(t)) return Temporal("today", "today", 0.25, freq, prog, true, false)
        T.VAGUE_DURATION.find(t)?.let { m ->
            val g = m.group().trim()
            return Temporal(g, g, null, freq, prog, isApproximate = true, isTemporalUncertain = true)
        }
        return Temporal(null, null, null, freq, prog, isApproximate = false, isTemporalUncertain = true)
    }
}

object Vitals {
    fun parse(text: String): List<Pair<String, Double>> {
        val out = mutableListOf<Pair<String, Double>>()
        V.BP.find(text)?.let { m ->
            val s = m.group(1).asIntOrNull() ?: 0; val d = m.group(2).asIntOrNull() ?: 0
            if (s in 60..260 && d in 30..160 && s > d) { out += "bp_sys" to s.toDouble(); out += "bp_dia" to d.toDouble() }
        }
        V.SUGAR.find(text)?.let { m ->
            val v = (m.group(1) ?: m.group(2)).asNumber()
            if (v in 20.0..900.0) {
                val kind = if (V.FASTING.containsMatchIn(text)) "glucose_f" else if (V.AFTER_MEAL.containsMatchIn(text)) "glucose_pp" else "glucose_r"
                out += kind to v
            }
        }
        V.WEIGHT.find(text)?.let { m -> val v = (m.group(1) ?: m.group(2)).asNumber(); if (v in 2.0..300.0) out += "weight" to v }
        V.PULSE.find(text)?.let { m -> val v = m.group(1).asNumber(); if (v in 25.0..250.0) out += "hr" to v }
        V.SPO2.find(text)?.let { m -> val v = m.group(1).asNumber(); if (v in 50.0..100.0) out += "spo2" to v }
        V.TEMP.find(text)?.let { m ->
            var v = m.group(1).asNumber()
            if (v in 93.0..110.0) v = pyRound((v - 32) * 5 / 9, 1)
            if (v in 30.0..44.0) out += "temp" to v
        }
        return out
    }
}

object SymptomExtractor {
    private const val BN = "০১২৩৪৫৬৭৮৯"
    private const val HI = "०१२३४৫৬৭৮৯"   // as in extract.py: only Devanagari 0–4 are converted
    private const val ASCII = "0123456789"

    private fun sentenceFor(text: String, start: Int, end: Int): String {
        val sents = X.SENT_SPLIT.split(text.trim())
        var pos = 0
        for (s in sents) {
            val idx = text.indexOf(s, pos)
            if (idx >= 0 && start >= idx && start <= idx + s.length) return s.trim().take(500)
            if (idx >= 0) pos = idx + s.length
        }
        return text.substring(maxOf(0, start - 80), minOf(text.length, end + 80)).trim().take(500)
    }

    private fun isNegated(text: String, start: Int, end: Int): Boolean {
        val before = text.substring(maxOf(0, start - 55), start)
        val after = text.substring(end, minOf(text.length, end + 28))
        if (X.NEG_PREFIX.containsMatchIn(before.takeLast(35)) || X.NEG_SUFFIX.containsMatchIn(after)) return true
        val clause = X.CLAUSE_STOP.split(before).last()
        val negs = X.NEG_CUE.findAll(clause)
        if (negs.isEmpty()) return false
        val tail = clause.substring(negs.last().end())
        return X.LIST_SEP.containsMatchIn(tail) && !X.POS_VERB.containsMatchIn(tail)
    }

    fun extract(text: String?, ref: LocalDateTime = LocalDateTime.now()): Extraction {
        val norm = Spelling.normalize(translate(translate(text ?: "", BN, ASCII), HI, ASCII)).trim()
        val global = TemporalExtractor.extract(norm, ref)
        val globalTriggers = X.TRIGGERS.filter { it.pattern.containsMatchIn(norm) }.map { it.label }
        val globalImpacts = X.IMPACT.filter { it.pattern.containsMatchIn(norm) }.map { it.label }
        val sentCount = X.SENT_SPLIT.split(norm).size

        val symptoms = mutableListOf<Symptom>()
        val negated = mutableListOf<Symptom>()
        val seen = mutableSetOf<String>()
        for (entry in X.SYMPTOM_LEXICON + Spelling.EXTRA_SYMPTOMS) {
            val m = entry.pattern.find(norm) ?: continue
            if (!seen.add(entry.name)) continue
            val sent = sentenceFor(norm, m.start(), m.end())
            val neg = isNegated(norm, m.start(), m.end())
            val st = TemporalExtractor.extract(sent, ref)
            val temporal = Temporal(
                reportedOnset = st.reportedOnset ?: global.reportedOnset,
                durationText = st.durationText ?: global.durationText,
                durationDays = st.durationDays ?: global.durationDays,
                frequency = st.frequency ?: TemporalExtractor.frequency(sent) ?: global.frequency,
                progression = if (st.progression != "unknown") st.progression else TemporalExtractor.progression(norm),
                isApproximate = st.isApproximate || global.isApproximate,
                isTemporalUncertain = if (st.durationDays == null && global.durationDays == null)
                    st.isTemporalUncertain && global.isTemporalUncertain else false,
            )
            val sev = when {
                X.SEV_SEVERE.containsMatchIn(sent) -> "severe"
                X.SEV_MODERATE.containsMatchIn(sent) -> "moderate"
                X.SEV_MILD.containsMatchIn(sent) -> "mild"
                else -> "unknown"
            }
            var triggers = X.TRIGGERS.filter { it.pattern.containsMatchIn(sent) }.map { it.label }
            if (triggers.isEmpty() && sentCount <= 3 && entry.name in setOf("dizziness", "head heaviness", "weakness")) triggers = globalTriggers
            val relief = X.RELIEF.filter { it.pattern.containsMatchIn(sent) }.map { it.label }
            var impact = X.IMPACT.firstOrNull { it.pattern.containsMatchIn(sent) }?.label
            if (impact == null && entry.name in setOf("weakness", "dizziness", "malaise") && globalImpacts.isNotEmpty()) impact = globalImpacts[0]
            val sx = Symptom(
                name = entry.name, originalStatement = sent, location = entry.location,
                severity = if (neg) "not_assessed" else sev,
                triggers = if (neg) emptyList() else triggers,
                relievingFactors = if (neg) emptyList() else relief,
                functionalImpact = if (neg) null else impact,
                temporal = temporal, present = !neg,
            )
            if (neg) negated += sx else symptoms += sx
        }

        val vitals = mutableListOf<Vital>()
        val estimate = X.ESTIMATE_CUE.containsMatchIn(norm) && !X.MEASURED_CUE.containsMatchIn(norm)
        for ((type, value) in Vitals.parse(norm)) vitals += Vital(type, value, X.VITAL_UNITS[type] ?: "", estimate)
        if (vitals.none { it.type == "temp" }) {
            X.FEVER_NUM.find(norm)?.let { fm ->
                val v = fm.group(1).asNumber()
                val unit = (fm.group(2) ?: "").lowercase()
                val c = if (unit == "f" || (unit.isEmpty() && v in 93.0..110.0)) pyRound((v - 32) * 5 / 9, 1) else v
                if (c in 34.0..44.0) {
                    val sent = sentenceFor(norm, fm.start(), fm.end())
                    vitals += Vital("temp", c, "°C", X.ESTIMATE_CUE.containsMatchIn(sent) && !X.MEASURED_CUE.containsMatchIn(sent))
                }
            }
        }

        val presc = when {
            X.PRESCRIBED_CUE.containsMatchIn(norm) -> "prescribed"
            X.SELF_ADMIN_CUE.containsMatchIn(norm) -> "self_administered"
            else -> "unknown"
        }
        val eff = when {
            X.MED_EFF_BETTER.containsMatchIn(norm) -> "better"
            X.MED_EFF_WORSE.containsMatchIn(norm) -> "worse"
            X.MED_EFF_SAME.containsMatchIn(norm) -> "same"
            else -> "not_assessed"
        }
        val meds = mutableListOf<Medication>()
        val seenMeds = mutableSetOf<String>()
        for (mm in X.KNOWN_MED_CUES.findAll(norm)) {
            val raw = mm.group(1).trim()
            if (seenMeds.add(raw.lowercase())) meds += Medication(raw, raw.lowercase(), false, presc, eff)
        }
        if (meds.isEmpty()) {
            (X.UNREADABLE_MED.find(norm) ?: X.VAGUE_MED.find(norm))?.let { m ->
                meds += Medication(m.group().trim(), null, true, presc, eff)
            }
        }
        val allergies = X.ALLERGY_CUE.findAll(norm).mapNotNull { am ->
            (am.group(1) ?: am.group(2) ?: "").trim().takeIf { it.length >= 2 }?.take(80)
        }
        val history = mutableListOf<HistoryItem>()
        X.HISTORY_CHRONIC.findAll(norm).forEach { history += HistoryItem("chronic_condition", it.group(1).trim().lowercase()) }
        X.SURGERY_CUE.findAll(norm).forEach { history += HistoryItem("surgery", (it.group(1) ?: "surgery").trim().lowercase()) }

        val age = X.AGE_CUE.find(norm)?.let { (it.group(1) ?: it.group(2))?.asIntOrNull() }?.takeIf { it in 0..120 }?.toDouble()
        val occ = X.OCCUPATION_CUE.find(norm)?.let { om ->
            val g = om.group()
            if (listOf("field", "farm", "মাঠে", "খেতে", "চাষ", "কৃষক").any { it in g.lowercase() }) "agricultural / field worker" else g.trim()
        }
        val hydration = when {
            X.HYDRATION_LOW.containsMatchIn(norm) -> "reduced oral intake"
            X.HYDRATION_OK.containsMatchIn(norm) -> "normal intake reported"
            else -> null
        }
        return Extraction(norm, symptoms, negated, meds, allergies, history, vitals, age, occ, hydration)
    }
}
