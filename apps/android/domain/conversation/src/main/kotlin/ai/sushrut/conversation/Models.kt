package ai.sushrut.conversation

import kotlinx.serialization.Serializable

/**
 * UI-facing, serializable consultation models. Both AI routes (Phase 4) and the on-device engine produce
 * these, and Room stores them as (encrypted) JSON, so History re-renders exactly what was shown live.
 */
@Serializable
data class ChatTurn(
    val id: String,
    val role: String,                        // user | assistant
    val text: String,
    val at: Long,
    val cards: TurnCards? = null,
    val classification: ClassificationDto? = null,
)

@Serializable
data class ClassificationDto(
    val primaryCategory: String,
    val secondaryCategories: List<String> = emptyList(),
    val stage: String,
    val responseType: String,
    val safetyLevel: String,
    val relatedSymptoms: List<String> = emptyList(),
    val questionDimension: String? = null,
    val primaryLabel: String = primaryCategory,
    val stageLabel: String = stage,
)

@Serializable
data class SymptomChip(val name: String, val label: String, val detail: String? = null, val severity: String? = null)

@Serializable
data class QuestionCard(val key: String?, val text: String, val answerType: String, val reason: String? = null,
                        val quickReplies: List<String> = emptyList())

@Serializable
data class ConditionDto(val name: String, val nameEn: String = name, val likelihood: String? = null,
                        val trend: String = "same", val status: String = "active", val supporting: List<String> = emptyList())

@Serializable
data class DoctorCard(
    val title: String,
    val doctorTitle: String,
    val department: String,
    val qualification: String,
    val tier: String,
    val tierLabel: String,
    val urgency: String,
    val timing: String,
    val confidence: String,
    val why: String,
    val alternative: String? = null,
    val carry: List<String> = emptyList(),
    val warningSigns: List<String> = emptyList(),
    val glossary: Map<String, String> = emptyMap(),
)

@Serializable
data class TestDto(val name: String, val priority: String, val why: String, val interpretedBy: String, val note: String? = null)

@Serializable
data class EmergencyCard(val kind: String, val messages: List<String>, val callNumbers: List<String>)

@Serializable
data class SourceDto(val n: Int, val title: String, val url: String? = null)

@Serializable
data class TurnCards(
    val emergency: EmergencyCard? = null,
    val symptoms: List<SymptomChip> = emptyList(),
    val question: QuestionCard? = null,
    val conditions: List<ConditionDto> = emptyList(),
    val doctor: DoctorCard? = null,
    val tests: List<TestDto> = emptyList(),
    val carePlan: List<String> = emptyList(),
    val selfCare: List<String> = emptyList(),
    val watchFor: List<String> = emptyList(),
    val prohibitedFood: List<String> = emptyList(),
    val stagesVisited: List<String> = emptyList(),
    val activeStage: String? = null,
    /** device | firebase | server — who wrote the reply text (cards always come from the device). */
    val answeredBy: String = "device",
    /** Why the AI engine was not used for this turn (shown honestly under the reply), or null. */
    val aiNote: String? = null,
    /** Sources the AI cited for this reply. */
    val sources: List<SourceDto> = emptyList(),
    /** The fuller explanation behind a short reply, shown under "Tell me more" (null: nothing more to say). */
    val more: String? = null,
)

@Serializable
enum class ConsultationPhase {
    IDLE,
    QUESTIONING,
    CONCLUDED,
    POST_CONCLUSION,
}

/** Per-consultation engine memory (persisted with the consultation). */
@Serializable
data class EngineState(
    val askedKeys: Set<String> = emptySet(),
    val routingSaidDoctor: String? = null,
    val routingSaidTests: List<String> = emptyList(),
    /** How soon the told doctor was (so only a rise in urgency is told again). */
    val routingSaidUrgency: String? = null,
    val lastConditions: List<ConditionDto> = emptyList(),
    val phase: ConsultationPhase = ConsultationPhase.IDLE,
    val questionsAsked: Int = 0,
    val lastTopCondition: String? = null,
    val topConditionStreak: Int = 0,
    /** Opening questions asked before any symptom was named (not part of the question budget). */
    val openingAsked: Int = 0,
    /** How a consultation that opened vaguely continues (see [Opening]): "sweep", "sleep_mood" or "described". */
    val openingTopic: String? = null,
)

/** What the user's profile tells the engine (confirmed facts only). */
@Serializable
data class ProfileFacts(
    val name: String? = null,
    val ageYears: Int? = null,
    val sex: String? = null,
    val conditions: List<String> = emptyList(),
    val medications: List<String> = emptyList(),
    val allergies: List<String> = emptyList(),
    val smoking: String? = null,
)

/** A fact the engine noticed in what the patient said; shown in Profile as "Confirm?" — never saved silently. */
@Serializable
data class ProfileSuggestion(val kind: String, val value: String) // kind: age | sex | condition | medication | allergy

@Serializable
data class ConsultationSummary(
    val symptoms: List<SymptomChip>,
    val doctor: String?,
    val qualification: String?,
    val timing: String?,
    val tests: List<String>,
    val emergency: Boolean,
    val questionsAnswered: Int,
    val text: String,
)
