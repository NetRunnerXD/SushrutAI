package ai.sushrut.clinical

import ai.sushrut.clinical.data.MultiSystemPattern
import ai.sushrut.clinical.data.RoutingData
import ai.sushrut.clinical.data.Rx
import ai.sushrut.clinical.data.Specialist
import ai.sushrut.clinical.data.SpecialistData
import ai.sushrut.clinical.data.SpecialtyProfile

/** What the app knows about the patient (replaces the backend's DB-backed MemoryContext). */
data class PatientContext(
    val ageYears: Double? = null,
    val pregnant: Boolean = false,
    val conditions: List<String> = emptyList(),
    val medications: List<String> = emptyList(),
    val activeSymptomNames: List<String> = emptyList(),
    val activeSymptomDurations: List<String> = emptyList(),
)

/** Ports of `specialist_kb.py` helpers. */
object SpecialistKb {
    private val GP: Specialist get() = SpecialistData.SPECIALISTS.getValue("General Medicine")

    fun specialistFor(key: String?): Specialist = SpecialistData.SPECIALISTS[key ?: ""] ?: GP

    fun glossaryFor(vararg quals: String): Map<String, String> {
        val text = quals.filter { it.isNotEmpty() }.joinToString(" ")
        return SpecialistData.GLOSSARY.filterKeys { abbr ->
            Rx("(?<![A-Za-z])" + java.util.regex.Pattern.quote(abbr) + "(?![A-Za-z])").containsMatchIn(text)
        }
    }

    fun matchMultiSystem(signal: String): MultiSystemPattern? {
        val low = signal.lowercase()
        return SpecialistData.MULTI_SYSTEM_PATTERNS.firstOrNull { p -> p.cueGroups.all { g -> g.any { it in low } } }
    }

    fun vagueComplaintSpecialty(signal: String): String? {
        val low = signal.lowercase()
        return SpecialistData.VAGUE_COMPLAINT_SPECIALTY.firstOrNull { (cues, _) -> cues.any { it in low } }?.second
    }

    /** 'one month' -> '1 month', 'a couple of weeks' -> '2 weeks' (only before a time unit). */
    fun numberWordsToDigits(text: String): String {
        val m = SpecialistData.NUM_WORD_RE.matcher(text)
        val sb = StringBuffer()
        while (m.find()) {
            val n = SpecialistData.NUMBER_WORDS[m.group(1).lowercase()]
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement("$n "))
        }
        m.appendTail(sb)
        return sb.toString()
    }
}

data class Referral(val specialty: String, val doctorTitle: String, val qualification: String, val whenText: String)

/** Port of `SpecialistRoutingEngine.route` output (the fields the app renders). */
data class Routing(
    val primarySpecialty: String,
    val secondarySpecialties: List<String>,
    val qualificationTier: String,         // emergency | dm_mch | md_ms_dnb | mbbs
    val tierLabel: String,
    val recommendedTitle: String,
    val doctorTitle: String,
    val department: String,
    val recommendedQualification: String,
    val qualificationPathway: String,
    val urgency: String,                   // emergency | priority | routine
    val consultTiming: String,
    val confidence: String,                // strong | best_guess
    val whyAppropriate: String,
    val firstConsultReason: String,
    val gpFirstAppropriate: Boolean,
    val gpFirstNote: String,
    val superSpecialistNeeded: Boolean,
    val superSpecialistNote: String,
    val alternative: Referral?,
    val referralPlan: List<Referral>,
    val nextSteps: List<String>,
    val carryToVisit: List<String>,
    val emergencyWarningSigns: List<String>,
    val possibleConsiderations: List<String>,
    val qualificationGlossary: Map<String, String>,
    val multiSystemPattern: String?,
    val credentialNotice: String?,
    val reasoningFactors: List<String>,
    val durationDays: Double?,
    val everyday: Boolean = false,         // new, mild and common: home care, a General Physician only if it does not settle
)

internal data class SpecialtyClassification(
    val primary: String,
    val secondary: List<String>,
    val maxDays: Double,
    val reasons: List<String>,
    val pattern: String?,
    val signal: String,
    val topScore: Int,
    val ranked: List<String>,
)

object SpecialistRouter {
    private val PROFILE_BY_NAME: Map<String, SpecialtyProfile> by lazy { RoutingData.PROFILES.associateBy { it.specialty } }
    private val DUR_EXACT = Rx("(\\d+(?:\\.\\d+)?)\\s*(day|days|week|weeks|month|months|দিন|সপ্তাহ|মাস|दिन|हफ़्ते|महीने)", true)
    private val DUR_MEM = Rx("(\\d+(?:\\.\\d+)?)\\s*(day|week|month|year)", true)
    private const val GP_FALLBACK_NOTE = "Go directly to the specialist named above. A General Physician is only a fallback if no " +
        "specialist appointment is available soon."

    private fun maxDays(ex: Extraction, ctx: PatientContext, text: String): Double {
        var best = 0.0
        ex.symptoms.forEach { s -> s.temporal.durationDays?.takeIf { it != 0.0 }?.let { best = maxOf(best, it) } }
        for (d in ctx.activeSymptomDurations) {
            DUR_MEM.find(d)?.let { m ->
                val u = m.group(2).lowercase()
                val mult = if (u.startsWith("y")) 365 else if (u.startsWith("m")) 30 else if (u.startsWith("w")) 7 else 1
                best = maxOf(best, m.group(1).asNumber() * mult)
            }
        }
        DUR_EXACT.find(SpecialistKb.numberWordsToDigits(text))?.let { m ->
            val u = m.group(2).lowercase()
            val mult = if (u in setOf("month", "months", "মাস", "महीने")) 30 else if (u in setOf("week", "weeks", "সপ্তাহ", "हफ़्ते")) 7 else 1
            best = maxOf(best, m.group(1).asNumber() * mult)
        }
        return best
    }

    internal fun classify(text: String, ex: Extraction, ctx: PatientContext, safety: SafetyAssessment): SpecialtyClassification {
        val symNames = ex.symptoms.map { it.name } + ctx.activeSymptomNames
        val triggers = ex.symptoms.flatMap { it.triggers }
        val pregnant = ctx.pregnant || listOf("pregnant", "pregnancy", "trimester", "গর্ভবতী", "गर्भवती").any { it in text.lowercase() }
        val signal = listOf(text, symNames.joinToString(" "), triggers.joinToString(" "), ctx.conditions.joinToString(" "),
            ctx.medications.joinToString(" "), safety.positiveFindings.joinToString(" "), "").joinToString(" ").lowercase()
        val days = maxDays(ex, ctx, text)
        val scores = mutableListOf<Triple<Int, SpecialtyProfile, List<String>>>()
        for (prof in RoutingData.PROFILES) {
            var score = 0
            val reasons = mutableListOf<String>()
            val matched = prof.primaryCues.filter { it in signal }
            if (matched.isNotEmpty()) { score += matched.size * 2; reasons += "Clinical cues: ${matched.take(3).joinToString(", ")}" }
            for (combo in prof.comboCues) if (combo.all { it in signal }) { score += 4; reasons += "Symptom/history combination: ${combo.joinToString(" + ")}" }
            if (prof.specialty == "Paediatrics" && ctx.ageYears != null && ctx.ageYears < 18) { score += 6; reasons += "Patient age (${ctx.ageYears.toInt()} yrs)" }
            if (prof.specialty == "Obstetrics" && pregnant) { score += 7; reasons += "Pregnancy context" }
            if (prof.specialty == "Emergency Medicine" && safety.escalateNow) { score += 8; reasons += "Emergency red-flag criteria triggered" }
            if (prof.specialty == "Psychiatry" && safety.severity == "mental_health") { score += 6; reasons += "Mental-health safety concern" }
            if (score > 0) {
                if (days >= 14 && prof.specialty != "Emergency Medicine") score += 1
                scores += Triple(score, prof, reasons)
            }
        }
        val sorted = scores.sortedByDescending { it.first }   // stable, like Python's sort(reverse=True)
        if (sorted.isEmpty()) {
            return SpecialtyClassification("General Medicine", emptyList(), days,
                listOf("Undifferentiated initial complaint without organ-specific red flags"), null, signal, 0, emptyList())
        }
        val top = sorted[0]
        var primary = top.second.specialty
        var reasons = top.third.take(4)
        val baseTop = top.first - if (primary == "Emergency Medicine" && safety.escalateNow) 8 else 0
        val threshold = maxOf(4, Math.floorDiv(baseTop, 2))
        var secondary = sorted.drop(1).take(3).filter { it.second.specialty != primary && it.first >= threshold }.map { it.second.specialty }
        val pattern = SpecialistKb.matchMultiSystem(signal)
        if (pattern != null && primary != "Emergency Medicine") {
            primary = pattern.primary
            secondary = pattern.secondary.map { it.specialty }
            reasons = listOf("Multi-system pattern: ${pattern.whyFirst}") + reasons.take(2)
        }
        // Physical first: sleep trouble or tiredness next to pain, weakness, fever and the like is worked up by a physician
        // before it is called a mental-health problem; Psychiatry leads only on a core mental-health cue or a safety concern
        val physicalFirst = primary == "Psychiatry" && safety.severity != "mental_health" && !PSYCH_CORE.containsMatchIn(signal) &&
            PHYSICAL.containsMatchIn(signal)
        if (physicalFirst) {
            primary = "General Medicine"
            secondary = (listOf("Psychiatry") + secondary).filter { it != "General Medicine" }.distinct().take(3)
            reasons = listOf("Physical symptoms are checked first; sleep trouble alone doesn't point to a mental-health cause") + reasons.take(2)
        }
        // The best-guess step picks the first ranked specialist, so Psychiatry leaves the ranking when physical symptoms lead
        val ranked = sorted.map { it.second.specialty }.filter { !physicalFirst || it != "Psychiatry" }
        return SpecialtyClassification(primary, secondary, days, reasons, pattern?.key, signal, top.first, ranked)
    }

    private val PSYCH_CORE = Regex("(?i)(?:depress|anxi|panic|suicid|self.?harm|hallucin|obsess|low mood|hopeless|worthless|voices|উদ্বেগ|বিষণ্ণ|অবসাদ|आत्महत्या|अवसाद|चिंता|घबराहट)")
    private val PHYSICAL = Regex("(?i)(?:pain|ache|weak|fever|vomit|diarr|breath|cough|bleed|blood|weight loss|swell|numb|walk|dizz|faint|rash|burning|nausea|stool|urine|জ্বর|ব্যথা|দুর্বল|বমি|बुखार|दर्द|कमज़ोर|कमजोर|उल्टी)")

    private fun shortQual(q: String?): String =
        (q ?: "").replace(Regex("\\s*\\([^()]*\\)"), "").trim().replace(Regex("\\s{2,}"), " ")

    private fun priorityFloor(signal: String) =
        RoutingData.PRIORITY_FLOOR.any { (a, b) -> a.any { it in signal } && b.any { it in signal } }

    private fun ref(key: String, whenText: String): Referral {
        val kb = SpecialistKb.specialistFor(key)
        return Referral(key, kb.doctorTitle, kb.superQualification ?: kb.specialistQualification, whenText)
    }

    fun route(text: String, ex: Extraction, safety: SafetyAssessment, ctx: PatientContext = PatientContext()): Routing {
        val c = classify(text, ex, ctx, safety)
        var primary = c.primary
        var secondary = c.secondary
        val signal = c.signal.lowercase()
        var prof = PROFILE_BY_NAME[primary]
        var kb = SpecialistKb.specialistFor(primary)
        val pattern = SpecialistData.MULTI_SYSTEM_PATTERNS.firstOrNull { it.key == c.pattern }
        val credential = if (RoutingData.DOCTOR_QUERY.containsMatchIn(text)) RoutingData.CREDENTIAL_NOTICE else null
        val urgency = if (safety.severity in setOf("urgent", "mental_health") || priorityFloor(signal)) "priority" else "routine"
        var bestGuess = false

        fun build(
            organ: String?, tier: String, tierLabel: String, title: String, doc: Specialist, qual: String, urg: String,
            why: String, first: String, gpOk: Boolean, gpNote: String, superNeeded: Boolean, superNote: String,
            alternative: Referral?, plan: List<Referral>, next: List<String>,
        ): Routing {
            val o = SpecialistKb.specialistFor(organ ?: primary)
            val emergency = tier == "emergency"
            return Routing(
                primarySpecialty = primary, secondarySpecialties = secondary, qualificationTier = tier, tierLabel = tierLabel,
                recommendedTitle = title, doctorTitle = doc.doctorTitle, department = doc.department,
                recommendedQualification = qual, qualificationPathway = doc.pathway, urgency = urg,
                consultTiming = RoutingData.CONSULT_TIMING[urg] ?: RoutingData.CONSULT_TIMING.getValue("routine"),
                confidence = if (bestGuess) "best_guess" else "strong", whyAppropriate = why, firstConsultReason = first,
                gpFirstAppropriate = if (emergency) gpOk else false, gpFirstNote = if (emergency) gpNote else GP_FALLBACK_NOTE,
                superSpecialistNeeded = superNeeded, superSpecialistNote = superNote, alternative = alternative, referralPlan = plan,
                nextSteps = next,
                carryToVisit = (o.carry + listOf("A list of all current medicines (or the strips)", "Any previous reports related to this problem")).distinct().take(6),
                emergencyWarningSigns = o.emergencySigns.ifEmpty { RoutingData.GENERAL_EMERGENCY_SIGNS },
                possibleConsiderations = pattern?.considerations ?: emptyList(),
                qualificationGlossary = SpecialistKb.glossaryFor(qual, *plan.map { it.qualification }.toTypedArray(), alternative?.qualification ?: ""),
                multiSystemPattern = pattern?.key, credentialNotice = credential, reasoningFactors = c.reasons,
                durationDays = c.maxDays.takeIf { it != 0.0 },
            )
        }

        // 1. Emergency overrides everything
        if (safety.escalateNow || primary == "Emergency Medicine") {
            val organKey = pattern?.primary ?: (listOf(primary) + secondary).firstOrNull { it != "Emergency Medicine" && it != "General Medicine" }
            val em = SpecialistKb.specialistFor("Emergency Medicine")
            val plan = organKey?.let { listOf(ref(it, "After emergency assessment and stabilisation, for ongoing care.")) } ?: emptyList()
            return build(organKey ?: "Emergency Medicine", "emergency", "Emergency Care", em.doctorTitle, em, em.specialistQualification, "emergency",
                "Warning signs in what you described need immediate in-person emergency evaluation rather than an outpatient specialist appointment.",
                "Emergency departments can check vital signs, run urgent tests (ECG, blood tests, scans) and start treatment immediately.",
                false, em.gpFirstNote, false, "The emergency team will call the right specialist (e.g. a Cardiologist or Neurologist) if needed.",
                null, plan, listOf("Call 108 / 112 or go to the nearest emergency department now.",
                    "Do not drive yourself if you feel faint, breathless or have chest pain.",
                    "Carry your medicine list if it is at hand — do not delay to collect reports."))
        }

        // 2. A new, mild, everyday complaint: home care first, then a General Physician (routing.py is_everyday_complaint)
        if (urgency == "routine" && pattern == null && primary != "Paediatrics" && primary != "Obstetrics" && ctx.conditions.isEmpty() && !ctx.pregnant &&
            (ctx.ageYears == null || ctx.ageYears >= 5) && c.maxDays <= 7 && RoutingData.EVERYDAY.containsMatchIn(signal) && !RoutingData.NOT_EVERYDAY.containsMatchIn(signal)) {
            primary = "General Medicine"; secondary = emptyList()
            val gp = SpecialistKb.specialistFor("General Medicine")
            val why = "This is a common, mild problem that is new and has no warning signs. It usually settles at home within a few days."
            return build(null, "mbbs", "General Physician", gp.doctorTitle, gp, "MBBS or MD General Medicine", urgency, why, why, true, gp.gpFirstNote,
                false, "Not needed for this problem.", null, emptyList(), listOf("Rest, drink enough water and watch how it changes.",
                    "See a General Physician if it is not better in 3 days, or sooner if it gets worse."))
                .copy(gpFirstAppropriate = true, gpFirstNote = gp.gpFirstNote, everyday = true,
                    consultTiming = "Only if it is not better in 3 days, or sooner if it gets worse or a warning sign appears.")
        }

        // 3. Targeted care: always a specialist (best guess when the evidence is weak)
        if (primary == "General Medicine" || primary == "Internal Medicine") {
            val ranked = c.ranked.filter { it !in setOf("General Medicine", "Internal Medicine", "Emergency Medicine") }
            val guess = ranked.firstOrNull() ?: SpecialistKb.vagueComplaintSpecialty(signal)
            if (guess != null) { primary = guess; secondary = secondary.filter { it != guess } }
            bestGuess = true
            prof = PROFILE_BY_NAME[primary]
            kb = SpecialistKb.specialistFor(primary)
        } else if (c.topScore < 4 && pattern == null) {
            bestGuess = true
        }

        // 4. Specialist: broad vs super-speciality
        val hasDmTrigger = prof?.dmMchCues?.any { it in signal } == true
        val secPlan = (pattern?.secondary?.map { ref(it.specialty, it.whenText) } ?: emptyList())
            .ifEmpty { secondary.take(2).map { ref(it, "If your doctor finds features that involve this system as well.") } }
        val reasons2 = c.reasons.take(2).joinToString("; ").ifEmpty { "Your symptom pattern" }

        if (primary in RoutingData.SUPER_BY_DEFINITION) {
            val why = "$reasons2 points clearly to ${kb.department.lowercase()}. A ${kb.doctorTitle} (${kb.superQualification}) is trained to evaluate exactly this."
            return build(null, "dm_mch", "DM / MCh / DrNB Super-Specialist", "${kb.doctorTitle} — ${shortQual(kb.superQualification)}", kb,
                kb.superQualification ?: kb.specialistQualification, urgency, why,
                pattern?.whyFirst ?: kb.superWhen.ifEmpty { why }, false, kb.gpFirstNote, true,
                kb.superWhen.ifEmpty { "This organ system is managed by a super-specialist." },
                ref("Internal Medicine", "If a specialist appointment is not available within the advised time, an MD physician can start the evaluation and tests."),
                secPlan, listOf("Book an appointment with a ${kb.doctorTitle} in the ${kb.department} department.",
                    "Carry the reports and medicine list below — they save repeat tests.",
                    "Ask the specialist which of the suggested tests are needed before or after the examination."))
        }
        val needsSuper = kb.superQualification != null && hasDmTrigger
        val qual = if (needsSuper) kb.superQualification!! else kb.specialistQualification
        val why = "$reasons2 — this fits ${kb.department.lowercase()}, so a ${kb.doctorTitle} — ${shortQual(qual)} — is the appropriate doctor."
        val alt = secPlan.firstOrNull() ?: ref("Internal Medicine", "Only if this specialist is not available soon — an MD physician can start the evaluation.")
        val superNote = when {
            needsSuper -> kb.superWhen
            kb.superQualification != null && kb.superWhen.isNotEmpty() -> "Not needed now. ${kb.superQualification} is considered only if: ${kb.superWhen}"
            else -> "Not needed for this problem."
        }
        return build(null, if (needsSuper) "dm_mch" else "md_ms_dnb",
            if (needsSuper) "DM / MCh / DrNB Super-Specialist" else "MD / MS / DNB Specialist",
            "${kb.doctorTitle} — ${shortQual(qual)}", kb, qual, urgency, why, why,
            kb.gpFirstOk && primary !in RoutingData.DIRECT_ACCESS, kb.gpFirstNote, needsSuper, superNote, alt, secPlan,
            listOf("Book an appointment with a ${kb.doctorTitle} in the ${kb.department} department.",
                "Carry the reports and medicine list below.", "Ask which of the suggested tests are needed after the examination."))
    }
}
