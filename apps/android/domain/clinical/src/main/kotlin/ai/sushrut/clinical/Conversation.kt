package ai.sushrut.clinical

import ai.sushrut.clinical.data.ClassificationData as D
import ai.sushrut.clinical.data.ConversationData
import ai.sushrut.clinical.data.Rx

/**
 * Ports of `conversation/classification.py`, `conversation/question_loop.py` and
 * `conversation/state.py::classify_interruption`. Values are the backend's enum strings, so the app can
 * render server payloads and on-device results with the same code ([ConsultationStage.parse] etc.).
 */
data class TurnContext(
    val previousStage: String? = null,
    val previousCategories: List<String> = emptyList(),
    val hasActiveComplaint: Boolean = false,
    val assessmentGiven: Boolean = false,
    val lastAiQuestion: String? = null,
    val lastAiQuestionDimension: String? = null,
    val knownSymptoms: List<String> = emptyList(),
)

data class Classification(
    val speaker: String,
    val primaryCategory: String,
    val secondaryCategories: List<String>,
    val consultationStage: String,
    val responseType: String,
    val relatedSymptoms: List<String> = emptyList(),
    val clinicalContextReference: List<String> = emptyList(),
    val safetyLevel: String = "ROUTINE",
    val confidence: String = "medium",
    val requiresClarification: Boolean = false,
    val questionDimension: String? = null,
    val reasons: List<String> = emptyList(),
    val version: String = D.VERSION,
) {
    fun primaryLabel(lang: String) = D.CATEGORY_LABELS[primaryCategory]?.get(labelLang(lang)) ?: primaryCategory
    fun stageLabel(lang: String) = D.STAGE_LABELS[consultationStage]?.get(labelLang(lang)) ?: consultationStage
    val responseTypeLabel: String get() = D.RESPONSE_TYPE_LABELS[responseType] ?: responseType
    private fun labelLang(l: String) = if (l in setOf("en", "bn", "hi")) l else "en"
}

/** One earlier turn, as stored in Room or sent by the server. */
data class HistoryTurn(
    val role: String,                         // user | assistant
    val content: String,
    val classification: Classification? = null,
    val hasPossibleConditions: Boolean = false,
)

data class StageProgress(val visited: List<String>, val active: String?, val emergency: Boolean)

/** What the assistant's reply carried, for [ConversationClassifier.classifyAssistantReply]. */
data class ReplyFacts(
    val kind: String? = null,
    val conditionNames: List<String> = emptyList(),
    val hasSuggestedTests: Boolean = false,
    val redFlag: Boolean = false,
    val followupDimension: String? = null,    // non-null ⇒ a follow-up question was asked
    val hasFollowup: Boolean = followupDimension != null,
    val routingTier: String? = null,
    val routingUrgency: String? = null,
    val routingHasTitle: Boolean = false,
    val hasInvestigations: Boolean = false,
)

object ConversationClassifier {
    private val CATEGORIES = ConversationCategory.entries.map { it.name }.toSet()
    private val STAGES = ConsultationStage.entries.map { it.name }.toSet()
    private val HOSPITAL_RX = Rx("hospital|হাসপাতাল|अस्पताल|emergency|জরুরি")
    private val WS = Regex("\\s+")
    private val AFTER_CONCLUSION_NEW = Rx("\\b(?:new symptom|another problem|also started|now i have)\\b", true)

    private fun validate(c: Classification): Classification {
        var primary = c.primaryCategory
        var clar = c.requiresClarification
        if (primary !in CATEGORIES) { primary = "CLARIFICATION_REQUIRED"; clar = true }
        return c.copy(
            primaryCategory = primary, requiresClarification = clar,
            secondaryCategories = c.secondaryCategories.filter { it in CATEGORIES && it != primary }.distinct().take(3),
            consultationStage = if (c.consultationStage in STAGES) c.consultationStage else "SYMPTOM_COLLECTION",
            confidence = if (c.confidence in setOf("high", "medium", "low")) c.confidence else "medium",
        )
    }

    private fun safetyLevel(emergency: Boolean, severity: String? = null, urgency: String? = null) = when {
        emergency -> "EMERGENCY"
        severity in setOf("urgent", "mental_health") || urgency == "emergency" -> "URGENT"
        urgency in setOf("priority", "see_doctor_24h") -> "PRIORITY"
        else -> "ROUTINE"
    }

    fun classifyPatientUtterance(
        text: String, ctx: TurnContext = TurnContext(), emergency: Boolean = false, safetySeverity: String? = null,
        symptoms: List<String> = emptyList(), symptomIds: List<String> = emptyList(),
    ): Classification {
        val t = text.trim()
        val low = t.lowercase()
        val syms = symptoms.filter { it.isNotEmpty() }
        val isQ = D.QUESTION_RX.containsMatchIn(t)
        val hits = mutableListOf<String>()
        val reasons = mutableListOf<String>()
        val emergencyRx = D.EMERGENCY_RX.containsMatchIn(low)

        val hasSymptom = syms.isNotEmpty() || D.SYMPTOM_RX.containsMatchIn(low)
        if (emergency || (emergencyRx && !isQ)) { hits += "EMERGENCY_ASSESSMENT"; reasons += "emergency warning sign" }
        if (D.CORRECTION_RX.containsMatchIn(t)) { hits += "CORRECTION"; reasons += "patient corrects earlier information" }
        if (D.SUMMARY_RX.containsMatchIn(t) && isQ) { hits += "CONSULTATION_SUMMARY"; reasons += "asks for a summary" }
        if (isQ) {
            if (D.TEST_RX.containsMatchIn(t)) { hits += "TESTS_INVESTIGATIONS"; reasons += "asks about tests" }
            if (D.MEDICATION_RX.containsMatchIn(t)) { hits += "TREATMENT_MEDICATION"; reasons += "asks about medicine / treatment" }
            if (D.CAUSE_RX.containsMatchIn(t)) { hits += "POSSIBLE_CONDITIONS"; reasons += "asks what could explain it" }
            if (D.GUIDANCE_RX.containsMatchIn(t)) {
                hits += "MEDICAL_GUIDANCE"; reasons += "asks what to do next"
                if (HOSPITAL_RX.containsMatchIn(low)) { hits += "EMERGENCY_ASSESSMENT"; reasons += "asks whether urgent care is needed" }
            }
            if (D.MORE_INFO_RX.containsMatchIn(t)) { hits += "CLINICAL_QUESTIONING"; reasons += "asks what else is needed" }
            if (D.EDUCATION_RX.containsMatchIn(t) && hits.none { it in setOf("TESTS_INVESTIGATIONS", "TREATMENT_MEDICATION", "MEDICAL_GUIDANCE") }) {
                val personal = D.FIRST_PERSON_RX.containsMatchIn(t) && ctx.hasActiveComplaint
                if (!personal && !D.CAUSE_RX.containsMatchIn(t)) { hits += "PATIENT_EDUCATION"; reasons += "general health question" }
                else if (ctx.hasActiveComplaint) { hits += "MEDICAL_GUIDANCE"; reasons += "lifestyle question about the ongoing problem" }
            }
        }
        if (D.HISTORY_RX.containsMatchIn(t)) { hits += "PATIENT_HISTORY"; reasons += "medical history / medicines / habits" }
        if (hasSymptom && !(isQ && syms.isEmpty() && "PATIENT_EDUCATION" in hits)) {
            if (ctx.assessmentGiven) { // after a conclusion only a clearly new problem starts symptom collection again
                val low = ctx.knownSymptoms.map { it.lowercase() }.toSet()
                if (syms.count { it.lowercase() !in low } >= 2 || AFTER_CONCLUSION_NEW.containsMatchIn(t)) {
                    hits += "SYMPTOM_REPORTING"; reasons += "heavy new symptom signal after conclusion"
                } else if (isQ) { hits += "MEDICAL_GUIDANCE"; reasons += "post-conclusion follow-up question" }
            } else { hits += "SYMPTOM_REPORTING"; reasons += "describes a symptom" }
        }
        val answering = ctx.lastAiQuestion != null && ctx.lastAiQuestion.isNotEmpty() && !isQ
        if (hits.isEmpty() && !isQ && ctx.hasActiveComplaint && D.CHARACTERIZATION_RX.containsMatchIn(t)) {
            hits += "SYMPTOM_REPORTING"; reasons += "adds timing / trigger detail to the current complaint"
        }
        val wordCount = t.split(WS).count { it.isNotEmpty() }
        if (answering && hits.isEmpty() && (D.SHORT_ANSWER_RX.containsMatchIn(t) || D.CHARACTERIZATION_RX.containsMatchIn(t) || wordCount <= 12)) {
            hits += if ((ctx.lastAiQuestionDimension ?: "") in D.HISTORY_DIMENSIONS) "PATIENT_HISTORY" else "SYMPTOM_REPORTING"
            reasons += "answers the doctor's question"
        }
        if (hits.isEmpty() && (D.GREETING_RX.containsMatchIn(t) || D.THANKS_RX.containsMatchIn(t))) { hits += "CONVERSATION"; reasons += "greeting / closing" }
        if (hits.isEmpty()) {
            when {
                isQ && ctx.hasActiveComplaint -> { hits += "MEDICAL_GUIDANCE"; reasons += "question within an ongoing consultation" }
                isQ -> { hits += "GENERAL_HEALTH_QUERY"; reasons += "unclear health question" }
                else -> { hits += "CLARIFICATION_REQUIRED"; reasons += "intent unclear" }
            }
        }

        val order = listOf("EMERGENCY_ASSESSMENT", "CORRECTION", "CONSULTATION_SUMMARY", "TESTS_INVESTIGATIONS",
            "TREATMENT_MEDICATION", "POSSIBLE_CONDITIONS", "MEDICAL_GUIDANCE", "CLINICAL_QUESTIONING", "SYMPTOM_REPORTING",
            "PATIENT_HISTORY", "PATIENT_EDUCATION", "CONVERSATION", "GENERAL_HEALTH_QUERY", "CLARIFICATION_REQUIRED")
        val hitSet = hits.distinct()
        val primary = when {
            "EMERGENCY_ASSESSMENT" in hitSet && !(emergency || emergencyRx) -> "MEDICAL_GUIDANCE"
            "SYMPTOM_REPORTING" in hitSet && !isQ && hitSet.any { it == "TESTS_INVESTIGATIONS" || it == "TREATMENT_MEDICATION" } -> "SYMPTOM_REPORTING"
            else -> order.first { it in hitSet }
        }
        val secondary = hitSet.filter { it != primary }

        val prev = ctx.previousStage
        val stage = when (primary) {
            "EMERGENCY_ASSESSMENT" -> "EMERGENCY_ESCALATION"
            "CORRECTION" -> "ASSESSMENT_REVIEW"
            "CONSULTATION_SUMMARY" -> "CONSULTATION_SUMMARY"
            "TESTS_INVESTIGATIONS" -> "INVESTIGATION_PLANNING"
            "POSSIBLE_CONDITIONS" -> "DIFFERENTIAL_ASSESSMENT"
            "MEDICAL_GUIDANCE", "TREATMENT_MEDICATION" -> "GUIDANCE_AND_RECOMMENDATIONS"
            "CLINICAL_QUESTIONING" -> "TARGETED_FOLLOW_UP"
            "PATIENT_HISTORY" -> "MEDICAL_HISTORY_COLLECTION"
            "SYMPTOM_REPORTING" -> {
                val known = ctx.knownSymptoms.map { it.lowercase() }.toSet()
                val newSymptom = syms.isNotEmpty() && syms.any { it.lowercase() !in known }
                when {
                    !ctx.hasActiveComplaint -> "SYMPTOM_COLLECTION"
                    newSymptom && ctx.assessmentGiven -> "SYMPTOM_COLLECTION"
                    answering && prev in setOf("TARGETED_FOLLOW_UP", "SYMPTOM_CHARACTERIZATION", "MEDICAL_HISTORY_COLLECTION") -> prev!!
                    D.CHARACTERIZATION_RX.containsMatchIn(t) || answering -> "SYMPTOM_CHARACTERIZATION"
                    else -> "SYMPTOM_COLLECTION"
                }
            }
            "CONVERSATION" -> when {
                D.THANKS_RX.containsMatchIn(t) && ctx.hasActiveComplaint -> "CONSULTATION_COMPLETED"
                !ctx.hasActiveComplaint -> "GREETING_AND_ONBOARDING"
                else -> prev ?: "GREETING_AND_ONBOARDING"
            }
            else -> prev ?: "GREETING_AND_ONBOARDING"
        }
        val rtype = when {
            primary == "CORRECTION" -> "PATIENT_CORRECTION"
            primary == "CONVERSATION" -> "PATIENT_GREETING"
            isQ -> "PATIENT_QUESTION"
            primary == "PATIENT_HISTORY" -> "PATIENT_HISTORY_STATEMENT"
            ctx.hasActiveComplaint || answering -> "ADDITIONAL_SYMPTOM_INFORMATION"
            else -> "PATIENT_SYMPTOM_REPORT"
        }
        val strong = primary != "GENERAL_HEALTH_QUERY" && primary != "CLARIFICATION_REQUIRED"
        return validate(Classification(
            speaker = "patient", primaryCategory = primary, secondaryCategories = secondary, consultationStage = stage,
            responseType = rtype, relatedSymptoms = syms.take(6), clinicalContextReference = symptomIds.filter { it.isNotEmpty() }.take(6),
            safetyLevel = safetyLevel(primary == "EMERGENCY_ASSESSMENT" && (emergency || emergencyRx), severity = safetySeverity),
            confidence = if (strong && reasons.size <= 2) "high" else if (strong) "medium" else "low",
            requiresClarification = primary == "CLARIFICATION_REQUIRED", reasons = reasons.take(4),
        ))
    }

    fun classifyAssistantReply(reply: String, patient: Classification? = null, facts: ReplyFacts = ReplyFacts(),
                               ctx: TurnContext = TurnContext()): Classification {
        val k = (facts.kind ?: "").trim()
        val text = reply.trim()
        val conds = facts.conditionNames
        val mentionsCondition = conds.any { it.isNotEmpty() && it.lowercase().take(12) in text.lowercase() } ||
            D.EXPLAINS_CAUSE_RX.containsMatchIn(text) || D.CAUSE_RX.containsMatchIn(text)
        val hasTests = facts.hasInvestigations || facts.hasSuggestedTests
        val asks = text.trimEnd().let { it.endsWith("?") || it.endsWith("？") || it.endsWith("؟") } || facts.hasFollowup
        val pCat = patient?.primaryCategory
        val secondary = mutableListOf<String>()
        val reasons = mutableListOf<String>()
        val prevOr = ctx.previousStage ?: "GREETING_AND_ONBOARDING"

        val cat: String; val stage: String; val rtype: String
        when {
            facts.redFlag || facts.routingTier == "emergency" || k == "emergency" -> {
                cat = "EMERGENCY_ASSESSMENT"; stage = "EMERGENCY_ESCALATION"; rtype = "EMERGENCY_INSTRUCTION"; reasons += "emergency instructions"
            }
            k in D.CONVERSATION_KINDS -> {
                val closing = k == "thanks_bye"
                cat = "CONVERSATION"
                stage = if (closing && ctx.hasActiveComplaint) "CONSULTATION_COMPLETED"
                else if (ctx.previousStage != null && ctx.hasActiveComplaint) ctx.previousStage else "GREETING_AND_ONBOARDING"
                rtype = if (!closing) "GREETING" else "ACKNOWLEDGEMENT"
            }
            k == "clarify" -> { cat = "CLINICAL_QUESTIONING"; stage = "CHIEF_COMPLAINT_IDENTIFICATION"; rtype = "CLARIFYING_QUESTION" }
            k == "medicine" || pCat == "TREATMENT_MEDICATION" -> { cat = "TREATMENT_MEDICATION"; stage = "GUIDANCE_AND_RECOMMENDATIONS"; rtype = "MEDICATION_EXPLANATION" }
            k == "lab_report" || pCat == "TESTS_INVESTIGATIONS" -> { cat = "TESTS_INVESTIGATIONS"; stage = "INVESTIGATION_PLANNING"; rtype = "TEST_EXPLANATION" }
            pCat == "CONSULTATION_SUMMARY" -> { cat = "CONSULTATION_SUMMARY"; stage = "CONSULTATION_SUMMARY"; rtype = "CONSULTATION_SUMMARY" }
            pCat == "CORRECTION" -> {
                cat = "CORRECTION"; stage = "ASSESSMENT_REVIEW"; rtype = if (asks) "FOLLOW_UP_QUESTION" else "PRELIMINARY_ASSESSMENT"
                if (conds.isNotEmpty()) secondary += "POSSIBLE_CONDITIONS"
                reasons += "updates the assessment after a correction"
            }
            pCat == "POSSIBLE_CONDITIONS" -> { cat = "POSSIBLE_CONDITIONS"; stage = "DIFFERENTIAL_ASSESSMENT"; rtype = "POSSIBLE_CONDITION_EXPLANATION" }
            pCat == "MEDICAL_GUIDANCE" -> { cat = "MEDICAL_GUIDANCE"; stage = "GUIDANCE_AND_RECOMMENDATIONS"; rtype = "MEDICAL_RECOMMENDATION" }
            (k in D.EDUCATION_KINDS || pCat == "PATIENT_EDUCATION") &&
                !(facts.hasFollowup && ctx.hasActiveComplaint && pCat != "PATIENT_EDUCATION") -> {
                if (ctx.hasActiveComplaint && pCat != "PATIENT_EDUCATION") {
                    cat = "MEDICAL_GUIDANCE"; stage = "GUIDANCE_AND_RECOMMENDATIONS"; rtype = "MEDICAL_RECOMMENDATION"
                } else { cat = "PATIENT_EDUCATION"; stage = prevOr; rtype = "PATIENT_EDUCATION" }
            }
            facts.hasFollowup -> {
                val dim = facts.followupDimension ?: ""
                stage = when (dim) {
                    in D.HISTORY_DIMENSIONS -> "MEDICAL_HISTORY_COLLECTION"
                    in D.CHARACTERIZATION_DIMENSIONS -> "SYMPTOM_CHARACTERIZATION"
                    else -> "TARGETED_FOLLOW_UP"
                }
                cat = if (ctx.assessmentGiven) "FURTHER_QUESTIONING" else "CLINICAL_QUESTIONING"
                rtype = if (dim in D.CHARACTERIZATION_DIMENSIONS) "CLARIFYING_QUESTION" else "FOLLOW_UP_QUESTION"
                if (mentionsCondition && conds.isNotEmpty()) secondary += "POSSIBLE_CONDITIONS"
                reasons += "asks a ${dim.ifEmpty { "follow-up" }} question"
            }
            conds.isNotEmpty() || k == "symptoms" -> {
                val first = !ctx.assessmentGiven
                cat = if (first) "INITIAL_ASSESSMENT" else "POSSIBLE_CONDITIONS"
                stage = if (first) "INITIAL_CLINICAL_ASSESSMENT" else "DIFFERENTIAL_ASSESSMENT"
                rtype = if (first) "PRELIMINARY_ASSESSMENT" else "POSSIBLE_CONDITION_EXPLANATION"
                if (conds.isNotEmpty() && first) secondary += "POSSIBLE_CONDITIONS"
                if (asks) secondary += "FURTHER_QUESTIONING"
            }
            asks && ctx.hasActiveComplaint -> { cat = "CLINICAL_QUESTIONING"; stage = "TARGETED_FOLLOW_UP"; rtype = "FOLLOW_UP_QUESTION" }
            ctx.hasActiveComplaint -> { cat = "MEDICAL_GUIDANCE"; stage = "GUIDANCE_AND_RECOMMENDATIONS"; rtype = "CLINICAL_EXPLANATION" }
            else -> { cat = "GENERAL_HEALTH_QUERY"; stage = prevOr; rtype = "PATIENT_EDUCATION" }
        }
        if (cat !in setOf("EMERGENCY_ASSESSMENT", "CONVERSATION", "PATIENT_EDUCATION")) {
            if (hasTests && cat != "TESTS_INVESTIGATIONS") secondary += "TESTS_INVESTIGATIONS"
            if (facts.routingHasTitle && cat != "MEDICAL_GUIDANCE") secondary += "MEDICAL_GUIDANCE"
            if (asks && cat !in setOf("CLINICAL_QUESTIONING", "FURTHER_QUESTIONING"))
                secondary += if (ctx.assessmentGiven) "FURTHER_QUESTIONING" else "CLINICAL_QUESTIONING"
        }
        if (facts.routingUrgency in setOf("priority", "emergency") && cat != "EMERGENCY_ASSESSMENT") reasons += "time-sensitive advice"
        return validate(Classification(
            speaker = "assistant", primaryCategory = cat, secondaryCategories = secondary, consultationStage = stage, responseType = rtype,
            relatedSymptoms = patient?.relatedSymptoms ?: emptyList(), clinicalContextReference = patient?.clinicalContextReference ?: emptyList(),
            safetyLevel = safetyLevel(cat == "EMERGENCY_ASSESSMENT", urgency = facts.routingUrgency),
            confidence = if (k.isNotEmpty() || facts.hasFollowup || facts.redFlag) "high" else "medium",
            questionDimension = facts.followupDimension?.ifEmpty { null }, reasons = reasons.take(4),
        ))
    }

    fun contextFromHistory(history: List<HistoryTurn>, symptoms: List<String> = emptyList()): TurnContext {
        var prevStage: String? = null
        val prevCats = mutableListOf<String>()
        var active = false
        var assessed = false
        var lastQ: String? = null
        var lastDim: String? = null
        val known = symptoms.filter { it.isNotEmpty() }.toMutableList()
        for (h in history) {
            val cl = h.classification
            if (cl != null) {
                prevStage = cl.consultationStage.ifEmpty { null } ?: prevStage
                val pc = cl.primaryCategory
                prevCats += pc
                if (pc == "SYMPTOM_REPORTING" || pc == "EMERGENCY_ASSESSMENT" || cl.relatedSymptoms.isNotEmpty()) active = true
                cl.relatedSymptoms.forEach { if (it !in known) known += it }
                if (h.role == "assistant" && (cl.responseType in setOf("PRELIMINARY_ASSESSMENT", "POSSIBLE_CONDITION_EXPLANATION") ||
                        "POSSIBLE_CONDITIONS" in cl.secondaryCategories || pc in setOf("INITIAL_ASSESSMENT", "POSSIBLE_CONDITIONS"))) assessed = true
            } else {
                if (h.role == "user" && D.SYMPTOM_RX.containsMatchIn(h.content.lowercase())) active = true
                if (h.role == "assistant" && h.hasPossibleConditions) assessed = true
            }
            if (h.role == "assistant") {
                val q = h.content.trim()
                val asked = q.endsWith("?") || q.endsWith("？") || q.endsWith("؟") || cl?.responseType in setOf("FOLLOW_UP_QUESTION", "CLARIFYING_QUESTION")
                lastQ = if (asked) q.ifEmpty { "follow-up question" } else null
                lastDim = cl?.questionDimension
            } else if (h.role == "user") lastQ = null
        }
        if (known.isNotEmpty()) active = true
        return TurnContext(prevStage, prevCats, active, assessed, lastQ, lastDim, known)
    }

    data class Exchange(val patient: Classification, val assistant: Classification, val progress: StageProgress)

    /** Classify one patient turn and the reply to it using the whole consultation so far (shared by text and voice). */
    fun classifyExchange(userText: String, reply: String, lang: String, history: List<HistoryTurn>, facts: ReplyFacts,
                         ref: java.time.LocalDateTime = java.time.LocalDateTime.now()): Exchange {
        val ext = SymptomExtractor.extract(userText, ref)
        val saf = ClinicalSafety.evaluate(userText, lang, extraction = ext)
        val patient = classifyPatientUtterance(userText, contextFromHistory(history), emergency = saf.escalateNow || facts.redFlag,
            safetySeverity = saf.severity, symptoms = ext.symptoms.map { it.name })
        val after = contextFromHistory(history + HistoryTurn("user", userText, patient))
        val assistant = classifyAssistantReply(reply, patient, facts, after)
        return Exchange(patient, assistant, progress(history.map { it.classification } + patient + assistant))
    }

    fun progress(classifications: List<Classification?>): StageProgress {
        val visited = mutableListOf<String>()
        var active: String? = null
        for (c in classifications) {
            val st = c?.consultationStage?.ifEmpty { null } ?: continue
            active = st
            if (st !in visited) visited += st
        }
        return StageProgress(visited, active, "EMERGENCY_ESCALATION" in visited)
    }
}

object QuestionLoop {
    fun endsWithQuestion(text: String) = text.trimEnd().trimEnd('"', '\'', '”', ')').let { it.endsWith("?") || it.endsWith("？") || it.endsWith("؟") }

    fun dropTrailingQuestions(reply: String): String {
        val text = reply.trimEnd()
        val paras = text.split("\n").toMutableList()
        while (paras.isNotEmpty()) {
            val sents = ConversationData.SENT_SPLIT.split(paras.last().trim()).toMutableList()
            while (sents.isNotEmpty() && sents.last().trim().let { it.endsWith("?") || it.endsWith("？") || it.endsWith("؟") }) sents.removeAt(sents.size - 1)
            if (sents.isNotEmpty() && sents.any { it.isNotBlank() }) { paras[paras.size - 1] = sents.joinToString(" "); break }
            paras.removeAt(paras.size - 1)
        }
        return paras.joinToString("\n").trimEnd().ifEmpty { text }
    }

    private fun pick(lang: String, item: List<String>) = when (lang) { "bn" -> item[2]; "hi" -> item[3]; else -> item[1] }

    fun nextStageQuestion(stage: String?, lang: String = "en", askedTexts: List<String> = emptyList()): String {
        val asked = askedTexts.joinToString(" ").lowercase()
        val order = listOf(stage ?: "GREETING_AND_ONBOARDING") + ConversationData.FALLBACK_PATH.filter { it != stage }
        for (st in order) for (item in ConversationData.STAGE_QUESTIONS[st] ?: emptyList()) {
            if (listOf("en", "bn", "hi").all { pick(it, item).lowercase().take(40) !in asked }) return pick(lang, item)
        }
        return pick(lang, ConversationData.ANYTHING_ELSE)
    }

    private val FRAGMENT_END = Regex("[.!?।？\\n]")
    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}\\p{M}]+"), " ").trim()

    /** The reply's last words after its final full stop / question mark / line break, when it stops mid-sentence. */
    fun danglingFragment(reply: String): String {
        val t = reply.trimEnd()
        val i = FRAGMENT_END.findAll(t).lastOrNull()?.range?.last ?: -1
        return t.substring(i + 1).trim()
    }

    /** A spoken reply cut off while asking [question] ("Did this headache start …"): its unfinished start is dropped. */
    fun dropDanglingStart(reply: String, question: String): String {
        val frag = danglingFragment(reply)
        val f = norm(frag)
        if (f.split(' ').size < 2 || !norm(question).startsWith(f)) return reply
        return reply.trimEnd().removeSuffix(frag).trimEnd()
    }

    /**
     * True when a spoken reply already asks (or was cut off while asking) a question, so the app must not make the
     * voice ask [question] again: it ends with "?", contains the question, or stops mid-way through it — Live's
     * transcript can end before its audio does, and re-asking then made the person hear the question twice.
     */
    fun replyAsks(reply: String, question: String?): Boolean {
        if (endsWithQuestion(reply)) return true
        if (question.isNullOrBlank()) return false
        val q = norm(question)
        if (q.isNotEmpty() && q in norm(reply)) return true
        val words = norm(danglingFragment(reply)).split(' ').filter { it.isNotEmpty() }
        if (words.size < 2) return false
        if (q.startsWith(words.joinToString(" "))) return true
        val qWords = q.split(' ').toSet()
        return words.count { it in qWords } * 2 >= words.size
    }

    /** Returns (reply ending in exactly one question, the question used). */
    fun ensureQuestionTurn(reply: String, lang: String = "en", stage: String? = null, priorityQuestion: String? = null,
                           patientClosing: Boolean = false, askedTexts: List<String> = emptyList()): Pair<String, String?> {
        val text = reply.trim()
        if (patientClosing) return text to null
        if (!priorityQuestion.isNullOrBlank()) {
            val q = priorityQuestion.trim()
            if (q in text) return text to q
            return "${dropTrailingQuestions(dropDanglingStart(text, q))}\n\n$q".trim() to q
        }
        if (endsWithQuestion(text)) return text to null
        val q = nextStageQuestion(stage, lang, askedTexts + text)
        return "$text\n\n$q".trim() to q
    }
}

enum class InterruptionType { CORRECTION, ADDED_SYMPTOM, ACKNOWLEDGEMENT, THINKING_PAUSE, EMERGENCY, GENERAL_BARGE_IN }

object Interruptions {
    private val COMPLETION = listOf("i'm finished speaking", "i am finished speaking", "finished speaking", "done speaking",
        "that's all", "thats all", "আমি বলা শেষ করেছি", "বলা শেষ করেছি", "এইটুকুই", "ব্যস এইটুকু",
        "मेरी बात पूरी हो गई है", "बात पूरी हो गई", "बस इतना ही")
    private val WS = Regex("\\s+")

    fun isCompletionCommand(text: String): Boolean {
        val t = text.trim().lowercase()
        return t.isNotEmpty() && COMPLETION.any { it in t }
    }

    fun isAcknowledgement(text: String): Boolean {
        val cleaned = text.trim().lowercase().trim('.', ',', '!', '?', '।')
        if (cleaned.isEmpty()) return false
        if (cleaned in ConversationData.ACK_PHRASES) return true
        val words = cleaned.split(WS).filter { it.isNotEmpty() }
        return words.size <= 2 && words.all { it in ConversationData.ACK_PHRASES }
    }

    fun classify(text: String, aiIsAskingQuestion: Boolean = false, lang: String = "en"): InterruptionType {
        val t = text.trim()
        if (t.isEmpty()) return InterruptionType.GENERAL_BARGE_IN
        if (RedFlags.check(t, lang).triggered) return InterruptionType.EMERGENCY
        val low = t.lowercase()
        return when {
            ConversationData.CORRECTION_PHRASES.any { it in low } -> InterruptionType.CORRECTION
            ConversationData.THINKING_PHRASES.any { it in low } -> InterruptionType.THINKING_PAUSE
            !aiIsAskingQuestion && isAcknowledgement(t) -> InterruptionType.ACKNOWLEDGEMENT
            ConversationData.ADDED_SYMPTOM_PHRASES.any { it in low } -> InterruptionType.ADDED_SYMPTOM
            else -> InterruptionType.GENERAL_BARGE_IN
        }
    }
}
