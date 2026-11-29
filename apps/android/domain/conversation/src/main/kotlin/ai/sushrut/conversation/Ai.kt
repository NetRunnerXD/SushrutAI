package ai.sushrut.conversation

import ai.sushrut.clinical.data.PromptData
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * The AI "answer writer". Both routes — Gemini via Firebase on the phone, and the SushrutAI server — only write the
 * conversational answer and the possible conditions. Safety, the doctor, tests, the interview question and every
 * card come from the on-device engine, so both routes look and behave the same and the record stays on the phone.
 */
interface AiProvider {
    val id: String                      // firebase | server
    fun answer(request: AiRequest): Flow<AiEvent>
}

data class AiRequest(
    val text: String,
    val lang: String,
    val history: List<ChatTurn>,
    val profile: ProfileFacts,
    val facts: DeviceFacts,
    val symptomatic: Boolean,
    /** direct (short, doctor-like) or detailed (fuller explanation). */
    val style: String = "direct",
)

/** What the device already decided this turn — given to the model so its words match the cards. */
data class DeviceFacts(
    val symptoms: List<String>,          // "dizziness (3 days)"
    val doctor: String?,                 // "Neurologist — DM Neurology or DrNB Neurology"
    val timing: String?,
    val tests: List<String>,
    val nextQuestion: String?,           // the interview's prioritised question (added by the device)
)

sealed interface AiEvent {
    /** The reply written so far (a draft; [Answer] replaces it). */
    data class Draft(val text: String) : AiEvent
    data class Answer(val answer: ModelAnswer) : AiEvent
    data class Failed(val reason: AiFailure, val detail: String) : AiEvent
}

enum class AiFailure { NOT_CONFIGURED, NO_CONSENT, OFFLINE, SERVER_ERROR, BAD_RESPONSE, UNTRUSTED_CERTIFICATE }

@Serializable
data class ModelAnswer(
    val reply: String,
    val conditions: List<ConditionDto> = emptyList(),
    val selfCare: List<String> = emptyList(),
    val watchFor: List<String> = emptyList(),
    val provider: String = "",
    val model: String? = null,
    /** Evidence the answer cites (server route: its medical library). */
    val sources: List<SourceDto> = emptyList(),
)

object Prompts {
    /**
     * The reply language. For languages without the phone's own sentences the AI writes everything — the doctor and
     * tests sentence and the closing question included — because the phone can't add them in that language.
     */
    fun language(lang: String): String {
        val name = Languages.name(lang)
        return if (Languages.hasEngineText(lang)) "LANGUAGE: write the reply ONLY in $name, even if the person mixes in other languages."
        else "LANGUAGE: write the whole reply ONLY in $name (never mix in English sentences), even if the person mixes languages. " +
            "Include, in $name, the doctor and tests from the app's facts exactly as given, and end with the app's next question " +
            "translated into $name."
    }

    /** Extra instruction for the answer style chosen in the chat. */
    fun style(style: String): String = if (style == "detailed")
        "ANSWER STYLE: detailed — explain the likely causes, what each would mean, home care and warning signs more fully, in clear short paragraphs."
    else "ANSWER STYLE: direct — like a warm family doctor: the takeaway first in 2–4 short sentences, then care, no long introductions."

    fun system(lang: String, symptomatic: Boolean): String =
        (if (symptomatic) PromptData.SYSTEM_PROMPT else PromptData.GENERAL_PROMPT).let { it[lang] ?: it.getValue("en") }

    /** Context block sent with the patient's message (the backend's PATIENT CONTEXT / CLINICAL REASONING STATE). */
    fun context(p: ProfileFacts, f: DeviceFacts): String = buildString {
        appendLine("PATIENT CONTEXT")
        p.ageYears?.let { appendLine("- Age: $it") }
        p.sex?.let { appendLine("- Sex: $it") }
        if (p.conditions.isNotEmpty()) appendLine("- Long-term conditions: ${p.conditions.joinToString()}")
        if (p.medications.isNotEmpty()) appendLine("- Current medicines: ${p.medications.joinToString()}")
        if (p.allergies.isNotEmpty()) appendLine("- Allergies: ${p.allergies.joinToString()}")
        appendLine("CLINICAL REASONING STATE (from the app's checked rules — keep your answer consistent with it)")
        if (f.symptoms.isNotEmpty()) appendLine("- Symptoms so far: ${f.symptoms.joinToString()}")
        f.doctor?.let { appendLine("- Doctor the app recommends: $it${f.timing?.let { t -> " ($t)" } ?: ""}") }
        if (f.tests.isNotEmpty()) appendLine("- Tests the app suggests: ${f.tests.joinToString()}")
        f.nextQuestion?.let { appendLine("- The app will ask this next, so do NOT end with a different question: \"$it\"") }
    }

    /** Sentences with a banned phrase (certain diagnosis, dose changes) are removed before showing or speaking. */
    fun guard(reply: String): Pair<String, Boolean> {
        var removed = false
        val out = reply.split("\n").joinToString("\n") { para ->
            para.split(Regex("(?<=[.!?।])\\s+")).filter { s ->
                val bad = PromptData.BANNED_OUTPUT.any { it.containsMatchIn(s) }
                if (bad) removed = true
                !bad
            }.joinToString(" ")
        }.replace(Regex("\n{3,}"), "\n\n").trim()
        return out to removed
    }

    /** Best-effort "reply" value from partial streamed JSON, for live drafts. */
    fun draftReply(partialJson: String): String? {
        val start = Regex("\"reply\"\\s*:\\s*\"").find(partialJson) ?: return null
        val sb = StringBuilder()
        var i = start.range.last + 1
        while (i < partialJson.length) {
            val ch = partialJson[i]
            if (ch == '"') break
            if (ch == '\\' && i + 1 < partialJson.length) {
                when (val n = partialJson[i + 1]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); '"' -> sb.append('"'); '\\' -> sb.append('\\')
                    'u' -> if (i + 5 < partialJson.length) { partialJson.substring(i + 2, i + 6).toIntOrNull(16)?.let { sb.append(it.toChar()) }; i += 4 }
                    else -> sb.append(n)
                }
                i += 2; continue
            }
            sb.append(ch); i++
        }
        return sb.toString().takeIf { it.isNotBlank() }
    }
}
