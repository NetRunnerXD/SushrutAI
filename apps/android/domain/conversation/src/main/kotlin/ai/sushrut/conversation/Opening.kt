package ai.sushrut.conversation

/**
 * The start of a consultation when the person hasn't named a symptom yet ("I'm not feeling well", "something is wrong
 * with me", "my mother isn't well"). Instead of jumping into clinical questions about nothing, the app asks what is
 * troubling them most and offers topics to tap. These opening turns don't use the question budget (Settings →
 * Diagnose); the count starts once there is a complaint, or once a short body-system check begins.
 */
object Opening {

    /** What this turn does in the opening. */
    enum class Step {
        /** "What's troubling you most?" with topic chips. */
        TOPIC,
        /** They said no to the topic question: a gentle second ask, chips again. */
        RETRY,
        /** They tapped "Pain": where is it? */
        PAIN_WHERE,
        /** They tapped "Something else": tell me in your own words. */
        DESCRIBE,
        /** Nothing is bothering them after all: no question, just an open door. */
        REST,
    }

    /** How the interview continues once the opening hands over (kept in [EngineState.openingTopic]). */
    const val TOPIC_SWEEP = "sweep"            // still vague: a short body-system check (fever, pain, appetite/sleep, mood)
    const val TOPIC_SLEEP_MOOD = "sleep_mood"  // sleep or mood: the lexicon has no symptom for it, so the interview asks
    const val TOPIC_DESCRIBED = "described"    // they described it in their own words

    private val VAGUE = Regex(
        "(?i)\\bnot\\s+(?:been\\s+)?feeling\\s+(?:well|good|great|ok|okay|myself|right|normal)|" +
            "\\b(?:don'?t|do\\s+not)\\s+feel\\s+(?:well|good|right|ok|okay|normal|myself)|" +
            "\\bfeel(?:ing|s)?\\s+(?:unwell|off|sick|bad|awful|terrible|weird|strange|funny|ill|not\\s+right|not\\s+good)|" +
            "\\bunwell\\b|\\bnot\\s+well\\b|\\bisn'?t\\s+(?:feeling\\s+)?well|\\bi'?m\\s+(?:sick|ill)\\b|\\bi\\s+am\\s+(?:sick|ill)\\b|" +
            "\\bsomething(?:'s|\\s+is)?\\s+(?:wrong|off|not\\s+right)\\s+with\\s+(?:me|my\\s+(?:body|health)|him|her|them)|" +
            "\\b(?:my\\s+)?body\\s+(?:feels|is\\s+feeling|is)\\s+(?:strange|weird|off|heavy|not\\s+right)|" +
            "\\bunder\\s+the\\s+weather|\\bhealth\\s+(?:is\\s+)?(?:not\\s+good|bad)|\\bneed\\s+(?:some\\s+)?(?:medical\\s+)?help\\b|" +
            "\\btab(?:i|ee)y(?:a|e)t\\s+(?:th(?:ee|i)k\\s+nahi|kharab|bigad)|\\b(?:accha|achha|theek|thik)\\s+nahi\\s+lag|" +
            "\\bshorir\\s+(?:bhalo\\s+(?:nei|lagche\\s+na)|kharap)|\\bbhalo\\s+lagche\\s+na|" +
            "तबीयत\\s*(?:ठीक\\s*नहीं|ख़?राब|बिगड़)|(?:ठीक|अच्छा)\\s*नहीं\\s*लग\\s*रहा|कुछ\\s*गड़बड़|" +
            "শরীর(?:টা)?\\s*(?:ভালো\\s*(?:নেই|লাগছে\\s*না)|খারাপ)|" +
            // "আমার শরীরটা যেন কেমন একটা করছে / লাগছে": my body feels strange
            "শরীর(?:টা)?\\s*(?:যেন\\s*)?(?:কেমন\\s*)?(?:যেন\\s*)?(?:একটা|একরকম)?\\s*(?:লাগছে|করছে)|শরীর(?:টা)?\\s*ম্যাজম্যাজ|ভালো\\s*লাগছে\\s*না|অসুস্থ\\s*(?:লাগছে|বোধ)",
    )

    /** An answer that is itself vague: they can't point to anything in particular. */
    private val STILL_VAGUE = Regex(
        "(?i)\\b(?:not\\s+sure|don'?t\\s+know|no\\s+idea|everything|all\\s+over|just\\s+(?:feel|feeling|unwell|weak|bad|off)|" +
            "in\\s+general|generally|whole\\s+body|can'?t\\s+(?:say|explain|describe))\\b|" +
            "पता\\s*नहीं|मालूम\\s*नहीं|सब\\s*कुछ|पूरे\\s*शरीर|ঠিক\\s*জানি\\s*না|জানি\\s*না|সব\\s*কিছু|পুরো\\s*শরীর",
    )

    /** A whole answer that says nothing is wrong ("no", "nothing really", "I'm fine"). */
    private val NOTHING = Regex(
        "(?i)^(?:\\s*(?:no|nope|nah|na|nothing|thanks?|really|not\\s+really|i'?m\\s+(?:fine|ok|okay|good)|" +
            "না|নাহ|কিছু\\s*না|কিছু\\s*নেই|ঠিক\\s*আছি|नहीं|कुछ\\s*नहीं|ठीक\\s*हूँ|ठीक\\s*हूं)[\\s.!,]*)+$",
    )

    private val PAIN_CHIP = Regex("(?i)^\\s*(?:pain|ব্যথা|दर्द)\\s*[.!]?\\s*$")
    private val OTHER_CHIP = Regex("(?i)^\\s*(?:something\\s+else|অন্য\\s*কিছু|कुछ\\s*और)\\s*[.!]?\\s*$")
    private val SLEEP_MOOD = Regex(
        "(?i)\\bsleep\\s+or\\s+mood\\b|\\b(?:can'?t|cannot|unable\\s+to|trouble|difficulty)\\s+(?:to\\s+)?sleep|\\binsomnia\\b|" +
            "\\bfeel(?:ing)?\\s+(?:low|down|sad|anxious|worried|stressed)|\\blow\\s+mood\\b|\\banxi(?:ety|ous)\\b|\\bstress(?:ed)?\\b|\\bdepress|" +
            "ঘুম\\s*বা\\s*মন|ঘুম\\s*হচ্ছে\\s*না|মন\\s*খারাপ|দুশ্চিন্তা|নींद|नींद\\s*या\\s*मन|नींद\\s*नहीं|उदास|तनाव|चिंता",
    )

    /**
     * Vague and nothing more: "I'm not feeling well (since yesterday)". A message that goes on to describe things in its
     * own words ("…unusually thirsty and urinating a lot, is something wrong with me?") is a complaint, not an opener.
     */
    fun isVague(text: String): Boolean {
        if (!VAGUE.containsMatchIn(text)) return false
        val rest = VAGUE.replace(text, " ")
        val content = Regex("[\\p{L}\\p{M}']+").findAll(rest).map { it.value.lowercase() }
            .filter { it.length >= 4 && it !in FILLER }.count()
        return content <= 2
    }

    private val FILLER = setOf("since", "today", "yesterday", "morning", "night", "evening", "days", "week", "weeks", "from",
        "really", "very", "much", "little", "just", "doctor", "please", "help", "what", "should", "think", "feel",
        "feeling", "mother", "father", "wife", "husband", "daughter", "child", "baby", "grandmother", "grandfather",
        "আমার", "থেকে", "मेरी", "मेरा", "लगता")
    fun isStillVague(text: String): Boolean = STILL_VAGUE.containsMatchIn(text) || VAGUE.containsMatchIn(text)
    fun isNothing(text: String): Boolean = NOTHING.matches(text.trim())
    fun isPainChip(text: String) = PAIN_CHIP.matches(text)
    fun isOtherChip(text: String) = OTHER_CHIP.matches(text)
    fun isSleepMood(text: String) = SLEEP_MOOD.containsMatchIn(text)

    private fun pick(lang: String, en: String, bn: String, hi: String) = when (lang) { "bn" -> bn; "hi" -> hi; else -> en }

    /** The words of the step: an acknowledgement and (except [Step.REST]) its one question. */
    fun reply(step: Step, lang: String, thirdParty: Boolean): Pair<String, String?> = when (step) {
        Step.TOPIC -> if (thirdParty) pick(lang,
            "I'm sorry to hear they're not well.", "শুনে খারাপ লাগল যে উনি ভালো নেই।", "यह सुनकर दुख हुआ कि उनकी तबीयत ठीक नहीं है।") to
            pick(lang, "What seems to be troubling them most right now?", "এখন ওনাকে সবচেয়ে বেশি কী কষ্ট দিচ্ছে?",
                "अभी उन्हें सबसे ज़्यादा क्या परेशानी हो रही है?")
        else pick(lang, "I'm sorry you're not feeling well.", "শুনে খারাপ লাগল যে আপনি ভালো নেই।", "यह सुनकर दुख हुआ कि आपकी तबीयत ठीक नहीं है।") to
            pick(lang, "What's troubling you most right now?", "এখন আপনাকে সবচেয়ে বেশি কী কষ্ট দিচ্ছে?",
                "अभी आपको सबसे ज़्यादा क्या परेशानी हो रही है?")
        Step.RETRY -> pick(lang, "That's okay.", "ঠিক আছে।", "कोई बात नहीं।") to
            pick(lang, "Is anything bothering you, even something small — like a pain, a fever, or poor sleep?",
                "ছোটখাটো কিছু হলেও কি কোনো অসুবিধা হচ্ছে — যেমন ব্যথা, জ্বর বা ঘুমের সমস্যা?",
                "क्या कोई छोटी-सी भी परेशानी है — जैसे दर्द, बुखार या नींद की दिक्कत?")
        Step.PAIN_WHERE -> pick(lang, "Okay.", "ঠিক আছে।", "ठीक है।") to
            pick(lang, "Where is the pain?", "ব্যথাটা কোথায়?", "दर्द कहाँ है?")
        Step.DESCRIBE -> pick(lang, "Of course.", "অবশ্যই।", "ज़रूर।") to
            pick(lang, "Tell me in your own words what's bothering you.", "নিজের ভাষায় বলুন, কী অসুবিধা হচ্ছে।",
                "अपने शब्दों में बताइए कि क्या परेशानी है।")
        Step.REST -> pick(lang, "Alright, I'm glad nothing is bothering you right now. If anything comes up, just tell me.",
            "ঠিক আছে, এখন কোনো অসুবিধা নেই শুনে ভালো লাগল। কিছু হলে আমাকে জানাবেন।",
            "ठीक है, अच्छा लगा कि अभी कोई परेशानी नहीं है। कुछ भी हो तो मुझे बताइए।") to null
    }

    /** Topics to tap; each one the next turn understands (most are symptoms the extractor knows). */
    fun topicChips(lang: String): List<String> = listOf(
        pick(lang, "Fever", "জ্বর", "बुखार"),
        pick(lang, "Pain", "ব্যথা", "दर्द"),
        pick(lang, "Cough or cold", "কাশি বা সর্দি", "खांसी या ज़ुकाम"),
        pick(lang, "Stomach pain", "পেট ব্যথা", "पेट दर्द"),
        pick(lang, "Dizziness", "মাথা ঘোরা", "चक्कर"),
        pick(lang, "Tiredness", "ক্লান্তি", "थकान"),
        pick(lang, "Sleep or mood", "ঘুম বা মন", "नींद या मन"),
        pick(lang, "Something else", "অন্য কিছু", "कुछ और"),
    )

    fun painChips(lang: String): List<String> = listOf(
        pick(lang, "Headache", "মাথা ব্যথা", "सिरदर्द"),
        pick(lang, "Stomach pain", "পেট ব্যথা", "पेट दर्द"),
        pick(lang, "Back pain", "কোমর ব্যথা", "कमर दर्द"),
        pick(lang, "Joint pain", "গাঁটে ব্যথা", "जोड़ों में दर्द"),
        pick(lang, "Chest pain", "বুকে ব্যথা", "सीने में दर्द"),
        pick(lang, "Body pain", "গা ব্যথা", "बदन दर्द"),
    )

    fun chips(step: Step, lang: String): List<String> = when (step) {
        Step.TOPIC, Step.RETRY -> topicChips(lang)
        Step.PAIN_WHERE -> painChips(lang)
        else -> emptyList()
    }
}
