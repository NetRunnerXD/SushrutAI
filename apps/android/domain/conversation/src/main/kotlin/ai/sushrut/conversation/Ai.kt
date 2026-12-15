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
    /** Guided mode: a short JSON reply to [prompt] (see [Understanding]); null when this provider can't. */
    suspend fun understand(prompt: String): String? = null
    /** Why the last [understand] call gave nothing, for the debug log. */
    val lastUnderstandError: String? get() = null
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
    /** The doctor and tests were already told in an earlier turn and haven't changed: don't say them again. */
    val routingAlreadySaid: Boolean = false,
    /** A warning sign the person just confirmed, as one plain sentence (English): the reply says it first. */
    val warning: String? = null,
    val phase: ConsultationPhase = ConsultationPhase.IDLE,
    val questionsAsked: Int = 0,
    val minQuestions: Int = 10,
    val maxQuestions: Int = 15,
    /** True only when concluding (or emergency); false during the 10-15 question gathering phase. */
    val allowDiagnosisAndCards: Boolean = false,
    /** True during QUESTIONING; false after conclusion so the AI does not ask new diagnostic questions. */
    val allowFollowUpQuestion: Boolean = true,
)

sealed interface AiEvent {
    /** The reply written so far (a draft; [Answer] replaces it). */
    data class Draft(val text: String) : AiEvent
    /**
     * Structured parts of the answer that finished streaming before the whole answer did (each list is complete
     * when present), so their cards can appear while the reply is still being written.
     */
    data class Partial(val conditions: List<ConditionDto>? = null, val selfCare: List<String>? = null,
                       val watchFor: List<String>? = null) : AiEvent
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
    /** Optional fuller explanation for "Tell me more". */
    val more: String? = null,
    /** Foods to avoid / prohibited foods for the conclusion card. */
    val prohibitedFood: List<String> = emptyList(),
    /** True when the model has enough diagnostic confidence to conclude the questioning session. */
    val readyToConclude: Boolean = false,
    /** Specialist recommended by the model when concluding. */
    val specialist: String? = null,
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
    fun style(style: String): String = (if (style == "detailed")
        "ANSWER STYLE: detailed — `reply` is still short (at most 4 sentences, about 70 words); put the fuller explanation of the likely causes, " +
            "what each would mean and how they are told apart in `more` (at most 120 words)."
    else "ANSWER STYLE: direct — like a warm family doctor: the takeaway first.") + "\n" + BREVITY

    /**
     * Length override for the phone. The app shows the possible conditions, doctor, tests, self-care and warning signs
     * as cards built from the structured fields, so repeating them in the reply only made it long. This sits after
     * the system prompt and takes priority over any length rule in it.
     */
    const val BREVITY = "LENGTH (overrides any earlier length rule): no fillers — never open with 'I'm sorry', 'I understand', " +
        "'Thank you', 'Okay' or 'That's reassuring', no empty opener such as 'That helps narrow things down', and never repeat back what the person said. While asking follow-up questions, " +
        "`reply` is at most TWO short sentences: one useful point if there is one, then the question. For a general question, advice " +
        "or the conclusion, `reply` is ONE paragraph of up to 5 sentences, at most 90 words: the single most useful takeaway " +
        "(put the key phrase in **bold**) and the practical next steps. " +
        "Do NOT list conditions, tests, self-care steps or warning signs in `reply` — the app shows them as cards from " +
        "`possible_conditions`, `suggested_tests`, `self_care` and `watch_for`, so fill those fields fully instead. " +
        "Put any longer explanation in `more` (optional, at most 90 words, plain sentences). No headings, no bullet lists in `reply`."

    fun system(lang: String, symptomatic: Boolean, phase: ConsultationPhase = ConsultationPhase.IDLE,
               allowDiagnosisAndCards: Boolean = true): String {
        val base = (if (symptomatic) PromptData.SYSTEM_PROMPT else PromptData.GENERAL_PROMPT).let { it[lang] ?: it.getValue("en") }
        val phaseRule = when {
            phase == ConsultationPhase.QUESTIONING && !allowDiagnosisAndCards ->
                "\n\nSTAGE OVERRIDE — DIAGNOSTIC QUESTIONING PHASE:\n" +
                    "- You are still gathering clinical history to rule out unrelated diseases.\n" +
                    "- Do NOT mention any possible diseases/conditions, specialist/doctor recommendations, diagnostic tests, or prohibited foods in `reply` yet.\n" +
                    "- Set `ready_to_conclude` to `false` until you have enough clarity across duration, severity, triggers, associated symptoms, and medical history.\n" +
                    "- Populate `possible_conditions` internally for clinical tracking only (it will NOT be shown to the patient yet).\n" +
                    "- End `reply` with exactly ONE focused, high-value diagnostic question."
            phase == ConsultationPhase.QUESTIONING && allowDiagnosisAndCards ->
                "\n\nSTAGE OVERRIDE — DIAGNOSTIC CONCLUSION REACHED:\n" +
                    "- You now have enough information. Deliver the complete end result clearly.\n" +
                    "- Include: (1) `possible_conditions` (ranked), (2) `specialist`, (3) `suggested_tests`, and (4) `prohibited_food` (specific foods/drinks to avoid).\n" +
                    "- Set `ready_to_conclude` to `true`.\n" +
                    "- Do NOT ask the patient any follow-up questions in `reply` or `follow_up_questions`."
            phase == ConsultationPhase.CONCLUDED || phase == ConsultationPhase.POST_CONCLUSION ->
                "\n\nSTAGE OVERRIDE — POST-CONCLUSION FOLLOW-UP:\n" +
                    "- The diagnostic conclusion has already been delivered.\n" +
                    "- Answer the patient's follow-up or general question directly and helpfully.\n" +
                    "- Do NOT ask any questions to the patient (end with a clear statement, not a question)."
            else -> ""
        }
        return base + phaseRule + "\n\n" + Persona.RULES
    }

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
        if (f.phase == ConsultationPhase.QUESTIONING && !f.allowDiagnosisAndCards) {
            // The window counts replies; the last reply is the conclusion, so the budget is one question less.
            val budget = f.maxQuestions - 1
            appendLine("- Consultation phase: QUESTIONING — this reply asks question ${f.questionsAsked + 1} of at most $budget " +
                "(the conclusion comes after question $budget, or earlier from question ${f.minQuestions - 1} if the picture is already clear). " +
                "Spend each remaining question on what best separates the likely causes.")
        } else appendLine("- Consultation phase: ${f.phase.name}")
        if (f.allowDiagnosisAndCards) {
            f.doctor?.let { appendLine("- Doctor the app recommends: $it${f.timing?.let { t -> " ($t)" } ?: ""}") }
            if (f.tests.isNotEmpty()) appendLine("- Tests the app suggests: ${f.tests.joinToString()}")
            if (f.routingAlreadySaid && (f.doctor != null || f.tests.isNotEmpty())) appendLine(REPEAT_RULE)
        } else if (f.phase == ConsultationPhase.QUESTIONING) {
            appendLine("- DO NOT suggest any doctor, specialist, tests, or possible diseases in `reply` yet — still in diagnostic questioning.")
            appendLine(RELEVANCE_RULE)
        }
        f.warning?.let { appendLine("- WARNING SIGN just confirmed in the person's answer. Your FIRST sentence must tell them so plainly, in their language: \"$it\" Then continue.") }
        if (f.allowFollowUpQuestion) {
            f.nextQuestion?.let { appendLine("- The app will ask this next, so do NOT end with a different question: \"$it\"") }
        } else {
            appendLine("- Do NOT ask any follow-up questions in your reply.")
        }
    }

    /** Questions stay on the complaint: no screening for organ systems the person's symptoms don't point to. */
    const val RELEVANCE_RULE = "- Ask only about things that fit the symptoms the person described. Do NOT screen for chest pain, " +
        "palpitations or breathlessness unless they mentioned chest, heart, breathing, dizziness or fainting; never repeat a " +
        "question already asked, and never ask about a symptom they already said they don't have."

    /** Told once: the cards keep showing the doctor and tests, so the words never restate them. */
    const val REPEAT_RULE = "- The doctor and tests above were ALREADY TOLD to the person in an earlier turn and have not changed. " +
        "Do NOT mention the doctor, the specialist or the tests again (the app's cards show them) unless the person asks about them."

    /**
     * Drops the sentences of [reply] that restate an already-told [doctor] or [tests] (a model that ignored
     * [REPEAT_RULE]). Questions are kept; a reply that would be left empty is returned unchanged.
     */
    fun dropRepeatedRouting(reply: String, doctor: String?, tests: List<String>): String {
        val names = buildList {
            doctor?.substringBefore(" — ")?.trim()?.takeIf { it.length >= 4 }?.let { d ->
                add(d.lowercase()); d.split(' ').firstOrNull { it.length >= 6 }?.let { add(it.lowercase()) }
            }
            tests.map { it.replace(Regex("\\s*\\([^()]*\\)"), "").trim().lowercase() }.filter { it.length >= 3 }.forEach(::add)
        }
        if (names.isEmpty()) return reply
        var dropped = false
        val out = reply.split("\n").joinToString("\n") { para ->
            para.split(Regex("(?<=[.!?।])\\s+")).filter { s ->
                val low = s.lowercase()
                val repeat = !s.trimEnd().endsWith("?") && names.any { it in low }
                if (repeat) dropped = true
                !repeat
            }.joinToString(" ")
        }.replace(Regex("\n{3,}"), "\n\n").trim()
        return if (!dropped || out.isBlank()) reply else out
    }

    /**
     * Sentences with a banned phrase (certain diagnosis, dose changes) are removed before showing or speaking, and so
     * are "this is not a diagnosis" disclaimers.
     */
    fun guard(reply: String): Pair<String, Boolean> {
        var removed = false
        val out = Persona.stripDisclaimers(reply).split("\n").joinToString("\n") { para ->
            para.split(Regex("(?<=[.!?।])\\s+")).filter { s ->
                val bad = PromptData.BANNED_OUTPUT.any { it.containsMatchIn(s) }
                if (bad) removed = true
                !bad
            }.joinToString(" ")
        }.replace(Regex("\n{3,}"), "\n\n").trim()
        return out to removed
    }

    /**
     * The JSON array that follows "[key]": in partial streamed JSON, or null while it is still incomplete. Strings
     * and nesting are tracked, so brackets inside text don't end it early.
     */
    fun completedArray(partialJson: String, key: String): String? {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\\[").find(partialJson) ?: return null
        var i = m.range.last
        var depth = 0; var inStr = false; var esc = false
        while (i < partialJson.length) {
            val ch = partialJson[i]
            if (inStr) { if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false }
            else when (ch) {
                '"' -> inStr = true
                '[', '{' -> depth++
                ']', '}' -> { depth--; if (depth == 0) return partialJson.substring(m.range.last, i + 1) }
            }
            i++
        }
        return null
    }

    /**
     * Keeps the first sentences of [reply] up to about [maxWords] words (at least one sentence); returns them and the
     * rest (null when nothing was cut). Paragraph breaks in the kept part are flattened to one paragraph.
     */
    fun shorten(reply: String, maxWords: Int = 60): Pair<String, String?> {
        val words = reply.trim().split(Regex("\\s+"))
        if (words.size <= maxWords + 12) return reply to null
        val sentences = reply.trim().split(Regex("(?<=[.!?।])\\s+"))
        val kept = StringBuilder(); var n = 0; var i = 0
        while (i < sentences.size) {
            val w = sentences[i].split(Regex("\\s+")).size
            if (i > 0 && n + w > maxWords) break
            if (kept.isNotEmpty()) kept.append(' ')
            kept.append(sentences[i].trim()); n += w; i++
        }
        val rest = sentences.drop(i).joinToString(" ").trim()
        return kept.toString() to rest.ifBlank { null }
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
