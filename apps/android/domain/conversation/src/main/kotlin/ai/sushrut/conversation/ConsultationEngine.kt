package ai.sushrut.conversation

import ai.sushrut.clinical.ClinicalSafety
import ai.sushrut.clinical.QuestionTopics
import ai.sushrut.clinical.Classification
import ai.sushrut.clinical.ConversationClassifier
import ai.sushrut.clinical.DiagnosticClassification
import ai.sushrut.clinical.DiagnosticClassifier
import ai.sushrut.clinical.Differential
import ai.sushrut.clinical.DiagnoseDepth
import ai.sushrut.clinical.DifferentialConvergence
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
    /** The person's chosen question budget (Settings → Diagnose); null keeps the complexity-adaptive window. */
    val depth: DiagnoseDepth? = null,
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
        val phaseForTurn: ConsultationPhase = ConsultationPhase.IDLE,
        val diagnostic: DiagnosticClassification? = null,
        val questionsAskedBefore: Int = 0,
        internal val memoryForConvergence: InterviewMemory = InterviewMemory(),
        /** An opening turn (no symptom named yet), answered by the device with topics to tap. */
        val opening: Opening.Step? = null,
        internal val openingAskedNext: Int = 0,
        internal val openingTopicNext: String? = null,
        internal val thirdParty: Boolean = false,
        /** Warning signs the person confirmed in answers to warning-sign questions, this consultation (topics). */
        val warnings: List<String> = emptyList(),
        /** The ones confirmed in this very turn: the reply says so first. */
        val newWarnings: List<String> = emptyList(),
    ) {
        /** The opening step's acknowledgement and question, in the conversation's language. */
        internal val openingWords: Pair<String, String?>? get() = opening?.let { Opening.reply(it, input.lang, thirdParty) }

        /** The person is ending the conversation ("thank you", "ok bye"): a sign-off, no cards and no question. */
        val closerTurn: Boolean get() = closing && !emergency
        /** A greeting or a sign-off: the phone answers it itself and adds no cards. */
        val smallTalk: Boolean get() = closerTurn || greetingTurn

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

        /** The AI is asked for everything except plain greetings/closings (emergencies still show SOS card without blocking AI). */
        val wantsAi: Boolean get() = !smallTalk && !(patient.primaryCategory == "CONVERSATION" && (closing || !hasComplaint)) &&
            // Opening turns are the device's own words, except in languages it has no words for
            (opening == null || !Languages.hasEngineText(input.lang))

        fun aiRequest(style: String = "direct"): AiRequest {
            val window = DifferentialConvergence.complexityWindow(all, memoryForConvergence, safety.escalateNow, input.depth)
            val willHitMax = phaseForTurn == ConsultationPhase.QUESTIONING &&
                (questionsAskedBefore + 1) >= window.maxQuestions
            return AiRequest(
                text = text, lang = input.lang, history = input.history, profile = input.profile,
                facts = DeviceFacts(
                    symptoms = all.symptoms.distinctBy { it.name }.map { EngineText.symptom(it.name, "en") + (it.duration?.let { d -> " ($d)" } ?: "") },
                    doctor = routing?.recommendedTitle, timing = routing?.consultTiming,
                    tests = tests.filter { it.priority != "Conditional" }.map { it.name },
                    nextQuestion = if (opening != null) openingWords?.second
                        else if (phaseForTurn == ConsultationPhase.QUESTIONING && !willHitMax) interview?.question?.question else null,
                    routingAlreadySaid = routingAlreadySaid,
                    warning = newWarnings.takeIf { it.isNotEmpty() && !safety.escalateNow }?.let { QuestionTopics.warningLine(it, "en") },
                    phase = phaseForTurn,
                    questionsAsked = questionsAskedBefore,
                    minQuestions = window.minQuestions,
                    maxQuestions = window.maxQuestions,
                    allowDiagnosisAndCards = willHitMax,
                    allowFollowUpQuestion = if (opening != null) openingWords?.second != null
                        else phaseForTurn == ConsultationPhase.QUESTIONING && !willHitMax,
                ),
                symptomatic = hasComplaint || phaseForTurn == ConsultationPhase.QUESTIONING || openingWords?.second != null,
                style = style,
            )
        }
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

        // Remove negated clauses ("no back pain", "don't have joint pain") so SpecialistRouter doesn't misroute
        val routingSignal = stripNegatedClauses(signal)
        val pctx = PatientContext(
            ageYears = age ?: all.ageYears,
            conditions = input.profile.conditions + all.history.map { it.normalizedName },
            medications = input.profile.medications + all.medications.mapNotNull { it.normalizedName },
            activeSymptomNames = symptomNames,
        )
        val routed = if (hasComplaint || saf.escalateNow) SpecialistRouter.route(routingSignal, all, saf, pctx) else null
        val routedTests = if (routed != null) Investigations.recommendForTurn(routingSignal, emergency = saf.escalateNow, maxItems = 5) else emptyList()
        val fever = feverCare(routed, routedTests, all, saf)
        val (answered, answeredNow) = confirmedWarnings(input.history, text)
        // A temperature of 102 °F (38.9 °C) or more, reported now, is a warning sign too, whatever was asked
        val hot = ext.vitals.firstOrNull { it.type == "temp" }?.value?.let { it >= 38.9 } == true
        val wasHot = priorPatient.any { t -> SymptomExtractor.extract(t, input.now).vitals.any { it.type == "temp" && it.value >= 38.9 } }
        val warnings = answered + listOfNotNull("high fever".takeIf { hot || wasHot && "high fever" !in answered })
        val newWarnings = answeredNow + listOfNotNull("high fever".takeIf { hot && !wasHot })
        val routing = warnCare(fever?.first ?: routed, warnings, saf)
        val tests = fever?.second ?: routedTests

        val history = toHistory(input.history)
        val patient = ConversationClassifier.classifyPatientUtterance(
            text, ConversationClassifier.contextFromHistory(history), emergency = saf.escalateNow,
            safetySeverity = saf.severity, symptoms = ext.symptoms.map { it.name })

        // Next question: the interview's prioritised clinical gap; stage question otherwise
        val noNewSymptom = ext.symptoms.isEmpty() && !saf.escalateNow
        val lowTrim = text.lowercase().trim()
        val isNoThanks = lowTrim == "no" || lowTrim.startsWith("no,") || lowTrim.startsWith("no ") ||
            lowTrim.startsWith("nah") || lowTrim.startsWith("না") || lowTrim.startsWith("नहीं")
        val closing = noNewSymptom && !isNoThanks &&
            ((patient.primaryCategory == "CONVERSATION" && patient.consultationStage == "CONSULTATION_COMPLETED") ||
                Persona.isCloser(text))
        val greetingTurn = noNewSymptom && !closing && input.state.phase != ConsultationPhase.QUESTIONING && Persona.isGreeting(text)

        val earlier = if (priorPatient.isEmpty()) emptySet()
            else SymptomExtractor.extract(priorPatient.joinToString(". "), input.now).symptoms.map { it.name }.toSet()
        val afterConclusion = input.state.phase == ConsultationPhase.CONCLUDED ||
            input.state.phase == ConsultationPhase.POST_CONCLUSION
        val diagnostic = DiagnosticClassifier.classify(
            text = text,
            patient = patient,
            extraction = ext,
            knownSymptoms = earlier.toList(),
            currentlyQuestioning = input.state.phase == ConsultationPhase.QUESTIONING,
            afterConclusion = afterConclusion,
            isSmallTalk = closing || greetingTurn,
        )
        val retriggered = afterConclusion && diagnostic.triggersQuestioning
        // Opening: the person hasn't named a symptom yet ("I'm not feeling well"). Ask what troubles them most, with
        // topics to tap, before any clinical question; these turns stay out of the question budget.
        val concreteEver = all.symptoms.any { it.name != "malaise" }
        val openingAsked = input.state.openingAsked
        val openable = input.state.phase == ConsultationPhase.IDLE && !saf.escalateNow && !closing && !greetingTurn && !concreteEver
        var chosenTopic: String? = null
        val openingStep: Opening.Step? = when {
            !openable -> null
            openingAsked >= 1 && Opening.isPainChip(text) -> Opening.Step.PAIN_WHERE
            openingAsked >= 1 && Opening.isOtherChip(text) -> Opening.Step.DESCRIBE
            openingAsked >= 1 && Opening.isNothing(text) -> if (openingAsked == 1) Opening.Step.RETRY else Opening.Step.REST
            openingAsked >= 1 -> {
                chosenTopic = when {
                    Opening.isSleepMood(text) -> Opening.TOPIC_SLEEP_MOOD
                    Opening.isStillVague(text) -> Opening.TOPIC_SWEEP
                    else -> Opening.TOPIC_DESCRIBED
                }
                null
            }
            Opening.isVague(text) -> Opening.Step.TOPIC
            // "No" with nothing on record (after a greeting): no made-up "when did this start?"
            Opening.isNothing(text) && input.history.any { it.role == "assistant" } -> Opening.Step.REST
            else -> null
        }
        // They answered the opening question: the interview starts now, whatever they said
        val handOver = openingStep == null && openingAsked >= 1 && input.state.phase == ConsultationPhase.IDLE &&
            !saf.escalateNow && !closing && !greetingTurn
        val openingAskedNext = when (openingStep) {
            Opening.Step.TOPIC -> 1
            Opening.Step.RETRY, Opening.Step.PAIN_WHERE, Opening.Step.DESCRIBE -> openingAsked + 1
            Opening.Step.REST -> 0
            null -> if (handOver) 0 else openingAsked
        }
        val openingTopicNext = chosenTopic ?: input.state.openingTopic

        val phaseForTurn = when {
            openingStep != null -> ConsultationPhase.IDLE
            handOver -> ConsultationPhase.QUESTIONING
            input.state.phase == ConsultationPhase.QUESTIONING -> ConsultationPhase.QUESTIONING
            diagnostic.triggersQuestioning -> ConsultationPhase.QUESTIONING
            afterConclusion -> ConsultationPhase.POST_CONCLUSION
            else -> ConsultationPhase.IDLE
        }
        val questionsAskedBefore = if (retriggered) 0 else input.state.questionsAsked
        val priorAskedKeys = if (retriggered) {
            input.state.askedKeys.filter { it.startsWith("profile_gap_") || it.startsWith("subject_gap_") }.toSet()
        } else input.state.askedKeys

        // A new complaint ("now my knee hurts" after a stomach ache) gets the next questions; the earlier ones stay in
        // the record, routing and summary, but asking about the belly again would ignore what the person just said.
        val newComplaint = earlier.isNotEmpty() && ext.symptoms.any { it.name !in earlier }
        val askedTexts = input.history.filter { it.role == "assistant" }.mapNotNull { it.cards?.question?.text }
        val interviewMemory = (if (newComplaint) memory(ext, emptyList(), input.profile) else memory(all, priorPatient, input.profile))
            .copy(askedTexts = askedTexts)
        val shouldAskInterview = phaseForTurn == ConsultationPhase.QUESTIONING && !closing && !greetingTurn
        val excludedInterviewKeys = setOf("clarify_unidentified_med", "profile_gap_name")
        val rawInterview = if (shouldAskInterview) InterviewEngine.nextQuestion(
            norm, ext, saf, interviewMemory, priorAskedKeys + excludedInterviewKeys, lang,
            isSymptomTurn = ext.symptoms.isNotEmpty() || handOver,
            allowEmergencyInterrupt = false,
            budget = input.depth?.questions,
            openingTopic = openingTopicNext,
        )
        else null
        val askedKeys = priorAskedKeys.toMutableSet()
        // Combine age and gender into a single question when both are unknown
        val interview = if (rawInterview?.question?.key in setOf("profile_gap_age", "profile_gap_gender") &&
            input.profile.ageYears == null && input.profile.sex == null &&
            "profile_gap_age" !in priorAskedKeys && "profile_gap_gender" !in priorAskedKeys
        ) {
            askedKeys += "profile_gap_age"
            askedKeys += "profile_gap_gender"
            val combinedText = when (lang) {
                "bn" -> "সঠিক পরামর্শের জন্য আপনার বয়স ও লিঙ্গ (পুরুষ/মহিলা) জানাবেন?"
                "hi" -> "सही सलाह देने के लिए, आपकी उम्र और जेंडर (पुरुष/महिला) क्या है?"
                else -> "To tailor this accurately, what is your age and gender?"
            }
            rawInterview!!.copy(
                question = rawInterview.question!!.copy(
                    key = "profile_gap_age_gender",
                    question = combinedText,
                    answerType = "free_text",
                )
            )
        } else {
            rawInterview?.question?.let { askedKeys += it.key }
            rawInterview?.continuationKey?.let { askedKeys += it }
            rawInterview
        }
        return Prepared(
            input = input, text = text, ext = ext, safety = saf, all = all, routing = routing, tests = tests,
            history = history, patient = patient, closing = closing, interview = interview, askedKeys = askedKeys,
            greetingTurn = greetingTurn, phaseForTurn = phaseForTurn, diagnostic = diagnostic,
            questionsAskedBefore = questionsAskedBefore, memoryForConvergence = interviewMemory,
            opening = openingStep, openingAskedNext = openingAskedNext, openingTopicNext = openingTopicNext,
            thirdParty = SubjectContext.detect(signal).isThirdParty,
            warnings = warnings, newWarnings = newWarnings,
        )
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
        var routing = p.routing
        var tests = p.tests
        val patient = p.patient
        val interview = p.interview

        val small = p.smallTalk
        val isQuestioning = p.phaseForTurn == ConsultationPhase.QUESTIONING && !small
        val isPostConclusion = p.phaseForTurn == ConsultationPhase.POST_CONCLUSION && !small

        // A general health question (nutrition, exercise …) with no complaint is answered as asked; never hijack QUESTIONING.
        val generalQuestion = !isQuestioning && !p.hasComplaint && !saf.escalateNow &&
            patient.primaryCategory in setOf("GENERAL_HEALTH_QUERY", "PATIENT_EDUCATION", "TREATMENT_MEDICATION")
        val composed: String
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

        val previousHidden = input.state.lastConditions
            .filter { it.status == "active" }
            .map { PossibleCondition(it.name, it.nameEn, it.likelihood, null, it.supporting) }
        val currentHidden = model?.conditions
            ?.map { PossibleCondition(it.name, it.nameEn, it.likelihood, null, it.supporting) }
            ?: emptyList()
        val userTexts = (input.history.filter { it.role == "user" }.map { it.text } + text)

        val convergence = if (isQuestioning) {
            DifferentialConvergence.evaluate(
                questionsAsked = p.questionsAskedBefore + 1,
                all = p.all,
                memory = p.memoryForConvergence,
                askedKeys = p.askedKeys,
                profileAge = input.profile.ageYears != null,
                profileSex = input.profile.sex != null,
                userTexts = userTexts,
                hiddenConditions = currentHidden.ifEmpty { previousHidden },
                lastTopCondition = input.state.lastTopCondition,
                lastStreak = input.state.topConditionStreak,
                modelReadyToConclude = model?.readyToConclude ?: false,
                patientDeclined = interview?.outcome == "PATIENT_DECLINED",
                emergency = saf.escalateNow,
                depth = input.depth,
            )
        } else null

        val liveConcluded = model?.provider == "live" && model.readyToConclude &&
            (p.questionsAskedBefore + 1) >= (convergence?.window?.minQuestions ?: DifferentialConvergence.MIN_QUESTIONS)
        val isConcludingTurn = isQuestioning && (convergence?.shouldConclude == true || liveConcluded)
        val showActionCards = isConcludingTurn
        val nextPhase = when {
            isConcludingTurn -> ConsultationPhase.CONCLUDED
            isQuestioning -> ConsultationPhase.QUESTIONING
            isPostConclusion -> ConsultationPhase.POST_CONCLUSION
            else -> ConsultationPhase.IDLE
        }

        // Track hidden differential across QUESTIONING turns without exposing it to TurnCards until conclusion
        var hiddenConditionsDto: List<ConditionDto> = input.state.lastConditions
        val wd = if (modelReply != null && (isQuestioning || isConcludingTurn)) {
            Differential.build(currentHidden, previousHidden, patient.consultationStage)?.also { built ->
                hiddenConditionsDto = built.conditions.map {
                    ConditionDto(it.condition.name, it.condition.nameEn, it.condition.likelihood, it.trend, it.status, it.condition.supporting)
                }
            }
        } else null

        val openingWords = p.openingWords
        if (openingWords != null) {
            val (ack, q) = openingWords
            if (modelReply != null && !Languages.hasEngineText(lang)) {
                // Tamil, Telugu …: the AI asked in that language; no English card under it
                composed = modelReply
            } else {
                composed = listOfNotNull(ack, q).joinToString(" ")
                question = q?.let { QuestionCard("opening_" + p.opening!!.name.lowercase(), it, "topic", null, Opening.chips(p.opening, lang)) }
            }
        } else if (small) {
            // A greeting gets who Sushrut AI is; a "thank you" gets a sign-off. Live's own spoken words are kept.
            composed = modelReply?.takeIf { model?.provider == "live" }
                ?: if (p.closerTurn) Persona.closingReply(lang) else Persona.greetingReply(lang)
        } else {
            val parts = mutableListOf<String>()
            if (modelReply != null) {
                var cleanModelReply = modelReply
                // During questioning, ensure no premature doctor/test mentions leak into the reply
                if (isQuestioning && !isConcludingTurn) {
                    cleanModelReply = Prompts.dropRepeatedRouting(cleanModelReply, routing?.doctorTitle, tests.map { it.name })
                }
                parts += cleanModelReply
                if (showActionCards && wd != null) {
                    conditions = hiddenConditionsDto
                    // Concise chat: the possibilities card shows the ranked list, so the reply doesn't repeat it
                    if (!concise) Differential.differentialLine(wd, lang, cleanModelReply)?.let { line ->
                        parts[0] = Differential.weaveIntoReply(cleanModelReply, line)
                    }
                }
            } else {
                val newLabels = p.ext.symptoms.map { EngineText.symptom(it.name, lang) + (it.duration?.let { d -> " ($d)" } ?: "") }
                when {
                    patient.primaryCategory == "CONVERSATION" && !p.hasComplaint -> parts += EngineText.greeting(lang)
                    isConcludingTurn && patient.primaryCategory == "TESTS_INVESTIGATIONS" ->
                        parts += if (tests.isNotEmpty()) EngineText.testsIntro(tests.map { it.name }.take(4), lang) else EngineText.noTestsYet(lang)
                    generalQuestion || isPostConclusion -> parts += EngineText.generalNeedsAi(lang)
                    patient.primaryCategory in setOf("POSSIBLE_CONDITIONS", "TREATMENT_MEDICATION", "PATIENT_EDUCATION", "GENERAL_HEALTH_QUERY") ->
                        parts += EngineText.needsAi(lang)
                    newLabels.isNotEmpty() -> parts += EngineText.noted(newLabels, lang)
                }
            }
            if (p.closing) {
                if (modelReply == null) parts += EngineText.closing(lang)
                composed = parts.joinToString(" ")
            } else if (isConcludingTurn || isPostConclusion || generalQuestion) {
                // Conclusion and post-conclusion turns: deliver answer without asking follow-up questions
                var body = if (isConcludingTurn && guarded != null) guarded else parts.joinToString(" ").trim()
                if (isConcludingTurn && conditions.isEmpty() && hiddenConditionsDto.isNotEmpty()) {
                    conditions = hiddenConditionsDto
                }
                if (isConcludingTurn) {
                    // The doctor the reply itself names wins: the card must match what the person read or heard
                    val named = model?.reply?.let(SpokenSpecialist::find)?.takeIf { it != "General Medicine" }
                    val refined = refineRoutingForConclusion(routing, tests, conditions, named ?: model?.specialist, p.all, saf, input.profile)
                    routing = refined.first
                    tests = refined.second
                    // Unless the voice already named a specialist: the card must match what the person heard
                    if (named == null) feverCare(routing, tests, p.all, saf)?.let { (r, t) -> routing = r; tests = t }
                    routing = warnCare(routing, p.warnings, saf)
                }
                if (isConcludingTurn && (!concise || modelReply == null ||
                        (routing != null && !routing.doctorTitle.equals("General Physician", true) &&
                            !body.contains(routing.doctorTitle, ignoreCase = true)))) {
                    val (line, said) = Differential.routingLine(routing, tests, lang, body, routingSaid)
                    routingSaid = said ?: routingSaid
                    body = Differential.weaveIntoReply(body, line).trim()
                }
                // The conclusion told the doctor and tests (in the reply or its cards): later turns must not repeat them
                if (isConcludingTurn && routing != null && routingSaid?.doctor != routing.doctorTitle)
                    routingSaid = RoutingSaid(routing.doctorTitle, tests.map { it.name }, routing.urgency)
                composed = if (isConcludingTurn || isPostConclusion) QuestionLoop.dropTrailingQuestions(body) else body
            } else if (modelReply != null && !Languages.hasEngineText(lang)) {
                // Tamil, Telugu …: the AI wrote the question in that language; adding English would mix languages.
                composed = parts.joinToString(" ").trim()
                interview?.question?.let { q ->
                    question = QuestionCard(q.key, q.question, q.answerType, q.reason, EngineText.quickReplies(q.answerType, lang))
                }
            } else {
                val body = parts.joinToString(" ").trim()
                val priority = interview?.question?.question
                val (final, asked) = QuestionLoop.ensureQuestionTurn(body, lang, patient.consultationStage, priority,
                    askedTexts = input.history.filter { it.role == "assistant" }.map { it.text })
                composed = final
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

        // Shown words: no fillers, a follow-up turn kept to two sentences; advice and conclusions keep their length
        val tidied = if (small || p.openingWords != null) composed
            else Persona.tidy(composed, questioning = question != null && !isConcludingTurn && !isPostConclusion, doctor = routing?.doctorTitle)
        // A warning sign confirmed in this answer is said first, plainly, unless the reply already says to go today
        val reply = if (p.newWarnings.isNotEmpty() && !saf.escalateNow && !small && Languages.hasEngineText(lang) &&
                !TODAY.containsMatchIn(tidied)) {
            val line = QuestionTopics.warningLine(p.newWarnings, lang)
            // While questioning the warning replaces the opener: the turn stays two sentences, ending in the question
            if (question != null && !isConcludingTurn) "$line ${tidied.split(Regex("(?<=[.!?।])\\s+")).last()}"
            else "$line $tidied".trim()
        } else tidied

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
            // The conclusion asks nothing: it is not labelled as a clarifying question
            followupDimension = interview?.question?.dimension?.takeIf { question != null && !isConcludingTurn },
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
            symptoms = if (!showActionCards || small) emptyList() else p.all.symptoms.distinctBy { it.name }.map {
                SymptomChip(it.name, EngineText.symptom(it.name, lang), it.duration, it.severity.takeIf { s -> s != "unknown" })
            },
            question = question,
            conditions = if (!showActionCards || small) emptyList() else conditions,
            doctor = if (!showActionCards || small) null else routing?.let(::doctorCard),
            tests = if (!showActionCards || small) emptyList() else tests.map { TestDto(it.name, it.priority, it.whyRelevant, it.interpretedBy, it.safetyNote) },
            carePlan = if (!showActionCards || small) emptyList() else routing?.let { r -> listOf(r.consultTiming) + r.nextSteps } ?: emptyList(),
            selfCare = if (!showActionCards || small) emptyList() else model?.selfCare?.map { Prompts.guard(it).first }?.filter { it.isNotBlank() }?.take(6) ?: emptyList(),
            watchFor = if (!showActionCards || small) emptyList() else model?.watchFor?.take(5) ?: emptyList(),
            prohibitedFood = if (!showActionCards || small) emptyList() else model?.prohibitedFood?.map { Prompts.guard(it).first }?.filter { it.isNotBlank() }?.take(8) ?: emptyList(),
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
            state = input.state.copy(
                // A question chosen but not shown (the conclusion came instead) stays unasked
                askedKeys = if (question == null) p.askedKeys - setOfNotNull(interview?.question?.key) else p.askedKeys,
                routingSaidDoctor = routingSaid?.doctor,
                routingSaidTests = routingSaid?.tests ?: emptyList(),
                routingSaidUrgency = routingSaid?.urgency,
                lastConditions = if (isConcludingTurn) emptyList() else hiddenConditionsDto,
                phase = nextPhase,
                questionsAsked = if (isQuestioning) (p.questionsAskedBefore + 1) else 0,
                lastTopCondition = if (isConcludingTurn) null else convergence?.nextTopCondition ?: input.state.lastTopCondition,
                topConditionStreak = if (isConcludingTurn) 0 else convergence?.streak ?: input.state.topConditionStreak,
                openingAsked = p.openingAskedNext,
                openingTopic = if (isConcludingTurn) null else p.openingTopicNext,
            ),
            suggestions = suggestions(p.ext, text, input.profile, input.history.lastOrNull { it.role == "assistant" }?.cards?.question),
            emergency = saf.escalateNow, routing = routing, investigations = tests,
        )
    }

    /**
     * The cards the device has decided before any reply is written. During the questioning phase and post-conclusion,
     * only the emergency warning card (if flagged) is shown early; all diagnostic action cards wait for conclusion.
     */
    fun early(p: Prepared, previous: TurnCards? = null): TurnCards {
        val saf = p.safety
        val emergencyCard = if (saf.escalateNow) EmergencyCard(saf.severity, saf.messages, saf.callNumbers.ifEmpty { listOf("108", "112") })
            else if (saf.severity == "mental_health") EmergencyCard("mental_health", saf.messages, saf.callNumbers.ifEmpty { listOf("14416") })
            else null
        return TurnCards(
            emergency = emergencyCard,
            stagesVisited = previous?.stagesVisited.orEmpty(),
            activeStage = previous?.activeStage,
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
        ageYears = p.ageYears, sex = p.sex,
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
        val age = ext.ageYears?.toInt() ?: if (lastQuestion?.key in setOf("profile_gap_age", "profile_gap_age_gender")) SubjectContext.parseAge(text) else null
        if (age != null && p.ageYears == null) out += ProfileSuggestion("age", age.toString())
        if (lastQuestion?.key in setOf("profile_gap_gender", "profile_gap_age_gender") && p.sex == null) SubjectContext.parseGender(text)?.let { out += ProfileSuggestion("sex", it) }
        ext.history.map { it.normalizedName }.filter { c -> p.conditions.none { it.equals(c, true) } }.forEach { out += ProfileSuggestion("condition", it) }
        ext.medications.mapNotNull { it.normalizedName }.filter { m -> p.medications.none { it.equals(m, true) } }.forEach { out += ProfileSuggestion("medication", it) }
        ext.allergies.filter { a -> p.allergies.none { it.equals(a, true) } }.forEach { out += ProfileSuggestion("allergy", it) }
        return out.distinct()
    }

    private val NEGATION_CLAUSE_RX = Regex(
        "(?i)\\b(?:no|not|without|never|none|neither|nor|don't have|do not have|didn't have|did not have|haven't had|hasn't had|denies|denied)\\s+[^.;,!?\n]{1,60}"
    )
    private val FAMILY_HISTORY_CLAUSE_RX = Regex(
        "(?i)\\b(?:family history of|my (?:father|mother|dad|mom|brother|sister|grandfather|grandmother|uncle|aunt)\\s+(?:has|had|died of|suffers from))\\s+[^.;,!?\n]{1,60}"
    )

    private fun stripNegatedClauses(signal: String): String =
        FAMILY_HISTORY_CLAUSE_RX.replace(NEGATION_CLAUSE_RX.replace(signal, " "), " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()

    private fun refineRoutingForConclusion(
        current: Routing?,
        currentTests: List<Investigation>,
        conditions: List<ConditionDto>,
        modelSpecialist: String?,
        all: Extraction,
        safety: ai.sushrut.clinical.SafetyAssessment,
        profile: ProfileFacts,
    ): Pair<Routing?, List<Investigation>> {
        val condCorpus = conditions.filter { it.status == "active" }
            .joinToString(" ") { "${it.nameEn} ${it.name} ${it.supporting.joinToString(" ")}" }
            .ifBlank { conditions.joinToString(" ") { "${it.nameEn} ${it.name}" } }
            .lowercase()

        // 1. Resolve model-provided specialist across ALL 27 specialties via RoutingData.LEGACY_SPECIALIST / SPECIALISTS
        val specNorm = modelSpecialist?.trim()?.lowercase().orEmpty()
        val modelSpecialtyKey = if (specNorm.isNotEmpty()) {
            ai.sushrut.clinical.data.RoutingData.LEGACY_SPECIALIST.keys.firstOrNull { it.equals(specNorm, true) }
                ?: ai.sushrut.clinical.data.RoutingData.LEGACY_SPECIALIST.entries.firstOrNull { (k, v) ->
                k.equals(specNorm, true) || v.equals(specNorm, true) ||
                    specNorm.contains(v.lowercase().removeSuffix("ist").removeSuffix("ian")) ||
                    specNorm.contains(k.lowercase().take(6))
            }?.key ?: ai.sushrut.clinical.data.SpecialistData.SPECIALISTS.keys.firstOrNull {
                it.equals(specNorm, true)
            }
        } else null

        // 2. Score all 27 RoutingData.PROFILES against the concluded condition corpus, plus broad organ-system cues
        val profileCueMatch = ai.sushrut.clinical.data.RoutingData.PROFILES
            .filter { it.specialty !in setOf("General Medicine", "Emergency Medicine", "Paediatrics") }
            .map { prof ->
                val hits = prof.primaryCues.count { it in condCorpus } * 2 +
                    prof.dmMchCues.count { it in condCorpus } * 3
                prof to hits
            }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first

        val resolvedSpecialty = modelSpecialtyKey?.takeIf { it != "General Medicine" }
            ?: profileCueMatch?.specialty
            ?: conditionSpecialtyFallback(condCorpus)
            ?: return current to currentTests

        val cueForRouter = ai.sushrut.clinical.data.RoutingData.PROFILES
            .firstOrNull { it.specialty == resolvedSpecialty }
            ?.let { prof ->
                (prof.comboCues.firstOrNull()?.joinToString(" ") ?: prof.primaryCues.take(2).joinToString(" "))
            }
            ?: condCorpus

        val pctx = PatientContext(
            ageYears = profile.ageYears?.toDouble() ?: all.ageYears,
            conditions = profile.conditions + all.history.map { it.normalizedName },
            medications = profile.medications + all.medications.mapNotNull { it.normalizedName },
            activeSymptomNames = all.symptoms.map { it.name }.distinct(),
        )
        val rerouted = SpecialistRouter.route(cueForRouter, all, safety, pctx)
        val finalRouting = if (rerouted.primarySpecialty == resolvedSpecialty) {
            rerouted
        } else {
            // Directly build with SpecialistKb when a specialty has no primaryCues hit (e.g., Internal Medicine / Dentistry / Oncology)
            val kb = ai.sushrut.clinical.SpecialistKb.specialistFor(resolvedSpecialty)
            val qual = kb.specialistQualification.replace(Regex("\\s*\\([^()]*\\)"), "").trim()
            rerouted.copy(
                primarySpecialty = resolvedSpecialty,
                recommendedTitle = if (qual.isNotEmpty()) "${kb.doctorTitle} — $qual" else kb.doctorTitle,
                doctorTitle = kb.doctorTitle,
                department = kb.department,
                recommendedQualification = kb.specialistQualification,
                qualificationPathway = kb.pathway,
            )
        }
        val shouldReplace = current == null ||
            current.primarySpecialty == "General Medicine" ||
            current.primarySpecialty != finalRouting.primarySpecialty
        if (!shouldReplace) return current to currentTests
        val testSignal = "$condCorpus $cueForRouter"
        val newTests = Investigations.recommendForTurn(testSignal, emergency = safety.escalateNow, maxItems = 5)
        return finalRouting to newTests.ifEmpty { currentTests }
    }

    /**
     * Fever at the conclusion: in India the common causes (viral fever, dengue, malaria, typhoid, a throat infection)
     * are seen by a General Physician, or an ENT specialist for a throat infection alone, and tested for early. A
     * high fever, or fever with vomiting or a bad headache, is seen today. A specialist the symptoms point to
     * (breathing, urine, belly …) is kept, and so is an emergency.
     */
    private val TODAY = Regex("(?i)\\btoday\\b|within 24 hours|আজই|आज ही")

    /**
     * Warning signs confirmed in answers to warning-sign questions ("rf_…", for every symptom): all of them so far,
     * and the ones in [text], the answer to the last question.
     */
    private fun confirmedWarnings(history: List<ChatTurn>, text: String): Pair<List<String>, List<String>> {
        val all = linkedSetOf<String>()
        var pending: QuestionCard? = null
        for (t in history) {
            if (t.role == "assistant") pending = t.cards?.question
            else if (t.role == "user") {
                pending?.takeIf { it.key?.startsWith("rf_") == true }?.let { all += QuestionTopics.confirmed(it.text, t.text) }
                pending = null
            }
        }
        val now = pending?.takeIf { it.key?.startsWith("rf_") == true }?.let { QuestionTopics.confirmed(it.text, text) }.orEmpty()
        val fresh = now.filter { it !in all }
        return (all + now).toList() to fresh
    }

    /** A confirmed warning sign makes the visit urgent: see a doctor today, whatever the symptom. */
    private fun warnCare(r: Routing?, warnings: List<String>, saf: ai.sushrut.clinical.SafetyAssessment): Routing? {
        if (r == null || warnings.isEmpty() || saf.escalateNow || r.urgency == "emergency") return r
        return r.copy(urgency = "priority", consultTiming = "See a doctor today (within 24 hours)")
    }

    private fun feverCare(r: Routing?, tests: List<Investigation>, all: Extraction,
                          saf: ai.sushrut.clinical.SafetyAssessment): Pair<Routing, List<Investigation>>? {
        val names = all.symptoms.map { it.name }.toSet()
        val fever = all.symptoms.firstOrNull { it.name == "fever" } ?: return null
        if (saf.escalateNow) return null
        if (r != null && r.primarySpecialty !in setOf("General Medicine", "Infectious Disease", "Neurology", "Internal Medicine", "ENT")) return null
        val throat = names.any { it in setOf("sore throat", "difficulty swallowing") }
        val systemic = names.any { it in setOf("vomiting", "headache", "body ache", "weakness", "diarrhea", "chills") }
        val specialty = if (throat && !systemic) "ENT" else "General Medicine"
        val temp = all.vitals.firstOrNull { it.type == "temp" }?.value
        val days = fever.temporal.durationDays ?: 0.0
        val severeHeadache = all.symptoms.any { it.name == "headache" && (it.severity == "severe" ||
            Regex("(?i)sudden|worst|severe|terrible|unbearable").containsMatchIn(it.originalStatement)) }
        val soon = (temp != null && temp >= 38.9) || fever.severity == "severe" || "vomiting" in names || severeHeadache || days >= 3
        val kb = ai.sushrut.clinical.SpecialistKb.specialistFor(specialty)
        val qual = if (specialty == "General Medicine") "MBBS / MD General Medicine"
            else kb.specialistQualification.replace(Regex("\\s*\\([^()]*\\)"), "").trim()
        val timing = if (soon) "See a doctor today (within 24 hours)" else "See a doctor within 1–2 days"
        val base = r ?: return null
        val routed = base.copy(
            primarySpecialty = specialty, doctorTitle = if (specialty == "General Medicine") "General Physician" else kb.doctorTitle,
            recommendedTitle = "${if (specialty == "General Medicine") "General Physician" else kb.doctorTitle} — $qual",
            department = kb.department, recommendedQualification = qual, qualificationPathway = kb.pathway,
            urgency = if (soon) "priority" else base.urgency.takeIf { it != "routine" } ?: "routine",
            consultTiming = timing,
            superSpecialistNeeded = false, superSpecialistNote = "",
        )
        val signal = (listOf("fever") + names + (if ("chills" in names) listOf("chills") else emptyList())).joinToString(" ")
        val picked = Investigations.recommendForTurn(signal, durationDays = maxOf(days, 2.0), maxItems = 5)
            .filter { it.domain != "imaging" && "Neuro" !in it.group }
        return routed to picked.ifEmpty { tests }
    }

    private fun conditionSpecialtyFallback(condCorpus: String): String? = when {
        Regex("\\b(uti|urinary tract|cystitis|pyelonephritis|urethritis|dysuria|prostat|kidney stone|bladder)\\b").containsMatchIn(condCorpus) -> "Urology"
        Regex("\\b(diabetes|prediabetes|hyperglycemia|hypoglycemia|thyroid|hypothyroid|hyperthyroid|pcos|pcod|endocrine|hormone)\\b").containsMatchIn(condCorpus) -> "Endocrinology"
        Regex("\\b(nephritis|nephrotic|ckd|chronic kidney|renal failure|glomerul)\\b").containsMatchIn(condCorpus) -> "Nephrology"
        Regex("\\b(migraine|tension headache|vertigo|neuropath|stroke|seizure|epilepsy|parkinson|bell's palsy)\\b").containsMatchIn(condCorpus) -> "Neurology"
        Regex("\\b(gastritis|gerd|acid reflux|ulcer|gastroenteritis|ibs|colitis|celiac|gallstone|pancreat)\\b").containsMatchIn(condCorpus) -> "Gastroenterology"
        Regex("\\b(hepatitis|fatty liver|cirrhosis|jaundice|liver)\\b").containsMatchIn(condCorpus) -> "Hepatology"
        Regex("\\b(bronchitis|asthma|pneumonia|copd|pleur|tuberculosis|respiratory)\\b").containsMatchIn(condCorpus) -> "Pulmonology"
        Regex("\\b(angina|arrhythmia|heart|coronary|pericard|cardiomyopathy|hypertension)\\b").containsMatchIn(condCorpus) -> "Cardiology"
        Regex("\\b(eczema|dermatitis|psoriasis|fungal|ringworm|tinea|urticaria|acne|scabies)\\b").containsMatchIn(condCorpus) -> "Dermatology"
        Regex("\\b(tonsillitis|pharyngitis|otitis|sinusitis|rhinitis|ear infection|laryngitis)\\b").containsMatchIn(condCorpus) -> "ENT"
        Regex("\\b(conjunctivitis|glaucoma|cataract|uveitis|stye|retinal|corneal|ocular)\\b").containsMatchIn(condCorpus) -> "Ophthalmology"
        Regex("\\b(arthritis|gout|lupus|rheumatoid|spondylitis|fibromyalgia)\\b").containsMatchIn(condCorpus) -> "Rheumatology"
        Regex("\\b(fracture|sprain|dislocation|sciatica|slipped disc|disc herniation|tendinitis|osteoarthritis)\\b").containsMatchIn(condCorpus) -> "Orthopaedics"
        Regex("\\b(pcos|endometriosis|fibroid|menorrhagia|vaginitis|pelvic inflammatory|ovarian|menstrual)\\b").containsMatchIn(condCorpus) -> "Gynaecology"
        Regex("\\b(pregnancy|gestational|preeclampsia|ectopic|antenatal)\\b").containsMatchIn(condCorpus) -> "Obstetrics"
        Regex("\\b(anaemia|anemia|thalassemia|leukemia|thrombocytopenia|hemophilia)\\b").containsMatchIn(condCorpus) -> "Haematology"
        Regex("\\b(dengue|malaria|typhoid|viral fever|chikungunya|leptospirosis|tuberculosis|sepsis)\\b").containsMatchIn(condCorpus) -> "Infectious Disease"
        Regex("\\b(anxiety|depression|insomnia|panic|bipolar|ocd|ptsd)\\b").containsMatchIn(condCorpus) -> "Psychiatry"
        Regex("\\b(tooth|dental|gingivitis|periodontitis|caries|pulpitis)\\b").containsMatchIn(condCorpus) -> "Dentistry"
        Regex("\\b(appendicitis|hernia|hemorrhoid|piles|fissure|abscess|cholecystitis)\\b").containsMatchIn(condCorpus) -> "General Surgery"
        else -> null
    }
}
