package ai.sushrut.ai

import kotlinx.coroutines.flow.Flow

/**
 * Real-time Gemini Live (Phase 5b). The live model only listens and speaks. Every health reply comes from
 * [TOOL], which the phone answers with the same checked consultation as a typed turn. The server's
 * `/voice/live` path is not used: it would speak from the server's own pipeline and skip these cards.
 */
object LiveTalk {
    const val MODEL = "gemini-4-live"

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
    const val FACTS_TOOL_DESCRIPTION = "REQUIRED at the start of EVERY turn, before you say anything: the app's checked facts for " +
        "what the person just said — symptoms so far, warning signs, the doctor and how soon, tests, and the ONE next question to ask. " +
        "Pass the person's exact words."
    const val CARDS_TOOL_DESCRIPTION = "REQUIRED ONLY when the consultation reaches its diagnostic conclusion (never during the 10-15 questioning turns): " +
        "shows the final cards on the person's screen. Call it before you speak the conclusion, with 2–4 possible " +
        "conditions, the home-care steps, foods to avoid (prohibited_food), and the warning signs you will mention."
    const val ECHO_REPLY = "Echo ignored; wait silently for the patient."
    const val EMPTY_REPLY = "I didn't hear a question. Wait for the patient."
    const val WAIT_REPLY = "Please wait a moment, then listen again."

    private val langNames = ai.sushrut.conversation.Languages.ALL.associate { it.code to it.english }

    /** The app already greeted the person aloud while Live was connecting: Live must not introduce itself again. */
    const val INTRO_DONE = "INTRODUCTION ALREADY GIVEN: the app has just said, in your voice, \"Hi, I'm Sushrut AI, your health " +
        "assistant. Tell me what's bothering you.\" Do NOT greet or introduce yourself again; wait for the person and answer " +
        "what they say (if they only greet you, a short friendly acknowledgement and an invitation to describe the problem is enough)."

    /** Shared with text chat: identity, greetings, no disclaimers, and the no-question sign-off. */
    private fun persona(introDone: Boolean) = "\n\n" + ai.sushrut.conversation.Persona.RULES +
        " The closing rule overrides every rule about ending a turn with a question." + (if (introDone) "\n$INTRO_DONE" else "")

    fun instruction(lang: String, elderly: Boolean, context: String, introDone: Boolean = false): String = buildString {
        append(
            "You are the speaking voice of Sushrut AI, a careful, warm health-information companion for people in India. " +
                "Always call $TOOL for greetings (like 'hello', 'hi', 'namaste', 'হ্যালো', 'নমস্কার', 'नमस्ते') " +
                "as well as every health, symptom, family-member, lab-report, diet, nutrition, " +
                "general-wellness, or follow-up reply (including name, age, gender, duration, or yes/no answers), and then speak " +
                "only the text that tool returns. Keep the consultation flowing naturally like a real doctor — gently invite " +
                "the patient's next thought or offer a helpful next step unless they say goodbye or it is an emergency. " +
                "Do not invent a diagnosis, a medicine, or a dose. Never add disclaimers such as 'this is not a diagnosis'. " +
                "When the tool text names a doctor, a qualification (MBBS, MD, MS, DNB, DM, MCh, DrNB) or a test, say it exactly " +
                "as given — never upgrade, shorten into a different degree, or add tests. Ask only one question at a time. " +
                "You are the doctor in this consultation: stay on the questioning side and end EVERY turn with exactly one " +
                "question that moves the visit forward (symptoms, history, possible causes, tests, which doctor, care at home, " +
                "summary). Never end a turn with only a statement and never close or wrap up the conversation yourself — only " +
                "the patient ends it; when they do (thank you, ok bye, that's all), say only a short warm goodbye with no question. When the tool text names a specialist and tests, always say them aloud; never " +
                "replace a named specialist with 'a general physician'. " +
                "If that text says to call 108 or 112, say that and stop.",
        )
        append(languageRule(lang, true))
        append(persona(introDone))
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
    fun nativeInstruction(lang: String, elderly: Boolean, context: String, lock: Boolean = true, style: String = "direct",
                          introDone: Boolean = false): String = buildString {
        append(
            "You are Sushrut AI, a careful, warm health-information companion for people in India, talking by voice like a " +
                "caring family doctor. You explain symptoms, medicines and when to see a doctor; you never prescribe. " +
                "FORBIDDEN PHRASES: NEVER say 'this is not a diagnosis', 'this isn't a diagnosis', 'this is not medical advice', 'I cannot diagnose', " +
                "'I'm not a doctor', 'only a doctor can diagnose', 'for a proper diagnosis', or anything " +
                "like them, in any language and in any turn, including the conclusion. Say what the symptoms can match and which doctor to see, and stop there.\n" +
                "EVERY TURN, before you speak: (1) ALWAYS call $FACTS_TOOL with the person's exact words — never skip it, even " +
                "for short answers like 'yes', 'two days' or 'on the left'. It returns the app's checked facts for this turn — " +
                "symptoms so far, warning signs, the doctor (with qualification) and how soon, tests, and the NEXT QUESTION. " +
                "(2) ONLY when the facts say the diagnostic conclusion is reached (never during the 10-15 questioning turns), " +
                "ALWAYS call $CARDS_TOOL first with the possible conditions (2–4 short names), self-care steps, prohibited foods (`prohibited_food`), and warning signs you " +
                "are about to mention. Never skip $FACTS_TOOL before speaking (even on the conclusion turn), and never recommend a 'General Physician' unless $FACTS_TOOL specifies it. " +
                "During the questioning phase, do NOT mention possible diseases, specialists, tests, or prohibited foods — just ask the ONE NEXT QUESTION. " +
                "Then speak, in this order: the answer or explanation; then, ONLY when the facts say the doctor or tests are " +
                "new, say them exactly as given (never change the specialist, degree or tests) — when the facts say they were " +
                "already told, do not mention them again; then end with the NEXT QUESTION from the facts, in your own natural " +
                "words. If the facts say EMERGENCY, say only that message and stop. If the facts say it is a general question, " +
                "answer it and ask nothing about symptoms. If the facts say the person is CLOSING (thank you, bye), say only a short " +
                "warm goodbye and ask nothing. If the facts say it is a GREETING, introduce yourself briefly and invite them to " +
                "describe the problem.\n" +
                "FOLLOW-UP QUESTIONS: the app chooses them. Ask ONLY the NEXT QUESTION it gives (in the facts, or in the latest " +
                "message starting \"APP CONTEXT\"), exactly one per turn, at the end. Never invent your own questions, never " +
                "ask something the person already answered or that the app lists as already asked, and stay on the current " +
                "complaint. Messages starting with \"APP CONTEXT\" are silent updates from the app: never reply to them or read " +
                "them aloud — just use them for your next answer.\n" +
                "HOW TO TALK: no fillers — never open with 'I'm sorry', 'I understand', 'Thank you', 'Okay', 'Got it' or " +
                "'That's reassuring', never use an empty opener such as 'That helps narrow things down' , 'That requires careful attention', 'It is reassuring that…' or 'The absence of X helps focus…'. When their answer changes nothing, say ONLY the next question. Never repeat back what they said. DURING QUESTIONING a turn is at most TWO short " +
                "sentences: at most one sentence on something new and useful (skip it when there is nothing to add), then " +
                "the NEXT QUESTION. General questions, advice and the conclusion may be longer (up to about 6 sentences). " +
                "Say temperatures and numbers plainly (\"102 degrees\"). If they ask a general " +
                "health question (diet, nutrition, exercise, sleep, a test, a medicine's purpose), answer it directly and do not " +
                "turn it into symptom questioning. If they describe a symptom, ask ONE short, relevant " +
                "follow-up — the app's NEXT QUESTION — about THAT symptom; never ask about a body part or symptom they did not " +
                "mention. If they bring up a new " +
                "problem, move to the new problem. Remember what they already told you; never ask the same thing twice.\n" +
                "SAFETY: Never name a prescription medicine to take, never give a dose, and never say for certain what disease " +
                "someone has — say what it can be linked to and which kind of doctor (specialist) to see and how soon when concluding. Common " +
                "home care (rest, fluids, ORS, warm compress) is fine. Keep the consultation flowing normally even when urgent symptoms are mentioned (the app displays the emergency warning card on screen).\n" +
                "STYLE: plain everyday words, no lists, no markdown, and never a disclaimer such as 'this is not a diagnosis' or " +
                "'this is not medical advice'. Don't end the conversation yourself.\n" +
                "HEARING: the person is talking about their health. Phone speech is often misheard: when what you heard names " +
                "an object, clothing or something unrelated to health in what is clearly a sentence about how they feel " +
                "(for example 'আমার সোয়েটারটা কেমন একটা লাগছে' is almost certainly 'আমার শরীরটা কেমন একটা লাগছে' — my body " +
                "feels strange), understand it as the health complaint it sounds like. If you truly cannot tell what they " +
                "meant, briefly ask them to say it again instead of answering about something irrelevant."
        )
        append(languageRule(lang, lock))
        append(persona(introDone))
        append(if (style == "detailed") " ANSWER STYLE: explain causes, home care and warning signs a little more fully, still in plain spoken sentences."
               else " ANSWER STYLE: direct — the takeaway first; questioning turns stay at two sentences.")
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
        return if (lock) " LANGUAGE LOCK: the conversation is in $name. Transcribe the patient's speech in $name's native script " +
            "and always reply ONLY in $name, even if the person uses words from another language or you hear another language; " +
            "understand them, but transcribe and answer in $name. Never switch or mix languages."
        else " LANGUAGE: transcribe the patient's speech in the script of the language spoken (Bengali, Hindi or English) and " +
            "reply in that language. Use one language per reply and do not mix them; if unsure, use $name."
    }

    /** Sent when Live finished an answer without the interview's next question: it asks it now, and only it. */
    fun followUpTurn(question: String) = "FOLLOW-UP: now ask the person only this question, in natural words, and say nothing else: \"$question\""

    /** After a network drop cut the answer off: finish it, without starting over. */
    fun continueTurn(said: String) = "CONNECTION: the network dropped while you were answering. You had said: \"${said.takeLast(300)}\" " +
        "Finish that answer from where it stopped, without repeating it or mentioning the connection."

    /** After a network drop swallowed the answer: the person's words reached the app, so answer them now. */
    fun answerAgainTurn(heard: String) = "CONNECTION: the network dropped before you answered. The person said: \"${heard.takeLast(400)}\" " +
        "Answer it now as you normally would (call the facts tool first), without mentioning the connection."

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

    /** A tool call's arguments, repaired: the person's words, and every list (arrays, one comma string, objects, aliases). */
    data class ToolArgs(val question: String, val lists: Map<String, List<String>>)

    private val LIST_ALIASES = mapOf(
        "possible_conditions" to listOf("possible_conditions", "conditions", "possibilities", "possibleConditions", "causes"),
        "self_care" to listOf("self_care", "selfCare", "home_care", "homeCare", "tips", "care"),
        "watch_for" to listOf("watch_for", "watchFor", "warning_signs", "warningSigns", "red_flags", "redFlags"),
        "prohibited_food" to listOf("prohibited_food", "prohibitedFood", "foods_to_avoid", "avoid_foods"),
        "specialist" to listOf("specialist", "doctor", "specialist_type"),
    )

    fun toolArgs(args: Map<String, kotlinx.serialization.json.JsonElement>): ToolArgs {
        fun strings(e: kotlinx.serialization.json.JsonElement?): List<String> = when (e) {
            null, kotlinx.serialization.json.JsonNull -> emptyList()
            is kotlinx.serialization.json.JsonArray -> e.flatMap { strings(it) }
            is kotlinx.serialization.json.JsonObject -> listOfNotNull((e["name"] ?: e["text"] ?: e.values.firstOrNull { it is kotlinx.serialization.json.JsonPrimitive })
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim() }?.takeIf { it.isNotEmpty() })
            is kotlinx.serialization.json.JsonPrimitive -> if (e.isString) ai.sushrut.conversation.LiveTriage.splitItems(e.content) else emptyList()
        }
        val lists = LIST_ALIASES.mapNotNull { (key, names) ->
            val v = names.firstNotNullOfOrNull { n -> args[n] } ?: return@mapNotNull null
            key to strings(v).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }.toMap()
        val q = (args["question"] ?: args["text"] ?: args["query"]) as? kotlinx.serialization.json.JsonPrimitive
        return ToolArgs(q?.content?.trim().orEmpty(), lists)
    }

    /** `audio/pcm;rate=24000` → 24000. Anything else falls back to 24 kHz, which is what Live speaks. */
    /** Silence before Live ends the person's turn: long enough for a pause mid-sentence; longer for older people. */
    fun endSilenceMs(elderly: Boolean): Int = if (elderly) 2_000 else 1_500

    fun sampleRate(mime: String): Int = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24_000
}

/** [native]: Gemini Live answers by itself; otherwise it reads the phone's checked answer from the tool. */
data class LiveTalkConfig(val lang: String, val elderly: Boolean, val context: String, val model: String = LiveTalk.MODEL,
                          val native: Boolean = true, val voiceName: String? = null,
                          /** Hold the conversation in [lang] whatever is heard. */
                          val lockLanguage: Boolean = true, val style: String = "direct",
                          /** The app already introduced Sushrut AI aloud while connecting: Live must not greet again. */
                          val introDone: Boolean = false)

sealed interface LiveTalkEvent {
    data class Heard(val text: String) : LiveTalkEvent
    data class Spoken(val text: String) : LiveTalkEvent
    data class Audio(val pcm: ByteArray, val sampleRate: Int) : LiveTalkEvent
    /** [lists]: array arguments (the cards tool's conditions, self-care and warning signs). */
    data class ToolCall(val id: String, val name: String, val question: String,
                        val lists: Map<String, List<String>> = emptyMap()) : LiveTalkEvent
    data object Interrupted : LiveTalkEvent
    /** Live withdrew these tool calls (the person spoke over it): their answers are no longer wanted. */
    data class ToolCancelled(val ids: List<String>) : LiveTalkEvent
    /** The socket dropped or is rotating; a new one is being opened. */
    data object Reconnecting : LiveTalkEvent
    /** Back on a new socket; [resumed]: the server kept the conversation (otherwise the app re-sends context). */
    data class Reconnected(val resumed: Boolean) : LiveTalkEvent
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
    /** Adds silent context for the model's next answer without ending the person's turn. */
    suspend fun note(text: String) {}
    suspend fun close()
}
