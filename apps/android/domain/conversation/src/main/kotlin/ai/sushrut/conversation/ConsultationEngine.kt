package ai.sushrut.conversation

import ai.sushrut.clinical.ClinicalSafety
import ai.sushrut.clinical.Classification
import ai.sushrut.clinical.ConversationClassifier
import ai.sushrut.clinical.Differential
import ai.sushrut.clinical.PossibleCondition
import ai.sushrut.clinical.Extraction
import ai.sushrut.clinical.HistoryTurn
import ai.sushrut.clinical.InterviewEngine
import ai.sushrut.clinical.InterviewMemory
import ai.sushrut.clinical.Investigation
import ai.sushrut.clinical.Investigations
import ai.sushrut.clinical.PatientContext
import ai.sushrut.clinical.QuestionLoop
import ai.sushrut.clinical.ReplyFacts
import ai.sushrut.clinical.Routing
import ai.sushrut.clinical.RoutingSaid
import ai.sushrut.clinical.SpecialistRouter
import ai.sushrut.clinical.SubjectContext
import ai.sushrut.clinical.SymptomExtractor
import java.time.LocalDateTime

data class TurnInput(
    val text: String,
    val lang: String,
    val history: List<ChatTurn>,
    val state: EngineState,
    val profile: ProfileFacts = ProfileFacts(),
    val now: LocalDateTime = LocalDateTime.now(),
)

data class TurnOutput(
    val reply: String,
    val cards: TurnCards,
    val patientClassification: ClassificationDto,
    val assistantClassification: ClassificationDto,
    val state: EngineState,
    val suggestions: List<ProfileSuggestion>,
    val emergency: Boolean,
    /** For the AI route (Phase 4): the clinical facts the model must respect, computed on device. */
    val routing: Routing?,
    val investigations: List<Investigation>,
)

/**
 * The on-device consultation turn: safety first, then extraction across the whole consultation, specialist and
 * test routing, the interview's prioritised next question, conversation classification and the cards.
 * With no AI engine connected it also writes the reply from these facts (Phase 4 hands the facts to Gemini).
 */
object ConsultationEngine {

    /** Everything the device decides before any reply is written. */
    class Prepared internal constructor(
        val input: TurnInput,
        internal val text: String,
        internal val ext: Extraction,
        val safety: ai.sushrut.clinical.SafetyAssessment,
        internal val all: Extraction,
        val routing: Routing?,
        val tests: List<Investigation>,
        internal val history: List<HistoryTurn>,
        internal val patient: Classification,
        internal val closing: Boolean,
        internal val interview: ai.sushrut.clinical.InterviewResult?,
        internal val askedKeys: Set<String>,
        /** Only a greeting or "who are you" (no symptom): answered with who Sushrut AI is, no cards, no question. */
        val greetingTurn: Boolean = false,
    ) {
        /** The person is ending the conversation ("thank you", "ok bye"): a sign-off, no cards and no question. */
        val closerTurn: Boolean get() = closing && !emergency
        /** A greeting or a sign-off: the phone answers it itself and adds no cards. */
        val smallTalk: Boolean get() = !emergency && (closerTurn || greetingTurn)

        val emergency: Boolean get() = safety.escalateNow
        val hasComplaint: Boolean get() = all.symptoms.isNotEmpty()

        /** The doctor and tests for this turn were already told (and haven't materially changed). */
        val routingAlreadySaid: Boolean get() {
            val now = Differential.routingSaidFor(routing, tests) ?: return false
            val before = input.state.routingSaidDoctor?.let { RoutingSaid(it, input.state.routingSaidTests, input.state.routingSaidUrgency) }
            return before != null && !Differential.changed(before, now)
        }

        /** The person is asking about the doctor or tests themselves, so saying them again is the answer. */
        internal val asksAboutRouting: Boolean get() = patient.primaryCategory == "TESTS_INVESTIGATIONS" ||
            Regex("\\b(which|what|whom|who) (kind of )?(doctor|specialist)|\\btests?\\b|ডাক্তার|পরীক্ষা|डॉक्टर|जाँच|जांच", RegexOption.IGNORE_CASE).containsMatchIn(text)

        /** The AI is asked for everything except emergencies (instant fixed instructions) and plain greetings. */
        val wantsAi: Boolean get() = !emergency && !smallTalk && !(patient.primaryCategory == "CONVERSATION" && (closing || !hasComplaint))

        fun aiRequest(style: String = "direct"): AiRequest = AiRequest(
            text = text, lang = input.lang, history = input.history, profile = input.profile,
            facts = DeviceFacts(
                symptoms = all.symptoms.distinctBy { it.name }.map { EngineText.symptom(it.name, "en") + (it.duration?.let { d -> " ($d)" } ?: "") },
                doctor = routing?.recommendedTitle, timing = routing?.consultTiming,
                tests = tests.filter { it.priority != "Conditional" }.map { it.name },
                nextQuestion = interview?.question?.question ?: interview?.continuationQuestion,
                routingAlreadySaid = routingAlreadySaid,
            ),
            symptomatic = hasComplaint,
            style = style,
        )
    }

    fun turn(input: TurnInput): TurnOutput = compose(prepare(input), null)

    fun prepare(input: TurnInput): Prepared {
        val lang = input.lang
        val text = input.text.trim()
        // The rules read pain phrased naturally ("pain in my knee") as the phrase they know ("knee pain")
        val priorPatient = input.history.filter { it.role == "user" }.map { BodyPain.normalise(it.text) }
        val norm = BodyPain.normalise(text)
        val ext = SymptomExtractor.extract(norm, input.now)
        val age = input.profile.ageYears?.toDouble() ?: ext.ageYears
        val saf = ClinicalSafety.evaluate(text, lang, ageYears = age, extraction = ext)

        // Whole-consultation picture (symptoms reported in earlier turns still count)
        val signal = (priorPatient + norm).joinToString(". ")
        val all = SymptomExtractor.extract(signal, input.now)
        val symptomNames = all.symptoms.map { it.name }.distinct()
        val hasComplaint = symptomNames.isNotEmpty()

        val pctx = PatientContext(
            ageYears = age ?: all.ageYears,
            conditions = input.profile.conditions + all.history.map { it.normalizedName },
            medications = input.profile.medications + all.medications.mapNotNull { it.normalizedName },
            activeSymptomNames = symptomNames,
        )
        val routing = if (hasComplaint || saf.escalateNow) SpecialistRouter.route(signal, all, saf, pctx) else null
        val tests = if (routing != null) Investigations.recommendForTurn(signal, emergency = saf.escalateNow, maxItems = 5) else emptyList()

        val history = toHistory(input.history)
        val patient = ConversationClassifier.classifyPatientUtterance(
            text, ConversationClassifier.contextFromHistory(history), emergency = saf.escalateNow,
            safetySeverity = saf.severity, symptoms = ext.symptoms.map { it.name })

        // Next question: the interview's prioritised clinical gap; stage question otherwise
        val noNewSymptom = ext.symptoms.isEmpty() && !saf.escalateNow
        val closing = noNewSymptom && ((patient.primaryCategory == "CONVERSATION" && patient.consultationStage == "CONSULTATION_COMPLETED") ||
            Persona.isCloser(text))
        val greetingTurn = noNewSymptom && !closing && Persona.isGreeting(text)
        // A new complaint ("now my knee hurts" after a stomach ache) gets the next questions; the earlier ones stay in
        // the record, routing and summary, but asking about the belly again would ignore what the person just said.
        val earlier = if (priorPatient.isEmpty()) emptySet()
            else SymptomExtractor.extract(priorPatient.joinToString(". "), input.now).symptoms.map { it.name }.toSet()
        val newComplaint = earlier.isNotEmpty() && ext.symptoms.any { it.name !in earlier }
        val interviewMemory = if (newComplaint) memory(ext, emptyList(), input.profile) else memory(all, priorPatient, input.profile)
        val interview = if (!closing && !greetingTurn && (hasComplaint || saf.escalateNow)) InterviewEngine.nextQuestion(
            norm, ext, saf, interviewMemory, input.state.askedKeys, lang, isSymptomTurn = ext.symptoms.isNotEmpty())
        else null
        val askedKeys = input.state.askedKeys.toMutableSet()
        interview?.question?.let { askedKeys += it.key }
        interview?.continuationKey?.let { askedKeys += it }
        return Prepared(input, text, ext, saf, all, routing, tests, history, patient, closing, interview, askedKeys, greetingTurn)
    }

    /**
     * Writes the turn. [model] is the AI's answer (null: no AI engine, no consent, or it failed — then the device
     * writes the reply from its own facts and [aiNote] says why). The device always adds the doctor/tests
     * sentence when they change and ends with exactly one question.
     */
    fun compose(p: Prepared, model: ModelAnswer?, aiNote: String? = null, concise: Boolean = false): TurnOutput {
        val input = p.input
        val lang = input.lang
        val text = p.text
        val saf = p.safety
        val routing = p.routing
        val tests = p.tests
        val patient = p.patient
        val interview = p.interview

        // A general health question (nutrition, exercise …) with no complaint is answered as asked; tacking on
        // "what health problem…?" or "when did it start?" made the conversation feel irrelevant.
        val generalQuestion = !p.hasComplaint && !saf.escalateNow &&
            patient.primaryCategory in setOf("GENERAL_HEALTH_QUERY", "PATIENT_EDUCATION", "TREATMENT_MEDICATION")
        val reply: String
        var question: QuestionCard? = null
        var conditions: List<ConditionDto> = emptyList()
        var routingSaid = input.state.routingSaidDoctor?.let { RoutingSaid(it, input.state.routingSaidTests, input.state.routingSaidUrgency) }
        // Told once: a written reply that restates the unchanged doctor and tests loses those sentences (spoken Live
        // words are kept as they were said)
        val repeatSaid = p.routingAlreadySaid && !p.asksAboutRouting && model?.provider != "live"
        val guarded = model?.reply?.let { Prompts.guard(it).first }
            ?.let { if (repeatSaid) Prompts.dropRepeatedRouting(it, routing?.doctorTitle, tests.map { t -> t.name }) else it }
            ?.takeIf { it.isNotBlank() }
        // Concise chat: a long reply (the server route, or a model that ignored the length rule) keeps its first
        // sentences; the rest moves under "Tell me more"
        val (modelReply, overflow) = if (concise && guarded != null) Prompts.shorten(guarded) else guarded to null
        val small = p.smallTalk
        if (small) {
            // A greeting gets who Sushrut AI is; a "thank you" gets a sign-off. Live's own spoken words are kept.
            reply = modelReply?.takeIf { model?.provider == "live" }
                ?: if (p.closerTurn) Persona.closingReply(lang) else Persona.greetingReply(lang)
        } else if (saf.escalateNow) {
            reply = saf.messages.joinToString(" ").ifEmpty {
                ai.sushrut.clinical.RedFlags.check(text, lang, input.profile.ageYears?.toDouble()).messages.joinToString(" ")
            }
        } else {
            val parts = mutableListOf<String>()
            if (modelReply != null) {
                parts += modelReply
                // Working differential from the model's ranked possibilities, merged with earlier turns
                val previous = input.history.lastOrNull { it.role == "assistant" && it.cards?.conditions?.isNotEmpty() == true }
                    ?.cards?.conditions?.filter { it.status == "active" }
                    ?.map { PossibleCondition(it.name, it.nameEn, it.likelihood, null, it.supporting) } ?: emptyList()
                val current = model!!.conditions.map { PossibleCondition(it.name, it.nameEn, it.likelihood, null, it.supporting) }
                Differential.build(current, previous, patient.consultationStage)?.let { wd ->
                    conditions = wd.conditions.map {
                        ConditionDto(it.condition.name, it.condition.nameEn, it.condition.likelihood, it.trend, it.status, it.condition.supporting)
                    }
                    // Concise chat: the possibilities card shows the ranked list, so the reply doesn't repeat it
                    if (!concise) Differential.differentialLine(wd, lang, modelReply)?.let { line -> parts[0] = Differential.weaveIntoReply(modelReply, line) }
                }
            } else {
                val newLabels = p.ext.symptoms.map { EngineText.symptom(it.name, lang) + (it.duration?.let { d -> " ($d)" } ?: "") }
                when {
                    patient.primaryCategory == "CONVERSATION" && !p.hasComplaint -> parts += EngineText.greeting(lang)
                    patient.primaryCategory == "TESTS_INVESTIGATIONS" ->
                        parts += if (tests.isNotEmpty()) EngineText.testsIntro(tests.map { it.name }.take(4), lang) else EngineText.noTestsYet(lang)
                    generalQuestion -> parts += EngineText.generalNeedsAi(lang)
                    patient.primaryCategory in setOf("POSSIBLE_CONDITIONS", "TREATMENT_MEDICATION", "PATIENT_EDUCATION", "GENERAL_HEALTH_QUERY") ->
                        parts += EngineText.needsAi(lang)
                    newLabels.isNotEmpty() -> parts += EngineText.noted(newLabels, lang)
                }
            }
            if (p.closing) {
                if (modelReply == null) parts += EngineText.closing(lang)
                reply = parts.joinToString(" ")
            } else if (generalQuestion) {
                // The model may end with its own relevant question; the device adds none
                reply = parts.joinToString(" ").trim()
            } else if (modelReply != null && !Languages.hasEngineText(lang)) {
                // Tamil, Telugu …: the AI wrote the doctor, tests and question in that language; adding the phone's
                // English sentences would mix languages. The cards still carry the phone's decisions.
                reply = parts.joinToString(" ").trim()
                interview?.question?.let { q ->
                    question = QuestionCard(q.key, q.question, q.answerType, q.reason, EngineText.quickReplies(q.answerType, lang))
                }
            } else {
                var body = parts.joinToString(" ")
                val (line, said) = Differential.routingLine(routing, tests, lang, body, routingSaid)
                routingSaid = said ?: routingSaid
                // Concise chat with an AI reply: the doctor and tests cards carry the routing, so it isn't woven
                // into the words too (the device-written reply still says it, as it has nothing else to say)
                body = (if (concise && modelReply != null) body else Differential.weaveIntoReply(body, line)).trim()
                val priority = interview?.question?.question ?: interview?.continuationQuestion
                val (final, asked) = QuestionLoop.ensureQuestionTurn(body, lang, patient.consultationStage, priority,
                    askedTexts = input.history.filter { it.role == "assistant" }.map { it.text })
                reply = final
                val q = interview?.question
                // The question shown in the card: the interview's, the stage question added, or the model's own closing one
                val qText = asked ?: q?.question
                    ?: final.trimEnd().takeIf { QuestionLoop.endsWithQuestion(it) }?.split(Regex("(?<=[.!?।])\\s+"))?.lastOrNull()
                if (qText != null) {
                    val type = if (q != null && qText == q.question) q.answerType else InterviewEngine.answerType(qText, "")
                    question = QuestionCard(q?.key?.takeIf { qText == q.question }, qText, type, q?.reason?.takeIf { qText == q.question },
                        EngineText.quickReplies(type, lang))
                }
            }
        }

        val facts = ReplyFacts(
            kind = when {
                saf.escalateNow -> "emergency"
                p.closerTurn -> "thanks_bye"
                p.greetingTurn || patient.primaryCategory == "CONVERSATION" -> if (p.closing) "thanks_bye" else "greeting"
                p.ext.symptoms.isNotEmpty() -> "symptoms"
                else -> null
            },
            conditionNames = conditions.filter { it.status == "active" }.map { it.nameEn },
            redFlag = saf.escalateNow,
            followupDimension = interview?.question?.dimension,
            routingTier = routing?.qualificationTier, routingUrgency = routing?.urgency,
            routingHasTitle = routing != null, hasInvestigations = tests.isNotEmpty(),
        )
        val after = ConversationClassifier.contextFromHistory(p.history + HistoryTurn("user", text, patient))
        val assistant = ConversationClassifier.classifyAssistantReply(reply, patient, facts, after)
        val progress = ConversationClassifier.progress(p.history.map { it.classification } + patient + assistant)

        val cards = TurnCards(
            emergency = if (saf.escalateNow) EmergencyCard(saf.severity, saf.messages, saf.callNumbers.ifEmpty { listOf("108", "112") })
            else if (saf.severity == "mental_health") EmergencyCard("mental_health", saf.messages, saf.callNumbers.ifEmpty { listOf("14416") })
            else null,
            symptoms = if (small) emptyList() else p.all.symptoms.distinctBy { it.name }.map {
                SymptomChip(it.name, EngineText.symptom(it.name, lang), it.duration, it.severity.takeIf { s -> s != "unknown" })
            },
            question = question,
            conditions = conditions,
            doctor = if (small) null else routing?.let(::doctorCard),
            tests = if (small) emptyList() else tests.map { TestDto(it.name, it.priority, it.whyRelevant, it.interpretedBy, it.safetyNote) },
            carePlan = if (small) emptyList() else routing?.let { r -> listOf(r.consultTiming) + r.nextSteps } ?: emptyList(),
            selfCare = if (saf.escalateNow || small) emptyList() else model?.selfCare?.map { Prompts.guard(it).first }?.filter { it.isNotBlank() }?.take(6) ?: emptyList(),
            watchFor = if (saf.escalateNow || small) emptyList() else model?.watchFor?.take(5) ?: emptyList(),
            stagesVisited = progress.visited,
            activeStage = progress.active,
            answeredBy = if (modelReply != null) model!!.provider else "device",
            aiNote = aiNote,
            // Only http(s) links are kept; a source without a link is still listed by title
            more = if (modelReply != null) (model!!.more?.let { Prompts.guard(it).first }?.takeIf { it.isNotBlank() }
                ?.let { m -> overflow?.let { "$it\n\n$m" } ?: m } ?: overflow) else null,
            sources = if (modelReply != null) model!!.sources.map { s -> s.copy(url = s.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }) }.take(6) else emptyList(),
        )
        return TurnOutput(
            reply = reply, cards = cards,
            patientClassification = patient.toDto(lang), assistantClassification = assistant.toDto(lang),
            state = input.state.copy(askedKeys = p.askedKeys, routingSaidDoctor = routingSaid?.doctor,
                routingSaidTests = routingSaid?.tests ?: emptyList(), routingSaidUrgency = routingSaid?.urgency),
            suggestions = suggestions(p.ext, text, input.profile, input.history.lastOrNull { it.role == "assistant" }?.cards?.question),
            emergency = saf.escalateNow, routing = routing, investigations = tests,
        )
    }

    /**
     * The cards the device has decided before any reply is written (red flags, what you told us, the doctor, tests and
     * plan). Shown at once while the AI writes, so cards arrive progressively instead of all at the end.
     */
    fun early(p: Prepared, previous: TurnCards? = null): TurnCards {
        val saf = p.safety
        val lang = p.input.lang
        if (p.smallTalk) return TurnCards(stagesVisited = previous?.stagesVisited.orEmpty(), activeStage = previous?.activeStage)
        return TurnCards(
            emergency = if (saf.escalateNow) EmergencyCard(saf.severity, saf.messages, saf.callNumbers.ifEmpty { listOf("108", "112") })
            else if (saf.severity == "mental_health") EmergencyCard("mental_health", saf.messages, saf.callNumbers.ifEmpty { listOf("14416") })
            else null,
            symptoms = p.all.symptoms.distinctBy { it.name }.map {
                SymptomChip(it.name, EngineText.symptom(it.name, lang), it.duration, it.severity.takeIf { s -> s != "unknown" })
            },
            doctor = p.routing?.let(::doctorCard),
            tests = p.tests.map { TestDto(it.name, it.priority, it.whyRelevant, it.interpretedBy, it.safetyNote) },
            carePlan = p.routing?.let { r -> listOf(r.consultTiming) + r.nextSteps } ?: emptyList(),
            stagesVisited = previous?.stagesVisited.orEmpty(), activeStage = previous?.activeStage,
        )
    }

    fun summarize(history: List<ChatTurn>, lang: String): ConsultationSummary {
        val symptoms = history.mapNotNull { it.cards }.flatMap { it.symptoms }.distinctBy { it.name }
        val doctor = history.mapNotNull { it.cards?.doctor }.lastOrNull()
        val tests = history.mapNotNull { it.cards }.lastOrNull { it.tests.isNotEmpty() }?.tests?.map { it.name } ?: emptyList()
        val emergency = history.any { it.cards?.emergency?.kind == "emergency" }
        val answered = history.count { it.role == "assistant" && it.cards?.question != null }
        return ConsultationSummary(symptoms, doctor?.title, doctor?.qualification, doctor?.timing, tests, emergency, answered,
            EngineText.summary(symptoms.map { it.label + (it.detail?.let { d -> " ($d)" } ?: "") }, doctor?.title, doctor?.timing, tests, emergency, lang)
        )
    }

    private fun memory(all: Extraction, prior: List<String>, p: ProfileFacts) = InterviewMemory(
        answeredTexts = prior,
        activeSymptomNames = all.symptoms.map { it.name },
        activeSymptomTriggers = all.symptoms.flatMap { it.triggers },
        activeSymptomsHaveDuration = all.symptoms.any { it.duration != null },
        activeSymptomsHaveSeverity = all.symptoms.any { it.severity != "unknown" || it.functionalImpact != null },
        knownMedications = p.medications, knownConditions = p.conditions,
        profileAge = p.ageYears != null, profileSex = p.sex != null, profileName = p.name != null, profileSmoking = p.smoking != null,
    )

    private fun toHistory(turns: List<ChatTurn>) = turns.map { t ->
        HistoryTurn(t.role, t.text, t.classification?.let { c ->
            Classification(if (t.role == "user") "patient" else "assistant", c.primaryCategory, c.secondaryCategories, c.stage,
                c.responseType, relatedSymptoms = c.relatedSymptoms, safetyLevel = c.safetyLevel, questionDimension = c.questionDimension)
        }, hasPossibleConditions = t.cards?.conditions?.isNotEmpty() == true)
    }

    private fun Classification.toDto(lang: String) = ClassificationDto(primaryCategory, secondaryCategories, consultationStage,
        responseType, safetyLevel, relatedSymptoms, questionDimension, primaryLabel(lang), stageLabel(lang))

    private fun doctorCard(r: Routing) = DoctorCard(
        title = r.recommendedTitle, doctorTitle = r.doctorTitle, department = r.department, qualification = r.recommendedQualification,
        tier = r.qualificationTier, tierLabel = r.tierLabel, urgency = r.urgency, timing = r.consultTiming, confidence = r.confidence,
        why = r.whyAppropriate, alternative = r.alternative?.let { "${it.doctorTitle} — ${it.whenText}" },
        carry = r.carryToVisit, warningSigns = r.emergencyWarningSigns, glossary = r.qualificationGlossary,
    )

    /** Facts worth offering for the profile (the user confirms each one in Profile). */
    private fun suggestions(ext: Extraction, text: String, p: ProfileFacts, lastQuestion: QuestionCard?): List<ProfileSuggestion> {
        val out = mutableListOf<ProfileSuggestion>()
        val forSomeoneElse = SubjectContext.detect(text).isThirdParty
        if (forSomeoneElse) return out
        val age = ext.ageYears?.toInt() ?: if (lastQuestion?.key == "profile_gap_age") SubjectContext.parseAge(text) else null
        if (age != null && p.ageYears == null) out += ProfileSuggestion("age", age.toString())
        if (lastQuestion?.key == "profile_gap_gender" && p.sex == null) SubjectContext.parseGender(text)?.let { out += ProfileSuggestion("sex", it) }
        ext.history.map { it.normalizedName }.filter { c -> p.conditions.none { it.equals(c, true) } }.forEach { out += ProfileSuggestion("condition", it) }
        ext.medications.mapNotNull { it.normalizedName }.filter { m -> p.medications.none { it.equals(m, true) } }.forEach { out += ProfileSuggestion("medication", it) }
        ext.allergies.filter { a -> p.allergies.none { it.equals(a, true) } }.forEach { out += ProfileSuggestion("allergy", it) }
        return out.distinct()
    }
}
