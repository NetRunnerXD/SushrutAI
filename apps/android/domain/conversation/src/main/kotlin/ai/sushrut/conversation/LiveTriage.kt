package ai.sushrut.conversation

/**
 * Gemini Live without trusting its tool calls. The phone works out each exchange's cards and the one next question
 * itself — from the live transcripts and the same consultation engine as typed chat — so a model that skips or
 * garbles the cards tool still leaves the right cards, and the follow-up is always the interview's question.
 */
object LiveTriage {
    data class Lists(val conditions: List<String> = emptyList(), val selfCare: List<String> = emptyList(),
                     val watchFor: List<String> = emptyList()) {
        val isEmpty: Boolean get() = conditions.isEmpty() && selfCare.isEmpty() && watchFor.isEmpty()
    }

    /** What the phone decided for one live turn: the next question, the cards to show now, and the context note. */
    data class Turn(val question: String?, val cards: TurnCards, val note: String, val emergency: Boolean)

    // Common conditions a spoken answer names ("this can be linked to a migraine or tension headache")
    private val KNOWN = listOf(
        "tension headache", "migraine", "sinusitis", "common cold", "viral fever", "flu", "influenza", "dengue", "malaria",
        "typhoid", "covid-19", "throat infection", "tonsillitis", "pharyngitis", "bronchitis", "pneumonia", "asthma",
        "allergic rhinitis", "allergy", "acid reflux", "gastritis", "acidity", "gerd", "indigestion", "food poisoning",
        "gastroenteritis", "irritable bowel syndrome", "constipation", "urinary tract infection", "uti", "kidney stone",
        "dehydration", "anaemia", "anemia", "low blood pressure", "high blood pressure", "hypertension", "diabetes",
        "low blood sugar", "thyroid", "hypothyroidism", "vitamin d deficiency", "vitamin b12 deficiency", "vertigo",
        "inner ear problem", "muscle strain", "sprain", "arthritis", "osteoarthritis", "gout", "sciatica", "slipped disc",
        "eye strain", "conjunctivitis", "ear infection", "skin allergy", "eczema", "fungal infection", "anxiety", "stress",
        "depression", "insomnia", "heat exhaustion", "jaundice", "hepatitis", "piles", "period pain", "pcos", "pcod",
    )
    private val LINKED = Regex("\\b(?:linked to|caused by|due to|could be|may be|might be|can be|sounds like|suggests?|such as|like)\\s+(?:an?\\s+|the\\s+)?([^.!?;:]{3,80})",
        RegexOption.IGNORE_CASE)
    private val CARE = Regex("\\b(rest|drink|fluids?|water|ors|warm|cold compress|ice|steam|gargle|salt water|sleep|avoid|elevate|light meals?|" +
        "small meals?|hydrated|stretch|posture|screen|dark room|wash|keep (?:it|the area) clean)\\b|বিশ্রাম|জল|পানি|आराम|पानी", RegexOption.IGNORE_CASE)
    private val WATCH = Regex("\\b(if (?:you|it|the|there|your)[^.!?]{0,60}(?:worse|severe|faint|vomit|blood|confus|stiff neck|high fever|" +
        "doesn'?t (?:go|get|improve)|persist|spread|numb|weak)|warning signs?|go to (?:a |the )?hospital|emergency|call 10[28]|call 112)",
        RegexOption.IGNORE_CASE)
    private val DOCTORISH = Regex("\\b(doctor|specialist|physician|neurologist|cardiologist|test|scan|x-ray|mri)\\b", RegexOption.IGNORE_CASE)

    private fun sentences(text: String) = text.split(Regex("(?<=[.!?।])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }

    /** The cards a spoken answer implies: conditions it names, home-care steps and warning signs it gives. */
    fun fromTranscript(spoken: String): Lists {
        val text = spoken.trim()
        if (text.isEmpty()) return Lists()
        val low = text.lowercase()
        val found = LinkedHashSet<String>()
        KNOWN.forEach { k -> if (Regex("(?<![\\p{L}])" + Regex.escape(k) + "(?![\\p{L}])").containsMatchIn(low)) found += k }
        LINKED.findAll(text).forEach { m ->
            splitItems(m.groupValues[1].replace(Regex("\\s+(?:or|and|,)\\s+"), ", ")).forEach { item ->
                val k = item.lowercase().trim()
                KNOWN.firstOrNull { it == k || (k.endsWith(it) && k.length - it.length <= 6) }?.let { found += it }
            }
        }
        // "flu" inside "influenza", "anemia" next to "anaemia": keep the longer, first spelling
        val conditions = found.filterNot { c -> found.any { o -> o != c && o.contains(c) } }
            .filterNot { it == "anemia" && "anaemia" in found }
            .sortedBy { low.indexOf(it).let { i -> if (i < 0) Int.MAX_VALUE else i } }.take(4).map(::title)
        val all = sentences(text).filter { !it.endsWith("?") && !it.endsWith("?") }
        val watch = all.filter { WATCH.containsMatchIn(it) }.take(3).map { it.trimEnd('.', ' ').take(140) }
        val care = all.filter { CARE.containsMatchIn(it) && !WATCH.containsMatchIn(it) && !DOCTORISH.containsMatchIn(it) }
            .take(4).map { it.trimEnd('.', ' ').take(140) }
        return Lists(conditions, care, watch)
    }

    /** The model's lists where it gave them, the transcript's where it didn't. */
    fun merge(tool: Lists?, fallback: Lists): Lists = Lists(
        tool?.conditions?.ifEmpty { null } ?: fallback.conditions,
        tool?.selfCare?.ifEmpty { null } ?: fallback.selfCare,
        tool?.watchFor?.ifEmpty { null } ?: fallback.watchFor,
    )

    /**
     * A list argument the model sent as one string ("rest, fluids" or "1. rest\n2. fluids") instead of an array:
     * split into items rather than dropped.
     */
    fun splitItems(raw: String): List<String> = raw.split(Regex("\\n|;|•|·|,(?![^()]*\\))|\\s+-\\s+"))
        .map { it.trim().removePrefix("-").replace(Regex("^\\d+[.)]\\s*"), "").trim().trim('"', '\'', '.', ' ') }
        .filter { it.length >= 2 }.distinct()

    /** The phone's decisions for what the person just said in a live talk (no AI model). */
    fun turn(p: ConsultationEngine.Prepared, previous: TurnCards?, style: String = "direct"): Turn {
        val cards = ConsultationEngine.early(p, previous)
        val req = p.aiRequest(style)
        val asked = p.input.history.filter { it.role == "assistant" }.mapNotNull { it.cards?.question?.text }.distinct().takeLast(8)
        val q = if (req.facts.allowFollowUpQuestion) req.facts.nextQuestion?.takeIf { n -> asked.none { same(it, n) } } else null
        return Turn(q, cards, contextNote(req.facts.copy(nextQuestion = q), asked, req.symptomatic), p.safety.escalateNow)
    }

    /**
     * A silent update for the live model (sent without ending the person's turn): where the consultation stands, what
     * is already known and asked, and the one question to end its next answer with.
     */
    fun contextNote(f: DeviceFacts, asked: List<String>, symptomatic: Boolean): String = buildString {
        appendLine("APP CONTEXT — a silent update from the app. Do not reply to this message and do not read it aloud.")
        if (f.symptoms.isNotEmpty()) appendLine("Current complaint (stay on it): ${f.symptoms.joinToString()}.")
        if (asked.isNotEmpty()) appendLine("Already asked and answered — never ask these again: ${asked.joinToString(" | ") { "\"$it\"" }}.")
        if (f.allowDiagnosisAndCards && (f.doctor != null || f.tests.isNotEmpty())) {
            if (f.routingAlreadySaid) appendLine("The doctor and tests were already told; do not mention them again unless asked.")
            else appendLine("Doctor to tell, exactly as given: ${f.doctor ?: "-"}${f.timing?.let { " ($it)" } ?: ""}" +
                (if (f.tests.isNotEmpty()) "; tests: ${f.tests.joinToString()}" else "") + ".")
        } else if (f.phase == ConsultationPhase.QUESTIONING) {
            appendLine("DIAGNOSTIC QUESTIONING PHASE (question ${f.questionsAsked + 1} of at most ${f.maxQuestions - 1}): Do NOT mention possible diseases, doctors, tests, or prohibited foods yet.")
            appendLine(Prompts.RELEVANCE_RULE.removePrefix("- "))
        }
        f.warning?.let { appendLine("WARNING SIGN just confirmed: start by telling the person plainly, in one sentence: \"$it\"") }
        when {
            f.phase == ConsultationPhase.CONCLUDED || f.phase == ConsultationPhase.POST_CONCLUSION ->
                appendLine("Diagnostic conclusion already reached: answer directly and ask NO questions.")
            !symptomatic -> appendLine("This is a general question: answer it and ask nothing about symptoms.")
            f.nextQuestion != null -> appendLine("End your answer with exactly this one question, in natural words, and ask no other: \"${f.nextQuestion}\"")
            f.phase == ConsultationPhase.QUESTIONING -> appendLine("Ask ONE focused, high-value question strictly relevant to the patient's symptoms to rule out competing causes. Never ask generic filler questions, and do NOT mention diseases, doctors, tests, or foods yet.")
            else -> appendLine("Ask no new symptom question; offer one helpful next step instead.")
        }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    private fun same(a: String, b: String) = norm(a) == norm(b)
    private fun title(s: String) = if (s.length <= 4) s.uppercase() else s.replaceFirstChar { it.uppercase() }
}

/** Which cards are news: each card shows on the turn it first appears or materially changes, never again after. */
object CardDiff {
    private val RANK = mapOf("routine" to 0, "soon" to 1, "priority" to 2, "urgent" to 3, "emergency" to 4)

    /** Everything known before a turn: the latest of each card from all earlier turns. */
    fun board(prev: TurnCards?, next: TurnCards?): TurnCards? {
        if (next == null) return prev
        if (prev == null) return next
        return prev.copy(
            emergency = next.emergency,
            symptoms = (prev.symptoms + next.symptoms).reversed().distinctBy { it.name }.reversed(),
            conditions = next.conditions.ifEmpty { prev.conditions },
            doctor = next.doctor ?: prev.doctor,
            tests = next.tests.ifEmpty { prev.tests },
            carePlan = next.carePlan.ifEmpty { prev.carePlan },
            selfCare = next.selfCare.ifEmpty { prev.selfCare },
            watchFor = next.watchFor.ifEmpty { prev.watchFor },
            prohibitedFood = next.prohibitedFood.ifEmpty { prev.prohibitedFood },
        )
    }

    /** A doctor worth showing again: another specialist or level, or more urgent than before. */
    fun doctorNews(now: DoctorCard?, before: DoctorCard?): Boolean {
        if (now == null) return false
        if (before == null) return true
        if (now.doctorTitle.ifBlank { now.title } != before.doctorTitle.ifBlank { before.title } || now.tier != before.tier) return true
        return (RANK[now.urgency] ?: 0) > (RANK[before.urgency] ?: 0)
    }

    /** Tests worth showing again: a test that wasn't suggested before. */
    fun testsNews(now: List<TestDto>, before: List<TestDto>): Boolean =
        now.isNotEmpty() && !before.map { it.name }.toSet().containsAll(now.map { it.name })

    /** True when [now]'s card of this kind replaces one shown earlier (shown with a soft "Updated" mark). */
    fun isUpdate(now: TurnCards, before: TurnCards?, doctor: Boolean): Boolean =
        if (doctor) before?.doctor != null && doctorNews(now.doctor, before.doctor) else before?.tests?.isNotEmpty() == true && testsNews(now.tests, before.tests)
}
