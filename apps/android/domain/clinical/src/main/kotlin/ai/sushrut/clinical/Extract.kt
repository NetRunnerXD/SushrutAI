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
        // "I am 20 years old" is an age, never how long a symptom has lasted
        val t = AGE_PHRASE.replace(normDigits(text), " ")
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
        val picked = pickDuration(t)
        if (picked is java.util.regex.MatchResult && picked.group(1) == null) {
            // A vague span ("the past few weeks") that corrects or outlasts an exact one: an estimate, marked approximate
            val vm = VAGUE_EN.matcher(picked.group()).also { it.find() }
            val unit = T.UNIT_MAP[vm.group(2).lowercase()] ?: "days"
            val days = pyRound(toDays(VAGUE_AMOUNT.getValue(vm.group(1).lowercase().split(Regex("\\s+"))[0]), unit), 2)
            return Temporal(picked.group().trim(), picked.group().trim().replace(Regex("(?i)^(?:for|since|over)\\s+(?:the\\s+)?"), ""),
                days, freq, prog, isApproximate = true, isTemporalUncertain = false)
        }
        (picked ?: T.DURATION_EXACT.find(t))?.let { m ->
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

/**
 * Which stated duration counts when a message gives more than one. A later one after a correction word ("for two days,
 * likely the past few weeks", "actually two weeks") replaces the earlier; otherwise the longest wins, because people
 * name the latest flare first and the whole span after ("two days, but it's been on and off for a month").
 * Returns null when there is at most one exact duration and no vague one to weigh (the single-duration path as before).
 * A returned match with no group 1 is a vague span.
 */
internal fun pickDuration(t: String): java.util.regex.MatchResult? {
    data class C(val m: java.util.regex.MatchResult, val days: Double)
    val exact = T.DURATION_EXACT.findAll(t).mapNotNull { m ->
        val raw = m.group(1)?.lowercase() ?: return@mapNotNull null
        val unit = T.UNIT_MAP[m.group(2)?.lowercase() ?: ""] ?: "days"
        val amount = raw.toDoubleOrNull() ?: T.NUM_WORDS[raw] ?: 0.0
        if (amount > 0 && amount <= 3650) C(m, unitDays(amount, unit)) else null
    }
    if (exact.isEmpty()) return null
    val vague = VAGUE_EN.matcher(t).let { vm -> generateSequence { if (vm.find()) vm.toMatchResult() else null }.toList() }
        .map { vm -> C(PlainMatch(vm.start(), vm.end(), vm.group()), unitDays(VAGUE_AMOUNT.getValue(vm.group(1).lowercase().split(Regex("\\s+"))[0]),
            T.UNIT_MAP[vm.group(2).lowercase()] ?: "days")) }
    val all = (exact + vague).sortedBy { it.m.start() }
    if (all.size < 2) return null
    val lastFix = CORRECTION.findAll(t).lastOrNull { f -> all.any { it.m.end() <= f.start() } && all.any { it.m.start() >= f.end() } }
    val chosen = if (lastFix != null) all.first { it.m.start() >= lastFix.end() } else exact.maxBy { it.days }
    return chosen.m
}

/** A correction word after [pos] followed by a duration ("…for 3 days. Actually it's been 2 weeks"). */
internal fun correctedAfter(t: String, pos: Int): Boolean = CORRECTION.findAll(t).any { f ->
    f.start() >= pos && t.substring(f.end()).let { rest -> T.DURATION_EXACT.containsMatchIn(rest) || VAGUE_EN.matcher(rest).find() }
}

private val AGE_PHRASE = Regex(AGE_SOURCE)
/** Shared with temporal.py: an age statement, removed before durations are read. */
const val AGE_SOURCE = "(?i)\\b(?:(?:i\\s*am|i'?m|im)\\s*\\d{1,3}\\s*(?:years?|yrs?)(?:\\s*old)?|(?:age[ds]?|aged)\\s*:?\\s*\\d{1,3}(?:\\s*(?:years?|yrs?))?(?:\\s*old)?|\\d{1,3}\\s*(?:years?|yrs?)[\\s-]*old)\\b|(?:আমার\\s*)?বয়স\\s*\\d{1,3}(?:\\s*বছর)?|उम्र\\s*\\d{1,3}(?:\\s*(?:साल|वर्ष))?|\\d{1,3}\\s*(?:साल|বছর)\\s*(?:का|की|के)"

private fun unitDays(amount: Double, unit: String) = when (unit) {
    "hours" -> amount / 24; "weeks" -> amount * 7; "months" -> amount * 30; "years" -> amount * 365; else -> amount
}

/** A match over a vague span: group() is its text and group(1) is null. */
private class PlainMatch(private val s: Int, private val e: Int, private val text: String) : java.util.regex.MatchResult {
    override fun start() = s
    override fun start(group: Int) = if (group == 0) s else -1
    override fun end() = e
    override fun end(group: Int) = if (group == 0) e else -1
    override fun group() = text
    override fun group(group: Int): String? = if (group == 0) text else null
    override fun groupCount() = 0
}

private val VAGUE_EN = Regex("(?i)(?:(?:for|over|since)\\s+)?(?:the\\s+)?(?:past\\s+|last\\s+)?(a\\s+few|few|several|some|couple(?:\\s+of)?|many)\\s+(hours?|days?|weeks?|months?|years?)").toPattern()
private val VAGUE_AMOUNT = mapOf("a" to 3.0, "few" to 3.0, "several" to 4.0, "some" to 3.0, "couple" to 2.0, "many" to 6.0)
private val CORRECTION = ai.sushrut.clinical.data.Rx("(?i)\\b(?:likely|actually|rather|probably|maybe|i mean|more like|or so|no wait|sorry)\\b|আসলে|बल्कि|असल में", true)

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
    /** Every complaint name the rules can read, for the guided-mode restatement prompt. */
    fun knownNames(): List<String> = (X.SYMPTOM_LEXICON + Spelling.EXTRA_SYMPTOMS).map { it.name }.distinct()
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

    /** True when this mention of a symptom is denied ("I didn't vomit", "no fever or cough", "জ্বর নেই"). As in extract.py. */
    private fun isNegated(text: String, start: Int, end: Int): Boolean {
        val after = X.CLAUSE_STOP.split(text.substring(end, minOf(text.length, end + 30)))[0]
        if (X.NEG_SUFFIX.containsMatchIn(after)) return true
        val clause = X.CLAUSE_STOP.split(text.substring(maxOf(0, start - 70), start)).last()
        val cue = X.NEG_CUE.findAll(clause).lastOrNull { !X.NEG_EXEMPT.containsMatchIn(clause.substring(it.start())) }
            ?: return false
        val tail = clause.substring(cue.end())
        if (X.POS_VERB.containsMatchIn(tail) || X.NEG_CAUSE.containsMatchIn(tail)) return false
        return tail.trim().split(Regex("\\s+")).count { it.isNotEmpty() } <= 6 || X.LIST_SEP.containsMatchIn(tail)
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
        val lexicon = X.SYMPTOM_LEXICON + Spelling.EXTRA_SYMPTOMS
        val spans = lexicon.flatMap { e -> e.pattern.findAll(norm).map { Triple(e.name, it.start(), it.end()) }.toList() }
        for (entry in lexicon) {
            if (entry.name in seen) continue
            // A mention inside a longer symptom's words is that symptom ("feel like vomiting" is nausea, not vomiting)
            val mentions = entry.pattern.findAll(norm).filter { m ->
                spans.none { (n, a, b) -> n != entry.name && a <= m.start() && m.end() <= b && (b - a) > (m.end() - m.start()) }
            }.toList()
            if (mentions.isEmpty()) continue
            seen += entry.name
            // Present if any mention is not denied ("no fever yesterday, but fever today")
            val kept = mentions.firstOrNull { !isNegated(norm, it.start(), it.end()) }
            val neg = kept == null
            val m = kept ?: mentions.first()
            val sent = sentenceFor(norm, m.start(), m.end())
            // A later correction of the duration ("…Actually it's been 2 weeks") replaces what this sentence said
            val st = if (global.durationDays != null && correctedAfter(norm, m.end())) global else TemporalExtractor.extract(sent, ref)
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
