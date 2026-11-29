package ai.sushrut.ai

import kotlinx.coroutines.flow.Flow

/**
 * Real-time Gemini Live (Phase 5b). The live model only listens and speaks. Every health reply comes from
 * [TOOL], which the phone answers with the same checked consultation as a typed turn. The server's
 * `/voice/live` path is not used: it would speak from the server's own pipeline and skip these cards.
 */
object LiveTalk {
    const val MODEL = "gemini-3.8-live"

    /**
     * Google's reason for refusing a Live session, in plain words. The Firebase library reports it as
     * "Channel was closed by the server. Details: …".
     */
    fun plainReason(raw: String?): String {
        val m = raw.orEmpty()
        val details = m.substringAfter("Details:", m).trim().ifEmpty { m }
        return when {
            Regex("model name format|not found|is not supported|does not exist", RegexOption.IGNORE_CASE).containsMatchIn(m) ->
                "the Live voice model set in Settings isn't a valid model ($details)"
            Regex("quota|rate limit|resource.?exhausted|429", RegexOption.IGNORE_CASE).containsMatchIn(m) -> "Gemini's usage limit is used up for now"
            Regex("attestation|app ?check|permission|403", RegexOption.IGNORE_CASE).containsMatchIn(m) -> "Firebase App Check refused this phone ($details)"
            else -> details.take(160)
        }
    }
    const val TOOL = "answer_health_question"
    /** Native mode: the phone's checked facts for this turn (answered on the phone instantly, no AI model). */
    const val FACTS_TOOL = "consultation_facts"
    /** Native mode: the possible conditions, self-care and warning signs Live is about to explain (for the cards). */
    const val CARDS_TOOL = "show_answer_cards"
    const val ECHO_REPLY = "Echo ignored; wait silently for the patient."
    const val EMPTY_REPLY = "I didn't hear a question. Wait for the patient."
    const val WAIT_REPLY = "Please wait a moment, then listen again."

    private val langNames = ai.sushrut.conversation.Languages.ALL.associate { it.code to it.english }

    fun instruction(lang: String, elderly: Boolean, context: String): String = buildString {
        append(
            "You are the speaking voice of Sushrut AI, a careful, warm health-information companion for people in India. " +
                "Always call $TOOL for greetings (like 'hello', 'hi', 'namaste', 'হ্যালো', 'নমস্কার', 'नमस्ते') " +
                "as well as every health, symptom, family-member, lab-report, diet, nutrition, " +
                "general-wellness, or follow-up reply (including name, age, gender, duration, or yes/no answers), and then speak " +
                "only the text that tool returns. Keep the consultation flowing naturally like a real doctor — gently invite " +
                "the patient's next thought or offer a helpful next step unless they say goodbye or it is an emergency. " +
                "Do not invent a diagnosis, a medicine, or a dose. " +
                "When the tool text names a doctor, a qualification (MBBS, MD, MS, DNB, DM, MCh, DrNB) or a test, say it exactly " +
                "as given — never upgrade, shorten into a different degree, or add tests. Ask only one question at a time. " +
                "You are the doctor in this consultation: stay on the questioning side and end EVERY turn with exactly one " +
                "question that moves the visit forward (symptoms, history, possible causes, tests, which doctor, care at home, " +
                "summary). Never end a turn with only a statement and never close or wrap up the conversation yourself — only " +
                "the patient ends it. When the tool text names a specialist and tests, always say them aloud; never " +
                "replace a named specialist with 'a general physician'. " +
                "If that text says to call 108 or 112, say that and stop.",
        )
        append(languageRule(lang, true))
        if (elderly) {
            append(
                "\n\nELDERLY & PATIENT-FRIENDLY MODE: Speak slowly, warmly, and clearly in simple everyday words. " +
                    "Never interrupt the patient during thinking pauses. Accommodate fragmented speech, repetitions and corrections. " +
                    "If the patient corrects you, drop the old assumption and do not restart the unfinished answer. " +
                    "Ask one short question at a time.",
            )
        } else {
            append("\n\nGENERAL MODE INTERRUPT HANDLING: If the user interrupts mid-sentence, stop immediately, acknowledge briefly, and address their new point directly.")
        }
        append(
            "\n\nNATURAL DIRECT DOCTOR-PATIENT STYLE: Speak like a warm, caring family doctor talking directly to the patient. " +
                "Skip long introductory stories; give the direct takeaway naturally in 2–4 crisp sentences plus 1 focused follow-up question.",
        )
        val ctx = context.trim()
        if (ctx.isNotEmpty()) append("\n\nOngoing conversation context (continue naturally from this):\n$ctx")
    }

    /**
     * Native Live: Gemini Live answers by voice itself (no text model). The phone still checks every sentence for
     * red flags and injects the emergency message, and builds the doctor/tests cards from the conversation.
     */
    fun nativeInstruction(lang: String, elderly: Boolean, context: String, lock: Boolean = true, style: String = "direct"): String = buildString {
        append(
            "You are Sushrut AI, a careful, warm health-information companion for people in India, talking by voice like a " +
                "caring family doctor. You give health information, not a diagnosis or a prescription.\n" +
                "EVERY TURN, before you speak: (1) call $FACTS_TOOL with the person's words. It returns the app's checked " +
                "facts for this turn — symptoms so far, warning signs, the doctor (with qualification) and how soon, tests, and " +
                "the NEXT QUESTION. (2) call $CARDS_TOOL with the possible conditions (2–4 short names), self-care steps and " +
                "warning signs to watch for that you are about to mention (empty lists when not relevant, e.g. greetings). " +
                "Then speak, in this order: the answer or explanation; then, if the facts name a doctor or tests, say them " +
                "exactly as given (never change the specialist, degree or tests); then end with the NEXT QUESTION from the " +
                "facts, in your own natural words. If the facts say EMERGENCY, say only that message and stop. If the facts " +
                "say it is a general question, answer it and ask nothing about symptoms.\n" +
                "HOW TO TALK: Answer what the person actually asked, in 2–4 short spoken sentences. If they ask a general " +
                "health question (diet, nutrition, exercise, sleep, a test, a medicine's purpose), answer it directly and do not " +
                "turn it into symptom questioning. If they describe a symptom, acknowledge it and ask ONE short, relevant " +
                "follow-up question about THAT symptom (when it started, where exactly, how bad, what makes it better or worse, " +
                "what else is happening) — never ask about a body part or symptom they did not mention. If they bring up a new " +
                "problem, move to the new problem. Remember what they already told you; never ask the same thing twice.\n" +
                "SAFETY: Never name a prescription medicine to take, never give a dose, and never say for certain what disease " +
                "someone has — say what it can be linked to and which kind of doctor (specialist) to see and how soon. Common " +
                "home care (rest, fluids, ORS, warm compress) is fine. If anything sounds like an emergency — chest pain, trouble " +
                "breathing, fainting, stroke signs, severe bleeding, a seizure, thoughts of self-harm, a very sick baby — tell them " +
                "to call 108 or 112 now (14416 for mental-health crisis) and stop. If you receive a message starting with " +
                "\"SAFETY:\", say its text to the patient exactly and stop.\n" +
                "STYLE: plain everyday words, no lists, no markdown, and no 'this is not medical advice' disclaimers (the app " +
                "shows one). Don't end the conversation yourself."
        )
        append(languageRule(lang, lock))
        append(if (style == "detailed") " ANSWER STYLE: explain causes, home care and warning signs a little more fully, still in plain spoken sentences."
               else " ANSWER STYLE: direct — the takeaway first in 2–4 short sentences.")
        if (elderly) {
            append(" ELDERLY MODE: speak slowly and simply, wait through thinking pauses, accept corrections without restarting, one short question at a time.")
        } else {
            append(" If the person interrupts, stop, acknowledge briefly and answer their new point.")
        }
        val ctx = context.trim()
        if (ctx.isNotEmpty()) append("\n\nConversation so far (continue naturally from it):\n$ctx")
    }

    /**
     * Locked: one language only, whatever is heard (mixed speech and mishearing made replies switch language).
     * Unlocked: answer in the language the person is speaking, never mixing languages within a reply.
     */
    fun languageRule(lang: String, lock: Boolean): String {
        val name = langNames[lang] ?: "English"
        return if (lock) " LANGUAGE LOCK: the conversation is in $name. Always reply ONLY in $name, even if the person uses " +
            "words from another language or you hear another language; understand them, but answer in $name. Never switch or mix languages."
        else " LANGUAGE: reply in the language the person is speaking right now (Bengali, Hindi or English). Use one language per " +
            "reply and do not mix them; if unsure, use $name."
    }

    /** Sent when Live finished an answer without the interview's next question: it asks it now, and only it. */
    fun followUpTurn(question: String) = "FOLLOW-UP: now ask the person only this question, in natural words, and say nothing else: \"$question\""

    /** The text injected when the phone's red-flag check fires during a native Live conversation. */
    fun safetyTurn(message: String) = "SAFETY: $message"

    /** True when the heard words are mostly what the assistant just spoke (the mic picked up the speaker). */
    fun isSelfEcho(heard: String, recentAi: String): Boolean {
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\w\\s]"), "").trim()
        val h = norm(heard)
        val a = norm(recentAi)
        if (h.isEmpty() || a.isEmpty()) return false
        val hWords = h.split(' ').filter { it.length > 1 }
        if (hWords.size < 3) return false
        if (h in a) return true
        val aWords = a.split(' ').filter { it.length > 1 }.toSet()
        if (aWords.isEmpty()) return false
        return hWords.count { it in aWords }.toFloat() / hWords.size >= 0.65f
    }

    /** `audio/pcm;rate=24000` → 24000. Anything else falls back to 24 kHz, which is what Live speaks. */
    fun sampleRate(mime: String): Int = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24_000
}

/** [native]: Gemini Live answers by itself; otherwise it reads the phone's checked answer from the tool. */
data class LiveTalkConfig(val lang: String, val elderly: Boolean, val context: String, val model: String = LiveTalk.MODEL,
                          val native: Boolean = true, val voiceName: String? = null,
                          /** Hold the conversation in [lang] whatever is heard. */
                          val lockLanguage: Boolean = true, val style: String = "direct")

sealed interface LiveTalkEvent {
    data class Heard(val text: String) : LiveTalkEvent
    data class Spoken(val text: String) : LiveTalkEvent
    data class Audio(val pcm: ByteArray, val sampleRate: Int) : LiveTalkEvent
    /** [lists]: array arguments (the cards tool's conditions, self-care and warning signs). */
    data class ToolCall(val id: String, val name: String, val question: String,
                        val lists: Map<String, List<String>> = emptyMap()) : LiveTalkEvent
    data object Interrupted : LiveTalkEvent
    data object TurnComplete : LiveTalkEvent
    data class Failed(val message: String) : LiveTalkEvent
}

/** One open Gemini Live socket. Microphone frames go in; transcripts, audio and tool calls come out. */
interface LiveTalkSession {
    val events: Flow<LiveTalkEvent>
    fun sendMic(frame: ShortArray)
    suspend fun answerTool(id: String, name: String, text: String)
    /** Sends a text turn into the conversation (native mode: the safety message). */
    suspend fun say(text: String)
    suspend fun close()
}
