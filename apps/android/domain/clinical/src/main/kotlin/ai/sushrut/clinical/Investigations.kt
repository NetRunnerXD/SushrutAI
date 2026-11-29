package ai.sushrut.clinical

import ai.sushrut.clinical.data.InvestigationData
import ai.sushrut.clinical.data.InvestigationTemplate

/** Port of `clinical/investigations.py` (select_investigations / recommend_for_turn). */
data class Investigation(
    val name: String,
    val group: String,
    val domain: String,
    val whatItEvaluates: String,
    val whyRelevant: String,
    val priority: String,             // Routine | Conditional | Urgent
    val interpretedBy: String,
    val supportingFindings: List<String>,
    val safetyNote: String?,
    val limitations: String,
)

object Investigations {
    private fun daysIn(text: String): Double {
        var best = 0.0
        for (m in InvestigationData.DUR_RE.findAll(SpecialistKb.numberWordsToDigits(text))) {
            val u = m.group(2).lowercase()
            val mult = when {
                u.startsWith("year") -> 365
                u in setOf("month", "months", "মাস", "महीने") -> 30
                u in setOf("week", "weeks", "সপ্তাহ", "हफ़्ते", "हफ्ते") -> 7
                else -> 1
            }
            best = maxOf(best, m.group(1).toDouble() * mult)
        }
        return best
    }

    private data class Pick(val score: Int, val tpl: InvestigationTemplate, val matched: List<String>, val priority: String, val note: String?)

    private fun select(signal: String, durationDays: Double, emergency: Boolean, pregnant: Boolean, renalRisk: Boolean,
                       contrastAllergy: Boolean, maxItems: Int): List<Pick> {
        val low = signal.lowercase()
        if (low.isBlank()) return emptyList()
        val picked = mutableListOf<Pick>()
        for (tpl in InvestigationData.CATALOGUE) {
            if (tpl.minDurationDays > 0 && durationDays < tpl.minDurationDays && tpl.urgentCues.none { it in low }) continue
            val matched = tpl.triggerCues.filter { it in low }
            if (matched.isEmpty()) continue
            if (tpl.requiresAll.isNotEmpty() && tpl.requiresAll.none { it in low }) continue
            val urgent = tpl.urgentCues.any { it in low } || (emergency && tpl.urgentCues.isNotEmpty() && tpl.triggerCues.any { it in low })
            if (emergency && !urgent) continue
            val priority = if (urgent) "Urgent" else if (tpl.laterOnly || tpl.invasive || tpl.contrastRisk) "Conditional" else "Routine"
            val notes = buildList {
                if (pregnant && tpl.radiation) add("Pregnancy caution: avoid ionizing radiation unless essential; ask about ultrasound or MRI instead.")
                if (tpl.contrastRisk && (renalRisk || contrastAllergy)) add("Kidney/allergy caution: tell your doctor about kidney disease or a contrast/iodine allergy before any contrast scan.")
                if (tpl.invasive) add("Invasive test: considered only after a specialist examination and your consent.")
            }
            val score = matched.size * 2 + (if (urgent) 6 else 0) - (if (priority == "Conditional") 3 else 0)
            picked += Pick(score, tpl, matched, priority, notes.joinToString(" ").ifEmpty { null })
        }
        val sorted = picked.sortedByDescending { it.score }
        val first = sorted.filter { it.priority != "Conditional" }
        val cond = sorted.filter { it.priority == "Conditional" }
        var nCond = minOf(cond.size, if (first.isNotEmpty()) maxOf(1, first.size) else 1, maxOf(0, maxItems - minOf(first.size, maxItems - 1)))
        if (first.isEmpty()) nCond = minOf(cond.size, 1)
        val out = first.take(maxOf(0, maxItems - nCond)) + cond.take(nCond)
        return out.sortedWith(compareBy<Pick> { it.priority == "Conditional" }.thenBy { -it.score })
    }

    fun recommendForTurn(signalText: String, durationDays: Double = 0.0, emergency: Boolean = false,
                         pregnant: Boolean = false, maxItems: Int = 4): List<Investigation> {
        val days = if (durationDays != 0.0) durationDays else daysIn(signalText)
        val low = signalText.lowercase()
        val renal = listOf("kidney", "ckd", "renal", "creatinine").any { it in low }
        return select(signalText, days, emergency, pregnant, renal, false, maxItems).map { p ->
            val t = p.tpl
            Investigation(
                name = t.name, group = t.group, domain = InvestigationData.DOMAIN[t.group] ?: "other",
                whatItEvaluates = t.whatItEvaluates, whyRelevant = t.whyRelevant, priority = p.priority,
                interpretedBy = if (t.interpretedBy != InvestigationData.DEFAULT_INTERPRETER) t.interpretedBy
                else InvestigationData.INTERPRETER[t.name] ?: t.interpretedBy,
                supportingFindings = p.matched, safetyNote = p.note,
                limitations = p.note?.let { "${t.limitations} $it".trim() } ?: t.limitations,
            )
        }
    }
}
