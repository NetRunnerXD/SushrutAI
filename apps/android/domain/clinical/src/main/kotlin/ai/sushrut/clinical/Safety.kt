package ai.sushrut.clinical

import ai.sushrut.clinical.data.Rule
import ai.sushrut.clinical.data.Rx
import ai.sushrut.clinical.data.SafetyData

/** Port of `app/safety/red_flags.py` — runs before any model call and overrides its output. */
data class RedFlagResult(
    val triggered: Boolean,
    val rules: List<String> = emptyList(),
    val kind: String? = null,
    val messages: List<String> = emptyList(),
    val callNumbers: List<String> = emptyList(),
)

object RedFlags {
    const val TELE_MANAS = "14416"
    private val SEVERITY = mapOf("emergency" to 3, "mental_health" to 3, "urgent" to 2)

    private fun hasPositiveMatch(text: String, pats: List<Rx>): Boolean {
        for (p in pats) {
            val m = p.matcher(text)
            while (m.find()) {
                val pre = text.substring(maxOf(0, m.start() - 32), m.start())
                val post = text.substring(m.end(), minOf(text.length, m.end() + 20))
                if (SafetyData.NEG_PRE.containsMatchIn(pre) || SafetyData.NEG_POST.find(post)?.start() == 0 || deniedInClause(text, m.start(), m.end())) continue
                return true
            }
        }
        return false
    }

    // A denial earlier in the same clause covers a whole list: "No, I am not experiencing chest pain, fast heartbeat,
    // or shortness of breath." (mirrors red_flags.py _denied_in_clause)
    private val CLAUSE_END = Regex("(?i)[.!?;।]|\\bbut\\b|\\bhowever\\b")
    private val DENY_CUE = Regex("(?i)(?:\\b(?:no|not|never|without|neither|nor|denies|denied|(?:do|does|did|have|has|had|am|is|are|was|were)n'?t|do\\s+not|did\\s+not|have\\s+not)\\b|নেই|নাই|नहीं)")
    private val DENY_BLOCK = Regex("(?i)\\b(?:i|i'?m|me|my|but|yes|though|however|except|although|still|now|sure|only|just|stop|stopping|relief|better|worse|anymore|until|because|so)\\b")

    private val NOT_DENIAL_AFTER = Regex("(?i)^[^.!?;]{0,25}\\b(?:like\\s+this|this\\s+bad|so\\s+bad|before|until)\\b")

    internal fun deniedInClause(text: String, start: Int, end: Int = start): Boolean {
        if (NOT_DENIAL_AFTER.containsMatchIn(text.substring(end))) return false
        val before = text.substring(0, start)
        val clause = CLAUSE_END.findAll(before).lastOrNull()?.let { before.substring(it.range.last + 1) } ?: before
        val cue = DENY_CUE.findAll(clause).lastOrNull() ?: return false
        val between = clause.substring(cue.range.last + 1)
        return between.length <= 80 && !DENY_BLOCK.containsMatchIn(between)
    }

    fun check(text: String?, lang: String = "en", ageYears: Double? = null): RedFlagResult {
        val t = Rx.nfc(text ?: "")
        val hits = SafetyData.RULES.filter { hasPositiveMatch(t, it.patterns) }.toMutableList()
        if (ageYears != null && ageYears < 0.25 && SafetyData.INFANT_FEVER.containsMatchIn(t)) {
            hits += Rule("infant_fever", "emergency", emptyList(),
                "Any fever in a baby under 3 months needs a doctor immediately. Go to the nearest hospital or call 108.",
                "3 महीने से छोटे शिशु में कोई भी बुखार — तुरंत अस्पताल जाएँ या 108 पर कॉल करें।")
        }
        if (hits.isEmpty()) return RedFlagResult(false)
        val numbers = mutableListOf<String>()
        for (r in hits) {
            val nums = if (r.kind == "mental_health") listOf(TELE_MANAS, "112") else listOf("108", "112")
            nums.filterNot { it in numbers }.forEach { numbers += it }
        }
        val kind = hits.maxBy { SEVERITY.getValue(it.kind) }.kind   // first max, like Python max()
        var messages = hits.map { if (lang == "hi") it.messageHi else it.messageEn }
        SafetyData.LEAD[lang]?.let { lead ->
            val kinds = hits.sortedBy { -SEVERITY.getValue(it.kind) }.map { it.kind }.distinct()
            messages = kinds.map { lead.getValue(it) } + messages
        }
        return RedFlagResult(true, hits.map { it.id }, kind, messages, numbers)
    }
}

/** Port of `app/safety/clinical_safety.py::evaluate_safety`. */
data class SafetyAssessment(
    val escalateNow: Boolean,
    val severity: String,               // emergency | mental_health | urgent | routine_uncertain
    val interruptQuestioning: Boolean,
    val ruleIds: List<String> = emptyList(),
    val messages: List<String> = emptyList(),
    val callNumbers: List<String> = emptyList(),
    val positiveFindings: List<String> = emptyList(),
    val negativeFindings: List<String> = emptyList(),
    val unknownFindings: List<String> = emptyList(),
    val notAssessed: List<String> = emptyList(),
)

object ClinicalSafety {
    private val EMERGENCY_SYMPTOM_TAG = mapOf(
        "chest pain" to "cardiac_chest_pain", "shortness of breath" to "breathing", "fainting" to "unconscious_seizure",
    )

    fun evaluate(
        text: String,
        lang: String = "en",
        ageYears: Double? = null,
        extraction: Extraction? = null,
        answeredNegatives: List<String> = emptyList(),
    ): SafetyAssessment {
        val rf = RedFlags.check(text, lang, ageYears)
        val rules = rf.rules.toMutableList()
        val messages = rf.messages.toMutableList()
        var numbers = rf.callNumbers.toMutableList()
        var sev = if (rf.kind in setOf("emergency", "mental_health", "urgent")) rf.kind!! else "routine_uncertain"
        val positives = mutableListOf<String>()
        val negatives = answeredNegatives.toMutableList()
        val unknowns = mutableListOf<String>()

        if (extraction != null) {
            for (sx in extraction.symptoms) {
                positives += sx.name
                EMERGENCY_SYMPTOM_TAG[sx.name]?.let { tag ->
                    if (tag !in rules) {
                        rules += tag
                        if (rf.kind != "urgent" || sx.name == "fainting") {
                            sev = "emergency"
                            if (numbers.isEmpty()) numbers = mutableListOf("108", "112")
                            if (messages.isEmpty()) {
                                messages += SafetyData.LEAD[lang]?.get("emergency")
                                    ?: "Possible emergency warning sign detected. Please call 108 / 112 or seek emergency care immediately."
                            }
                        }
                    }
                }
                if (sx.severity == "unknown") unknowns += "${sx.name} severity"
                if (sx.temporal.isTemporalUncertain) unknowns += "${sx.name} onset/duration"
            }
            extraction.negatedSymptoms.forEach { negatives += it.name }
            for (vm in extraction.vitals) {
                when {
                    vm.type == "spo2" && vm.value < 90 -> {
                        rules += "critical_hypoxia"; sev = "emergency"; numbers = mutableListOf("108", "112")
                        messages += if (lang == "bn") "এটি জরুরি অবস্থা হতে পারে — অক্সিজেন খুব কম। এখনই 108 বা 112 নম্বরে ফোন করুন।"
                        else "Very low oxygen reading (<90%). Call 108 / 112 or go to emergency care immediately."
                    }
                    vm.type == "temp" && vm.value >= 40.0 -> {
                        rules += "hyperpyrexia"; if (sev != "emergency") sev = "urgent"
                        if (numbers.isEmpty()) numbers = mutableListOf("108", "112")
                        messages += if (lang == "bn") "খুব বেশি জ্বর (≥40°C / 104°F) — আজই জরুরি ডাক্তার দেখান।"
                        else "Very high fever (≥40°C / 104°F) needs urgent medical evaluation today."
                    }
                    vm.type == "bp_sys" && vm.value >= 180 -> {
                        rules += "hypertensive_crisis"; sev = "emergency"; numbers = mutableListOf("108", "112")
                        messages += if (lang == "bn") "রক্তচাপ অত্যন্ত বেশি (≥180 mmHg) — এখনই জরুরি চিকিৎসা নিন বা 108/112-এ কল করুন।"
                        else "Dangerously high blood pressure (≥180 systolic). Seek emergency care immediately or call 108 / 112."
                    }
                }
            }
        }
        val negSet = negatives.map { it.lowercase() }.toSet()
        val notAssessed = SafetyData.CORE_EMERGENCY_DOMAINS.filter { (id, desc) ->
            id !in rules && desc.lowercase().split(" ").none { it in negSet }
        }.map { it.second }
        val escalate = sev == "emergency" || sev == "mental_health"
        return SafetyAssessment(
            escalateNow = escalate, severity = sev, interruptQuestioning = escalate,
            ruleIds = rules.distinct(), messages = messages.distinct(), callNumbers = numbers.distinct(),
            positiveFindings = positives.distinct(), negativeFindings = negatives.distinct(),
            unknownFindings = unknowns.distinct(), notAssessed = notAssessed,
        )
    }
}
