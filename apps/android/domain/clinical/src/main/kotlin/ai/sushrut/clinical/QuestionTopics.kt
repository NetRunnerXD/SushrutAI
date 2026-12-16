package ai.sushrut.clinical

/**
 * What a follow-up question asks about, as topics ("rash", "stiff neck", "worsening"…), in English, Bengali and Hindi.
 *
 * Two uses, for every symptom alike:
 * - a question whose topics were all asked about already (in any earlier question) is not asked again;
 * - an answer that confirms a warning-sign topic of the question it answers is a warning sign the person has.
 * Mirrors services/api/app/clinical/question_topics.py.
 */
object QuestionTopics {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

    /** topic → words that ask about it (question side) or report it (answer side). */
    val TOPICS: List<Pair<String, Regex>> = listOf(
        "rash" to rx("\\brash|red spots|\\bspots\\b|র‍্যাশ|র্যাশ|লাল দাগ|দানা|दाने|धब्बे|चकत्ते"),
        "bleeding" to rx("bleed|\\bgums?\\b|nose ?bleed|মাড়ি|নাক থেকে রক্ত|রক্তপাত|রক্ত পড়|मसूड़|नाक से खून|खून आ"),
        "stiff neck" to rx("stiff neck|neck stiff|ঘাড় শক্ত|গলা শক্ত|गर्दन में अकड़|गर्दन अकड़"),
        "sudden severe headache" to rx("severe headache|worst headache|sudden(?:ly)?|thunderclap|খুব মাথাব্যথা|হঠাৎ|तेज़ सिरदर्द|तेज सिरदर्द|अचानक"),
        "vision change" to rx("vision|blurr|double|দেখতে|ঝাপসা|দুটো দেখ|धुंधला|दो-दो|दिखाई"),
        "one-sided weakness or numbness" to rx("numb|one side|slurred|face droop|অবশ|এক পাশ|সুন্ন|सुन्न|एक तरफ|लड़खड़"),
        "confusion or drowsiness" to rx("confus|drowsy|unusually sleepy|বিভ্রান্ত|ঘোর|झपकी|भ्रम|बेहोशी जैसा"),
        "fainting" to rx("faint|passed out|pass out|black(?:ed)? out|অজ্ঞান|বেহুঁশ|बेहोश"),
        "chest pain" to rx("chest pain|chest tight|বুকে ব্যথা|বুক ব্যথা|सीने में दर्द|छाती में दर्द"),
        "breathlessness" to rx("breath|শ্বাস|সাঁস|सांस|साँस"),
        "weight loss" to rx("weight|ওজন|वज़न|वजन"),
        "vomiting blood" to rx("vomit(?:ed|ing)? blood|blood in (?:your |the )?vomit|রক্তবমি|রক্ত বমি|खून की उल्टी|उल्टी में खून"),
        "black or bloody stool" to rx("black stool|blood in (?:your |the )?stool|কালো পায়খানা|মলে রক্ত|काला मल|मल में खून"),
        "worsening" to rx("getting worse|worsening|steadily worse|\\bworse\\b|বাড়ছে|খারাপ হচ্ছে|बढ़ रहा|बढ़ती|बिगड़"),
        "high fever" to rx("high fever|very high|খুব জ্বর|তেজ জ্বর|तेज़ बुखार|तेज बुखार"),
        "measured temperature" to rx("thermometer|থার্মোমিটার|थर्मामीटर"),
        "severe abdominal pain" to rx("severe (?:abdominal|stomach|belly) pain|পেটে প্রচণ্ড ব্যথা|पेट में तेज़ दर्द"),
        "dehydration" to rx("urine|passing less|dry mouth|প্রস্রাব|पेशाब"),
        "seizure" to rx("seizure|fit\\b|convuls|খিঁচুনি|दौरा|झटके"),
    )

    /** Topics a question asks about repeatedly for different symptoms (worse for the cough is not worse for the head). */
    private val PER_SYMPTOM = setOf("worsening")

    fun of(text: String): Set<String> = TOPICS.filter { it.second.containsMatchIn(text) }.map { it.first }.toSet()

    /** True when every topic of [question] was asked about already (a question with no topics never is). */
    fun covered(question: String, asked: Set<String>): Boolean {
        val t = of(question)
        if (t.isEmpty()) return false
        if (t.size == 1 && t.first() in PER_SYMPTOM) return false
        return asked.containsAll(t)
    }

    private val SENTENCE = Regex("[.;!?।]+|\\s+(?:but|though|although|however|তবে|কিন্তু|लेकिन|पर)\\s+", RegexOption.IGNORE_CASE)
    private val LIST = Regex("[,]+|\\s+(?:and|or|আর|বা|और|या)\\s+", RegexOption.IGNORE_CASE)
    private val AFFIRM = rx("\\b(?:i (?:do |did )?(?:have|get|feel|felt|had|notice)|there is|there was|it does|it did)\\b|আছে|हो रहा|होता")
    private val CLAUSE = Regex("[,.;!?।]+|\\s+(?:but|and|though|although|however|তবে|কিন্তু|আর|लेकिन|पर|और)\\s+", RegexOption.IGNORE_CASE)
    private val NEG = rx("\\b(?:no|not|never|nothing|none|nope|neither|nor|without|dont|didnt|doesnt|havent|hasnt|isnt|wasnt|cant|wont|arent)\\b|n't\\b|নেই|নাই|হয়নি|হয় নি|করিনি|না(?![\\u0980-\\u09FF])|নি(?![\\u0980-\\u09FF])|नहीं|नही|ना(?![\\u0900-\\u097F])|\\bnahi")
    private val YES = rx("^\\s*(?:yes|yeah|yep|yup|i do|i have|it is|it did|it has|true|হ্যাঁ|হাঁ|হুম|হ্যা|हाँ|हां|जी हाँ|हा(?![\\u0900-\\u097F]))")

    /**
     * Topics of [question] that [answer] confirms. A clause naming a topic without a negation confirms that topic;
     * a bare "yes" confirms the question's only topic (a "yes" to a list of several signs says too little).
     */
    fun confirmed(question: String, answer: String): Set<String> {
        val asked = of(question)
        if (asked.isEmpty()) return emptySet()
        val out = mutableSetOf<String>()
        // A denial covers the rest of its list: "not experiencing chest pain, fast heartbeat, or shortness of breath"
        for (sentence in answer.split(SENTENCE)) {
            var denying = false
            for (c in sentence.split(LIST).map { it.trim() }.filter { it.isNotEmpty() }) {
                val neg = NEG.containsMatchIn(c)
                if (neg) denying = true else if (YES.containsMatchIn(c) || AFFIRM.containsMatchIn(c)) denying = false
                val named = of(c).filter { it in asked }
                if (named.isNotEmpty()) { if (!neg && !denying) out += named; continue }
                if (asked.size == 1 && YES.containsMatchIn(c) && !neg) out += asked
            }
        }
        return out
    }

    /** Plain words for a confirmed warning sign, in the conversation's language. */
    fun label(topic: String, lang: String): String = when (lang) {
        "bn" -> mapOf("rash" to "শরীরে লাল দাগ", "bleeding" to "রক্তপাত", "stiff neck" to "ঘাড় শক্ত হওয়া",
            "sudden severe headache" to "হঠাৎ তীব্র মাথাব্যথা", "vision change" to "চোখে দেখার সমস্যা",
            "one-sided weakness or numbness" to "এক পাশে দুর্বলতা বা অবশ ভাব", "confusion or drowsiness" to "বিভ্রান্তি বা ঝিমুনি",
            "fainting" to "অজ্ঞান হওয়া", "chest pain" to "বুকে ব্যথা", "breathlessness" to "শ্বাসকষ্ট", "weight loss" to "ওজন কমে যাওয়া",
            "vomiting blood" to "রক্তবমি", "black or bloody stool" to "কালো বা রক্তমাখা পায়খানা", "worsening" to "ক্রমশ বেড়ে চলা",
            "high fever" to "খুব বেশি জ্বর", "severe abdominal pain" to "পেটে তীব্র ব্যথা", "dehydration" to "জলশূন্যতা",
            "seizure" to "খিঁচুনি")[topic]
        "hi" -> mapOf("rash" to "शरीर पर दाने", "bleeding" to "खून आना", "stiff neck" to "गर्दन में अकड़न",
            "sudden severe headache" to "अचानक तेज़ सिरदर्द", "vision change" to "देखने में दिक्कत",
            "one-sided weakness or numbness" to "एक तरफ कमज़ोरी या सुन्नपन", "confusion or drowsiness" to "भ्रम या सुस्ती",
            "fainting" to "बेहोशी", "chest pain" to "सीने में दर्द", "breathlessness" to "सांस फूलना", "weight loss" to "वज़न घटना",
            "vomiting blood" to "खून की उल्टी", "black or bloody stool" to "काला या खूनी मल", "worsening" to "लगातार बिगड़ना",
            "high fever" to "बहुत तेज़ बुखार", "severe abdominal pain" to "पेट में तेज़ दर्द", "dehydration" to "पानी की कमी",
            "seizure" to "दौरा")[topic]
        else -> mapOf("worsening" to "getting steadily worse", "high fever" to "a fever this high")[topic]
    } ?: topic

    /** One sentence telling the person the warning signs they confirmed need a doctor today. */
    fun warningLine(topics: List<String>, lang: String): String {
        val list = topics.joinToString(", ") { label(it, lang) }
        return when (lang) {
            "bn" -> "$list একটি সতর্কতার লক্ষণ, তাই আজই একজন ডাক্তার দেখান।"
            "hi" -> "$list एक चेतावनी का संकेत है, इसलिए आज ही डॉक्टर को दिखाएँ।"
            else -> "${list.replaceFirstChar { it.uppercase() }} is a warning sign, so please see a doctor today."
        }
    }
}
