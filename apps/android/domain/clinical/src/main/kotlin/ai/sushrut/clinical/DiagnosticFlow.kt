package ai.sushrut.clinical

import ai.sushrut.clinical.data.ClassificationData as D
import kotlin.math.min

enum class DiagnosticIntent {
    SYMPTOMS_DIAGNOSTIC_NEEDED,
    GENERAL_HEALTH_QUERY,
    CONVERSATION,
}

data class DiagnosticClassification(
    val intent: DiagnosticIntent,
    val score: Float,
    val threshold: Float,
    val triggersQuestioning: Boolean,
    val hasNewSymptoms: Boolean,
)

/**
 * Classifies whether a user turn requires diagnostic symptom questioning ("Symptoms/Diagnostic_Needed")
 * vs. a general health query or conversational small talk.
 *
 * After a diagnostic conclusion has already been reached, the probability/score for re-entering
 * diagnostic questioning is dampened (higher threshold + penalty when no new symptoms are present)
 * so follow-up questions are answered directly unless the user reports a heavy new symptom prompt.
 */
object DiagnosticClassifier {
    const val BASE_THRESHOLD = 0.35f
    const val POST_CONCLUSION_THRESHOLD = 0.78f
    private val BROAD_SYMPTOM_RX = Regex(
        "\\b(?:thirst\\w*|urinat\\w*|urine|peeing|uti|polyuria|polydipsia|dysuria|fatigue|tired\\w*|weak\\w*|dizz\\w*|" +
            "nausea|vomit\\w*|diarrh\\w*|constipat\\w*|bloat\\w*|heartburn|reflux|jaundice|" +
            "itch\\w*|burn\\w*|swell\\w*|blur\\w*|numb\\w*|tingl\\w*|tremor\\w*|seizure\\w*|faint\\w*|" +
            "weight\\s+(?:loss|gain)|appetite|sweat\\w*|palpitation\\w*|breathless\\w*|wheez\\w*|" +
            "rash|hives|bleed\\w*|bruis\\w*|discharge|period\\w*|cramp\\w*|cough|fever|chills|" +
            "pain|ache|aching|sore|stiff\\w*|lump|ulcer\\w*|insomnia|anxiet\\w*|depress\\w*)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val PERSONAL_COMPLAINT_RX = Regex(
        "\\b(?:i(?:'ve| have| am|'m)?\\s+(?:been|having|feeling|experiencing|noticing|getting|suffering)|" +
            "feeling\\s+(?:unusually|very|quite|really|so|weak|sick|unwell)|" +
            "is\\s+something\\s+wrong\\s+with\\s+me|what(?:'s|\\s+is)\\s+wrong\\s+with\\s+me|" +
            "for\\s+the\\s+past\\s+(?:few\\s+)?(?:days?|weeks?|months?)|unusually|frequently|constantly)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun classify(
        text: String,
        patient: Classification,
        extraction: Extraction,
        knownSymptoms: List<String>,
        currentlyQuestioning: Boolean,
        afterConclusion: Boolean,
        isSmallTalk: Boolean,
    ): DiagnosticClassification {
        if (isSmallTalk && !currentlyQuestioning) {
            return DiagnosticClassification(
                intent = DiagnosticIntent.CONVERSATION,
                score = 0.0f,
                threshold = if (afterConclusion) POST_CONCLUSION_THRESHOLD else BASE_THRESHOLD,
                triggersQuestioning = false,
                hasNewSymptoms = false,
            )
        }

        val t = text.trim()
        val low = t.lowercase()
        val knownSet = knownSymptoms.map { it.lowercase() }.toSet()
        val extractedNames = extraction.symptoms.map { it.name.lowercase() }.distinct()
        val newSymptoms = extractedNames.filter { it !in knownSet }
        val hasNew = newSymptoms.isNotEmpty()

        // If we are already in the middle of the 10-15 question session, keep the session active
        // unless the user is purely closing/greeting with no symptom context.
        if (currentlyQuestioning && !isSmallTalk) {
            return DiagnosticClassification(
                intent = DiagnosticIntent.SYMPTOMS_DIAGNOSTIC_NEEDED,
                score = 1.0f,
                threshold = BASE_THRESHOLD,
                triggersQuestioning = true,
                hasNewSymptoms = hasNew,
            )
        }

        val broadMatches = BROAD_SYMPTOM_RX.findAll(low).map { it.value.lowercase() }.distinct().count()
        val hasSymptomCue = D.SYMPTOM_RX.containsMatchIn(low) || broadMatches > 0
        val hasPersonalFrame = D.FIRST_PERSON_RX.containsMatchIn(t) && PERSONAL_COMPLAINT_RX.containsMatchIn(low)

        var score = 0.0f
        if (newSymptoms.isNotEmpty()) score += min(0.65f, 0.45f + 0.15f * (newSymptoms.size - 1))
        else if (extractedNames.isNotEmpty()) score += 0.30f

        if (broadMatches >= 2) score += 0.50f
        else if (hasSymptomCue) score += 0.35f
        else if (hasPersonalFrame) score += 0.40f

        if (D.CHARACTERIZATION_RX.containsMatchIn(t)) score += 0.15f
        if (D.EMERGENCY_RX.containsMatchIn(low)) score += 0.20f

        when (patient.primaryCategory) {
            "SYMPTOM_REPORTING", "EMERGENCY_ASSESSMENT" -> score += 0.25f
            "CLINICAL_QUESTIONING", "POSSIBLE_CONDITIONS" -> if (D.FIRST_PERSON_RX.containsMatchIn(t) || hasSymptomCue) score += 0.20f
            "GENERAL_HEALTH_QUERY", "PATIENT_EDUCATION", "TREATMENT_MEDICATION" ->
                if (!hasSymptomCue && !hasPersonalFrame && extractedNames.isEmpty()) score -= 0.30f
            "CONVERSATION" -> if (!hasSymptomCue && !hasPersonalFrame && extractedNames.isEmpty()) score -= 0.40f
        }

        // Dampen after conclusion when there are no genuinely new symptoms
        if (afterConclusion && !hasNew) {
            score -= 0.25f
        }

        val clamped = score.coerceIn(0.0f, 1.0f)
        val threshold = if (afterConclusion) POST_CONCLUSION_THRESHOLD else BASE_THRESHOLD
        val triggers = clamped >= threshold
        val intent = when {
            triggers -> DiagnosticIntent.SYMPTOMS_DIAGNOSTIC_NEEDED
            patient.primaryCategory == "CONVERSATION" -> DiagnosticIntent.CONVERSATION
            else -> DiagnosticIntent.GENERAL_HEALTH_QUERY
        }

        return DiagnosticClassification(
            intent = intent,
            score = clamped,
            threshold = threshold,
            triggersQuestioning = triggers,
            hasNewSymptoms = hasNew,
        )
    }
}

/**
 * How many questions the person wants before the conclusion (Settings → Diagnose). [questions] is the most the
 * interview asks; a clear-cut presentation may conclude a little earlier when the evidence has converged.
 */
enum class DiagnoseDepth(val code: String, val questions: Int) {
    SHORT("short", 5), MEDIUM("medium", 10), LONG("long", 15);

    companion object {
        val DEFAULT = MEDIUM
        fun of(code: String?): DiagnoseDepth = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

data class ComplexityWindow(
    val minQuestions: Int,
    val maxQuestions: Int,
    val level: String, // "simple" | "moderate" | "complex"
)

data class ConvergenceDecision(
    val shouldConclude: Boolean,
    val readiness: Float,
    val slotCoverage: Float,
    val margin: Float,
    val streak: Int,
    val nextTopCondition: String?,
    val window: ComplexityWindow,
)

/**
 * Complexity-Adaptive Information-Gain & Differential-Convergence Stopping (CA-IG-DCS).
 *
 * Adapts the questioning window [minQuestions..maxQuestions] to the complexity of the presentation:
 * - Simple single-symptom complaint -> 3..8 questions
 * - Moderate multi-symptom / systemic complaint -> 5..11 questions
 * - Complex / comorbid / high-stakes complaint -> 7..14 questions
 *
 * Prevents premature or hallucinated conclusions by combining:
 * 1. On-device clinical slot coverage (C_slots)
 * 2. Evidence-grounded differential margin between top-1 and top-2 hypotheses (Delta_margin)
 * 3. Top-1 hypothesis stability across consecutive turns (S_diff)
 */
object DifferentialConvergence {
    const val MIN_QUESTIONS = 3
    const val MAX_QUESTIONS = 14
    const val READINESS_THRESHOLD = 0.72f

    fun complexityWindow(
        all: Extraction,
        memory: InterviewMemory,
        emergency: Boolean,
        depth: DiagnoseDepth? = null,
    ): ComplexityWindow {
        val adaptive = adaptiveWindow(all, memory, emergency)
        if (depth == null) return adaptive
        // The chosen depth sets the budget. Simple complaints may stop up to a fifth early once readiness is high;
        // moderate ones one question early; complex or high-stakes ones use the whole budget.
        // The window counts the assistant's replies, and the conclusion is a reply of its own: N questions, then the
        // conclusion as reply N + 1.
        val max = depth.questions
        val slack = when (adaptive.level) { "simple" -> max / 5; "moderate" -> 1; else -> 0 }
        return ComplexityWindow(minQuestions = (max - slack).coerceAtLeast(1) + 1, maxQuestions = max + 1, level = adaptive.level)
    }

    private fun adaptiveWindow(
        all: Extraction,
        memory: InterviewMemory,
        emergency: Boolean,
    ): ComplexityWindow {
        val symCount = all.symptoms.map { it.name }.distinct().size
        val hasComorbidities = memory.knownConditions.isNotEmpty() || memory.knownMedications.isNotEmpty() ||
            all.history.isNotEmpty() || all.medications.isNotEmpty()
        val hasSystemic = all.symptoms.any {
            it.name in setOf("fever", "dizziness", "chest pain", "shortness of breath", "fatigue", "headache", "abdominal pain")
        }
        return when {
            emergency || symCount >= 3 || (symCount >= 2 && hasComorbidities) ->
                ComplexityWindow(minQuestions = 7, maxQuestions = 14, level = "complex")
            symCount >= 2 || hasSystemic || hasComorbidities ->
                ComplexityWindow(minQuestions = 5, maxQuestions = 11, level = "moderate")
            else ->
                ComplexityWindow(minQuestions = 3, maxQuestions = 8, level = "simple")
        }
    }

    fun slotCoverage(
        all: Extraction,
        memory: InterviewMemory,
        askedKeys: Set<String>,
        profileAge: Boolean,
        profileSex: Boolean,
    ): Float {
        val slots = listOf(
            // 1. Duration / onset
            memory.activeSymptomsHaveDuration || all.symptoms.any { it.duration != null } || askedKeys.any { "duration" in it || "onset" in it },
            // 2. Severity / functional impact
            memory.activeSymptomsHaveSeverity || all.symptoms.any { it.severity != "unknown" || !it.functionalImpact.isNullOrEmpty() } || askedKeys.any { "severity" in it },
            // 3. Triggers / character / location
            memory.activeSymptomTriggers.isNotEmpty() || askedKeys.any { "trigger" in it || "location" in it || "character" in it || "pattern" in it },
            // 4. Associated symptoms checked
            all.symptoms.size >= 2 || askedKeys.any { "assoc" in it || "red_flag" in it },
            // 5. Past medical history
            memory.knownConditions.isNotEmpty() || all.history.isNotEmpty() || askedKeys.any { "pmh" in it || "chronic" in it || "previous" in it },
            // 6. Current medications
            memory.knownMedications.isNotEmpty() || all.medications.isNotEmpty() || askedKeys.any { "med" in it },
            // 7. Demographics (age or sex)
            profileAge || profileSex || askedKeys.any { "age" in it || "gender" in it },
        )
        val covered = slots.count { it }
        return covered.toFloat() / slots.size.toFloat()
    }

    private fun likelihoodWeight(likelihood: String?): Float = when (likelihood?.lowercase()) {
        "high" -> 0.85f
        "moderate" -> 0.50f
        "low" -> 0.20f
        else -> 0.40f
    }

    /**
     * Cross-checks each condition's claimed `supporting` evidence against actual extracted user facts
     * so ungrounded/hallucinated claims do not inflate confidence.
     */
    fun groundedMargin(
        conditions: List<PossibleCondition>,
        all: Extraction,
        userTexts: List<String>,
    ): Float {
        if (conditions.isEmpty()) return 0.0f
        val corpus = (userTexts + all.symptoms.map { it.name } + all.history.map { it.normalizedName })
            .joinToString(" ").lowercase()

        val scored = conditions.map { c ->
            val base = likelihoodWeight(c.likelihood)
            val supporting = c.supporting
            val groundingRatio = if (supporting.isEmpty()) {
                0.7f
            } else {
                val grounded = supporting.count { claim ->
                    val tokens = claim.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 }
                    tokens.isEmpty() || tokens.any { it in corpus }
                }
                grounded.toFloat() / supporting.size.toFloat()
            }
            val penalty = (c.against.size * 0.08f).coerceAtMost(0.25f)
            (base * (0.4f + 0.6f * groundingRatio) - penalty).coerceIn(0.0f, 1.0f)
        }.sortedDescending()

        val top1 = scored[0]
        val top2 = if (scored.size > 1) scored[1] else 0.0f
        return (top1 - top2).coerceIn(0.0f, 1.0f)
    }

    fun evaluate(
        questionsAsked: Int,
        all: Extraction,
        memory: InterviewMemory,
        askedKeys: Set<String>,
        profileAge: Boolean,
        profileSex: Boolean,
        userTexts: List<String>,
        hiddenConditions: List<PossibleCondition>,
        lastTopCondition: String?,
        lastStreak: Int,
        modelReadyToConclude: Boolean,
        patientDeclined: Boolean,
        emergency: Boolean = false,
        depth: DiagnoseDepth? = null,
    ): ConvergenceDecision {
        val window = complexityWindow(all, memory, emergency, depth)
        val cSlots = slotCoverage(all, memory, askedKeys, profileAge, profileSex)
        val margin = groundedMargin(hiddenConditions, all, userTexts)
        val topName = hiddenConditions.firstOrNull()?.nameEn?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val nextStreak = when {
            topName == null -> 0
            topName == lastTopCondition -> lastStreak + 1
            else -> 1
        }
        val stability = min(1.0f, nextStreak / 2.0f)
        val readiness = (0.40f * cSlots + 0.35f * margin + 0.25f * stability).coerceIn(0.0f, 1.0f)

        val shouldConclude = when {
            patientDeclined -> true
            questionsAsked >= window.maxQuestions -> true
            questionsAsked < window.minQuestions -> false
            else -> readiness >= READINESS_THRESHOLD && modelReadyToConclude
        }

        return ConvergenceDecision(
            shouldConclude = shouldConclude,
            readiness = readiness,
            slotCoverage = cSlots,
            margin = margin,
            streak = nextStreak,
            nextTopCondition = topName,
            window = window,
        )
    }
}
