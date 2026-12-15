package ai.sushrut.clinical

import ai.sushrut.clinical.data.Rx

/** Port of `clinical/subject_context.py::detect_subject_relation` (is the patient asking for someone else?). */
data class Subject(val isThirdParty: Boolean, val relation: String? = null, val isFamily: Boolean = false,
                   val age: Int? = null, val gender: String? = null)

object SubjectContext {
    private val FAMILY = listOf(
        Triple("\\b(?:mother|mom|mummy|maa|ammi|মা|माँ|मम्मी)\\b", "female", "mother"),
        Triple("\\b(?:father|dad|daddy|papa|baba|abbu|বাবা|पापा|पिता)\\b", "male", "father"),
        Triple("\\b(?:son|ছেলে|बेटा)\\b", "male", "son"),
        Triple("\\b(?:daughter|মেয়ে|बेटी)\\b", "female", "daughter"),
        Triple("\\b(?:wife|স্ত্রী|বউ|पत्नी|बीवी)\\b", "female", "wife"),
        Triple("\\b(?:husband|স্বামী|বর|पति)\\b", "male", "husband"),
        Triple("\\b(?:spouse|partner)\\b", null, "spouse"),
        Triple("\\b(?:brother|ভাই|দাদা|भाई)\\b", "male", "brother"),
        Triple("\\b(?:sister|বোন|দিদি|बहन)\\b", "female", "sister"),
        Triple("\\b(?:grandmother|grandma|nani|dadi|ঠাকুমা|দিদা|दादी|नानी)\\b", "female", "grandmother"),
        Triple("\\b(?:grandfather|grandpa|nana|dada|দাদু|ঠাকুরদা|दादा|नाना)\\b", "male", "grandfather"),
        Triple("\\b(?:baby|infant|toddler|kid|child|বাচ্চা|শিশু|बच्चा|बच्चे)\\b", null, "child"),
        Triple("\\b(?:relative|uncle|aunt|cousin|nephew|niece|আত্মীয়|रिश्तेदार)\\b", null, "relative"),
    ).map { Triple(Rx(it.first, true), it.second, it.third) }
    private val NON_FAMILY = listOf(
        Triple("\\b(?:friend|buddy|roommate|বন্ধু|दोस्त)\\b", null, "friend"),
        Triple("\\b(?:colleague|coworker|सहकर्मी)\\b", null, "colleague"),
        Triple("\\b(?:neighbor|neighbour|প্রতিবেশী|पड़ोसी)\\b", null, "neighbor"),
    ).map { Triple(Rx(it.first, true), it.second, it.third) }
    private val CUE = Rx("\\b(?:my|our|for\\s+my|for\\s+a|his|her|their|আমার|मेरा|मेरी|मेरे)\\s+" +
        "(?:mother|mom|mummy|maa|ma|ammi|father|dad|daddy|papa|baba|abbu|son|daughter|wife|husband|spouse|partner|" +
        "brother|sister|grandmother|grandma|nani|dadi|grandfather|grandpa|nana|dada|baby|infant|toddler|kid|child|" +
        "relative|uncle|aunt|cousin|nephew|niece|friend|buddy|roommate|colleague|coworker|neighbor|neighbour|" +
        "মা|বাবা|ছেলে|মেয়ে|স্ত্রী|স্বামী|ভাই|বোন|বন্ধু|বাচ্চা|माँ|पापा|बेटा|बेटी|पत्नी|पति|भाई|बहन|दोस्त|बच्चा)\\b", true)
    private val AGE = Rx("\\b(\\d{1,3})\\s*(?:-?\\s*(?:year|years|yr|yrs|y/o|yo)\\b|\\s*বছর|\\s*साल)|" +
        "\\b(?:age|aged|উমর|বয়স|उम्र)\\s*(?:is|of|:)?\\s*(\\d{1,3})\\b", true)
    private val FEMALE = Rx("\\b(?:female|woman|girl|lady|she|her|মহিলা|মেয়ে|নারী|महिला|लड़की|औरत|स्त्री)\\b")
    private val MALE = Rx("\\b(?:male|man|boy|gentleman|he|him|পুরুষ|ছেলে|पुरुष|लड़का|आदमी)\\b")
    private val OTHER = Rx("\\b(?:non-?binary|other|transgender|অন্যান্য|अन्य)\\b")

    fun parseAge(text: String): Int? {
        AGE.find(text)?.let { m -> (m.group(1) ?: m.group(2))?.asIntOrNull()?.let { if (it in 1..120) return it } }
        val s = text.trim()
        return if (s.isNotEmpty() && s.all { it.isDigit() }) s.asIntOrNull()?.takeIf { it in 1..120 } else null
    }

    fun parseGender(text: String): String? {
        val low = text.lowercase()
        return when {
            FEMALE.containsMatchIn(low) -> "female"
            MALE.containsMatchIn(low) -> "male"
            OTHER.containsMatchIn(low) -> "other"
            else -> null
        }
    }

    fun detect(text: String): Subject {
        val t = text.trim()
        if (t.isEmpty() || !CUE.containsMatchIn(t)) return Subject(false)
        var best: Pair<Int, Pair<Triple<Rx, String?, String>, Boolean>>? = null
        for ((list, fam) in listOf(FAMILY to true, NON_FAMILY to false)) for (rel in list) for (m in rel.first.findAll(t)) {
            if (best == null || m.end() > best.first) best = m.end() to (rel to fam)
        }
        val b = best ?: return Subject(false)
        val (rel, fam) = b.second
        return Subject(true, rel.third, fam, parseAge(t), parseGender(t) ?: rel.second)
    }
}

/** What the app remembers about this patient/consultation (the backend's MemoryContext). */
data class InterviewMemory(
    val answeredTexts: List<String> = emptyList(),
    /** The follow-up questions already asked, as worded (any language): a question they covered is not asked again. */
    val askedTexts: List<String> = emptyList(),
    val activeSymptomNames: List<String> = emptyList(),
    val activeSymptomTriggers: List<String> = emptyList(),
    val activeSymptomsHaveDuration: Boolean = false,
    val activeSymptomsHaveSeverity: Boolean = false,
    val knownMedications: List<String> = emptyList(),
    val knownConditions: List<String> = emptyList(),
    val hasUnidentifiedMeds: Boolean = false,
    val hasDiscrepancies: Boolean = false,
    val profileAge: Boolean = false,
    val profileSex: Boolean = false,
    val profileName: Boolean = false,
    val profileSmoking: Boolean = false,
    /** The patient's own age and sex from the profile, when known: they shape which questions fit. */
    val ageYears: Int? = null,
    val sex: String? = null,
)

data class InterviewGap(
    val key: String, val dimension: String, val priority: Int, val reason: String,
    val en: String, val bn: String, val hi: String,
    val leadEn: String = "", val leadBn: String = "", val leadHi: String = "",
) {
    fun text(lang: String) = when (lang) { "bn" -> "$leadBn$bn"; "hi" -> "$leadHi$hi"; else -> "$leadEn$en" }.trim()
}

data class FollowUpQuestion(val key: String, val dimension: String, val priority: Int, val question: String,
                            val reason: String, val answerType: String)

data class InterviewResult(
    val outcome: String,                       // SUFFICIENT_INFORMATION | ADDITIONAL_INFORMATION_REQUIRED | URGENT_ESCALATION | PATIENT_DECLINED | PATIENT_REQUESTED_PAUSE
    val question: FollowUpQuestion? = null,
    val continuationKey: String? = null,
    val continuationQuestion: String? = null,
    val candidatesRemaining: Int = 0,
)

/**
 * Port of `clinical/interview.py::AdaptiveClinicalInterviewEngine` as a pure function: the caller keeps the
 * set of already-asked question keys (Room) and records [InterviewResult.question] / continuationKey as asked.
 */
object InterviewEngine {
    private val DECLINE = Rx("\\b(?:no more questions|don'?t ask|stop asking|skip this|prefer not to answer|enough questions|just tell me now)\\b|" +
        "আর প্রশ্ন করবেন না|প্রশ্ন চাই না|থাক এখন|বলুন কী করবো", true)
    private val PAUSE = Rx("\\b(?:pause|wait a bit|talk later|hold on|take a break|রুকো|পরে বলবো|একটু থামুন)\\b", true)
    private val WS = Regex("\\s+")
    private val cache = HashMap<String, Rx>()
    private val wordCache = HashMap<String, Regex>()
    private fun has(pattern: String, text: String) = cache.getOrPut(pattern) { Rx(pattern) }.containsMatchIn(text)

    private val CARE_LOOP = listOf(
        listOf("care_loop_meds",
            "Are you currently taking any regular medicines or home remedies for this, so I can check if anything might interact?",
            "আপনি কি এখন এর জন্য কোনো নিয়মিত ওষুধ বা ঘরোয়া টোটকা নিচ্ছেন, যাতে আমি দেখে নিতে পারি কোনো সমস্যা হবে কিনা?",
            "क्या आप अभी इसके लिए कोई नियमित दवा या घरेलू उपाय ले रहे हैं, ताकि मैं देख सकूँ कि कोई परेशानी तो नहीं होगी?"),
        listOf("care_loop_diet",
            "Would you like practical suggestions on what foods or drinks can help you recover comfortably right now?",
            "এখন তাড়াতাড়ি সুস্থ হতে কী ধরনের খাবার বা পানীয় খাওয়া ভালো এবং কী এড়িয়ে চলা উচিত, তা কি বলব?",
            "अभी जल्दी आराम के लिए क्या खाना-पीना बेहतर रहेगा और किन चीज़ों से परहेज़ करना चाहिए, क्या मैं बताऊँ?"),
        listOf("care_loop_redflags",
            "Would you like me to walk through the key warning signs to watch for over the next day or two?",
            "আগামী এক-দুই দিনে কোন কোন লক্ষণ দেখলে দ্রুত ডাক্তারের কাছে যাওয়া উচিত, তা কি সংক্ষেপে বলে দেব?",
            "अगले एक-दो दिनों में किन चेतावनी संकेतों पर तुरंत डॉक्टर को दिखाना चाहिए, क्या मैं संक्षेप में बताऊँ?"),
        listOf("care_loop_anything_else",
            "Is there any other symptom, medicine, or concern on your mind that we haven't covered yet?",
            "আপনার মনে কি আরও কোনো লক্ষণ, ওষুধ বা প্রশ্ন আছে যা আমরা এখনো আলোচনা করিনি?",
            "क्या आपके मन में कोई और लक्षण, दवा या सवाल है जिस पर हमने अभी तक बात नहीं की?"),
    )

    /** How a complaint is named inside a question (en, bn, hi). Hindi names fit "<name> की शिकायत". Same table as Python. */
    private val COMPLAINT_LABELS = mapOf(
        "dizziness" to listOf("dizziness", "মাথা ঘোরা", "चक्कर"),
        "head heaviness" to listOf("head heaviness", "মাথা ভার", "सिर में भारीपन"),
        "headache" to listOf("headache", "মাথাব্যথা", "सिरदर्द"),
        "weakness" to listOf("weakness", "দুর্বলতা", "कमज़ोरी"),
        "fever" to listOf("fever", "জ্বর", "बुखार"),
        "cough" to listOf("cough", "কাশি", "खांसी"),
        "chest pain" to listOf("chest pain", "বুকে ব্যথা", "सीने में दर्द"),
        "shortness of breath" to listOf("shortness of breath", "শ্বাসকষ্ট", "सांस फूलने"),
        "nausea" to listOf("nausea", "বমি বমি ভাব", "जी मिचलाने"),
        "vomiting" to listOf("vomiting", "বমি", "उल्टी"),
        "diarrhea" to listOf("diarrhoea", "পাতলা পায়খানা", "दस्त"),
        "abdominal pain" to listOf("stomach pain", "পেটে ব্যথা", "पेट दर्द"),
        "vision darkening" to listOf("vision going dark", "চোখে অন্ধকার দেখা", "आँखों के आगे अंधेरा छाने"),
        "fainting" to listOf("fainting", "অজ্ঞান হওয়া", "बेहोशी"),
        "rash" to listOf("rash", "র‍্যাশ বা চুলকানি", "चकत्ते"),
        "body ache" to listOf("body ache", "গা ব্যথা", "बदन दर्द"),
        "chills" to listOf("chills", "কাঁপুনি", "कंपकंपी"),
        "acidity" to listOf("acidity", "অম্বল", "एसिडिटी"),
        "constipation" to listOf("constipation", "কোষ্ঠকাঠিন্য", "कब्ज़"),
        "palpitations" to listOf("palpitations", "বুক ধড়ফড়", "तेज़ धड़कन"),
        "sore throat" to listOf("sore throat", "গলা ব্যথা", "गले में खराश"),
        "burning urination" to listOf("burning when passing urine", "প্রস্রাবে জ্বালা", "पेशाब में जलन"),
        "difficulty swallowing" to listOf("trouble swallowing", "গিলতে কষ্ট", "निगलने में दिक्कत"),
        "loss of appetite" to listOf("loss of appetite", "খিদে না থাকা", "भूख न लगने"),
        "insomnia" to listOf("trouble sleeping", "ঘুম না হওয়া", "नींद न आने"),
    )

    /**
     * The complaint as the patient would say it, for one or two named symptoms; null when there are more, or a
     * symptom has no plain name (the question then stays general).
     */
    fun complaintLabel(pos: List<String>, lang: String): String? {
        if (pos.size !in 1..2 || pos.any { it !in COMPLAINT_LABELS }) return null
        val i = when (lang) { "bn" -> 1; "hi" -> 2; else -> 0 }
        return pos.joinToString(when (lang) { "bn" -> " আর "; "hi" -> " और "; else -> " and " }) { COMPLAINT_LABELS.getValue(it)[i] }
    }

    fun detectPatientControl(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (DECLINE.containsMatchIn(t)) return "PATIENT_DECLINED"
        if (PAUSE.containsMatchIn(t) && t.split(WS).count { it.isNotEmpty() } <= 8) return "PATIENT_REQUESTED_PAUSE"
        return null
    }

    fun answerType(q: String, dimension: String): String = when {
        dimension == "duration" && has("(?i)how long|how many days|since when|कब से|कितने दिन|কত দিন", q) -> "duration"
        dimension == "severity" && has("(?i)mild|moderate|severe|how bad|कितना|कैसा|কতটা", q) -> "severity"
        // "Have you measured it, and what was the reading?" wants the reading, not a yes or no
        has("(?i)\\b(?:what|which|how\\s+(?:much|many|high|often))\\b|कितना|कितने|कौन|কত|কোন", q) -> "free_text"
        has("(?i)^(?:are|is|do|does|did|have|has|was|were|will|would|could|can|with\\b|when it starts|since |क्या|আপনার কি|এর সাথে কি)", q.trim()) -> "yes_no"
        else -> "free_text"
    }

    fun nextQuestion(
        userText: String, extraction: Extraction, safety: SafetyAssessment, memory: InterviewMemory = InterviewMemory(),
        alreadyAsked: Set<String> = emptySet(), lang: String = "en", isSymptomTurn: Boolean = false,
        allowEmergencyInterrupt: Boolean = true,
        /** The whole question budget (Diagnose depth), when the person chose one. */
        budget: Int? = null,
        /** How a consultation that opened without a named symptom continues: "sweep", "sleep_mood" or "described". */
        openingTopic: String? = null,
    ): InterviewResult {
        if (allowEmergencyInterrupt && (safety.escalateNow || safety.interruptQuestioning)) return InterviewResult("URGENT_ESCALATION")
        detectPatientControl(userText)?.let { return InterviewResult(it) }

        val answered = (listOf(userText, extraction.normalizedText) + memory.answeredTexts).joinToString(" ").lowercase()
        val neg = extraction.negatedSymptoms.map { it.name.lowercase() }.toSet() + safety.negativeFindings.map { it.lowercase() }
        val pos = (extraction.symptoms.map { it.name.lowercase() } + memory.activeSymptomNames.map { it.lowercase() }).distinct()
        val triggers = (extraction.symptoms.flatMap { it.triggers } + memory.activeSymptomTriggers).map { it.lowercase() }.distinct()
        val full = listOf(answered, pos.joinToString(" "), triggers.joinToString(" ")).joinToString(" ").lowercase()
        val c = mutableListOf<InterviewGap>()
        // Latin cue words match at a word start only ("spin" must not match "spine", "pet" not "carpet"); other
        // scripts are matched as written.
        fun anyIn(vararg w: String) = w.any { word ->
            if (word.all { it.code < 128 }) wordCache.getOrPut(word) { Regex("(?<![a-z])" + Regex.escape(word) + if (word.length <= 3) "(?![a-z])" else "") }.containsMatchIn(full)
            else word in full
        }

        // Real dizziness only: plain tiredness or weakness is not dizziness and must not start a heart/lung screen.
        val isDizz = anyIn("dizz", "vertigo", "spinning", "room spin", "head heaviness", "faint", "lightheaded", "light headed",
            "light-headed", "মাথা ঘোর", "चक्कर")
        // Feeling unwell in general ("malaise") is not weakness: it gets the body-system check below, not the
        // blood-pressure/sugar-medicine questions meant for weakness on standing.
        val isWeak = "weakness" in pos || anyIn("weakness")
        val isPositional = anyIn("turn head", "turning my head", "turning head", "rolling over", "pillow", "পাশ ফিরলে", "মাথা ঘোর")
        val isOrtho = anyIn("stand up", "standing", "when i stand", "might faint", "feel faint", "দাঁড়ালে", "অজ্ঞান")
        if (isDizz || isWeak) {
            // Heart/lung screen only where it fits the complaint: dizziness that is not the head-turning (inner-ear)
            // kind, or fainting / dizziness on standing or exertion. Never for weakness or tiredness alone.
            val cardiacFit = isDizz && !isPositional ||
                anyIn("faint", "blackout", "black out", "exert", "stairs", "walking", "palpitation", "heart racing", "অজ্ঞান", "बेहोश")
            if (cardiacFit && "chest pain" !in neg && "shortness of breath" !in neg && !anyIn("chest", "breath", "palpitation"))
                c += InterviewGap("rf_chest_breath", "associated", 1, "Screen for chest pain, palpitations, or breathing trouble alongside dizziness/weakness",
                    "Are you feeling any chest pain, fast heartbeat, or shortness of breath along with this?",
                    "এর সাথে কি বুকে ব্যথা, বুক ধড়ফড় বা শ্বাসকষ্ট হচ্ছে?",
                    "क्या इसके साथ सीने में दर्द, दिल तेज़ धड़कने या सांस फूलने की दिक्कत हो रही है?")
            if (isPositional) {
                if (!has("ear|ringing|hearing|tinnitus|কান|শুনতে", answered))
                    c += InterviewGap("bppv_ear_hearing", "associated", 2, "Turning-head vertigo calls for inner-ear symptom differentiation",
                        "do you notice any ear pain, fullness, ringing, or muffled hearing in either ear?",
                        "আপনার কি কানে ব্যথা, ভোঁ-ভোঁ শব্দ বা কম শোনার মতো সমস্যা হচ্ছে?",
                        "क्या आपको किसी कान में दर्द, सीटियाँ बजने या कम सुनाई देने जैसा लग रहा है?",
                        "Since spinning starts when you turn your head, ", "মাথা ঘোরালে যেহেতু ঘুরছে মনে হয়, ")
                if (!has("second|minute|stop|still|সেকেন্ড|মিনিট", answered))
                    c += InterviewGap("bppv_spin_duration", "duration", 2, "Assess brief (<1 min) positional episodes vs sustained vertigo",
                        "When it starts spinning as you turn your head, does the spinning settle within a minute if you keep your head still?",
                        "মাথা স্থির রাখলে কি কয়েক সেকেন্ড থেকে এক মিনিটের মধ্যে এই ঘোরা কমে যায়?",
                        "सिर को एक जगह स्थिर रखने पर क्या यह चक्कर कुछ सेकंड या एक मिनट में रुक जाता है?")
                if (!has("nausea|vomit|বমি", answered))
                    c += InterviewGap("bppv_nausea", "associated", 3, "Check nausea/vomiting impact with positional vertigo",
                        "Do you feel nauseous or feel like vomiting when the spinning happens?",
                        "মাথা ঘোরার সময় কি বমি ভাব বা বমি হচ্ছে?",
                        "चक्कर आने पर क्या जी मिचलाने या उल्टी जैसा लगता है?")
            } else if (isOrtho || isWeak) {
                // Only when they described dizziness or unsteadiness on standing; never "you mentioned..." for tiredness.
                if ((isOrtho || isDizz) && "fainting" !in neg && !has("faint|blackout|অজ্ঞান|চোখের সামনে অন্ধকার", answered))
                    c += InterviewGap("rf_fainting", "associated", 1, "Postural symptoms warrant checking presyncope, vision darkening, or fainting",
                        "does your vision go dark or have you felt like you might faint?",
                        "দাঁড়ালে কি চোখের সামনে অন্ধকার হয়ে আসে বা মনে হয় অজ্ঞান হয়ে যাবেন?",
                        "खड़े होने पर क्या आँखों के सामने अंधेरा छा जाता है या बेहोशी जैसा लगता है?",
                        "You mentioned feeling unsteady when standing up — ", "দাঁড়ালে যেহেতু অসুবিধা হচ্ছে — ")
                // BP and sugar tablets explain dizziness on standing, not tiredness or weakness lying down
                if ((isOrtho || isDizz) && memory.knownMedications.isEmpty() && extraction.medications.isEmpty() && !has("no medic|কোনো ওষুধ না", answered))
                    c += InterviewGap("ortho_bp_sugar_meds", "meds", 2, "BP or diabetes tablets can trigger postural dizziness; ask gently",
                        "Are you taking any blood pressure, sugar, or other regular medicines right now?",
                        "আপনি কি রক্তচাপ, ডায়াবেটিস বা অন্য কোনো নিয়মিত ওষুধ খাচ্ছেন?",
                        "क्या आप अभी ब्लड प्रेशर, शुगर या कोई नियमित दवा ले रहे हैं?")
                if (extraction.hydration.isNullOrEmpty() && !has("water|drink|eat|জল|পানি|খাচ্ছি", answered))
                    c += InterviewGap("ortho_hydration", "lifestyle", 3, "Assess hydration, missed meals, or heavy sweating",
                        "Have you been able to drink enough water and eat regularly over the last few days?",
                        "গত কয়েক দিনে আপনি কি ঠিকমতো জল এবং খাবার খেতে পারছেন?",
                        "पिछले कुछ दिनों में क्या आप ठीक से खाना खा रहे हैं और पर्याप्त पानी पी पा रहे हैं?")
                if (!has("blood|black stool|period|bleed|রক্ত|মাসিক", answered))
                    c += InterviewGap("ortho_bloodloss_anaemia", "associated", 3, "Explore insidious blood loss / anaemia cues in persistent weakness + dizziness",
                        "Have you noticed unusual pale skin, black stools, or any blood loss recently?",
                        "ইদানীং কি শরীর খুব ফ্যাকাসে লাগছে বা শরীর থেকে কোনো রক্তক্ষরণ হচ্ছে?",
                        "क्या हाल में त्वचा का पीलापन, काला मल या कहीं से खून आने की दिक्कत हुई है?")
            }
        }
        if ("fever" in pos) {
            // The headache warning-sign question already covered headache and neck stiffness: ask only the dengue signs
            if ("rf_headache_neuro" in alreadyAsked) {
                if (!has("rash|bleed|gum|spots|লাল দাগ|রক্ত", answered))
                    c += InterviewGap("rf_fever_dengue_signs", "associated", 1, "Check warning signs for severe dengue",
                        "With the fever, any skin rash, red spots, or bleeding from the gums or nose?",
                        "জ্বরের সাথে কি শরীরে লাল দাগ, র‍্যাশ, বা মাড়ি বা নাক থেকে রক্ত পড়ছে?",
                        "बुखार के साथ क्या शरीर पर लाल दाने या धब्बे हैं, या मसूड़ों या नाक से खून आ रहा है?")
            } else if (!has("stiff neck|rash|bleed|gum|spots|লাল দাগ|ঘাড়", answered))
                c += InterviewGap("rf_fever_meningitis_dengue", "associated", 1, "Check warning signs for severe dengue or meningitis",
                    "With the fever, do you have any severe headache, stiff neck, skin rash, or bleeding gums?",
                    "জ্বরের সাথে কি খুব মাথাব্যথা, ঘাড় শক্ত লাগা, শরীরে লাল দাগ বা মাড়ি থেকে রক্তপাত হচ্ছে?",
                    "बुखार के साथ क्या तेज़ सिरदर्द, गर्दन में अकड़न, शरीर पर लाल दाने या मसूड़ों से खून आ रहा है?")
            if (!has("thermometer|10\\d|9\\d|\\d{2}\\.\\d|মেপেছি", answered))
                c += InterviewGap("fever_measured_temp", "investigations", 2, "Clarify whether temperature was measured with a thermometer",
                    "Have you measured your temperature with a thermometer, and if so what reading did it show?",
                    "আপনি কি থার্মোমিটার দিয়ে জ্বর মেপে দেখেছেন, কত উঠেছিল?",
                    "क्या आपने थर्मामीटर से बुखार नापा है, और तापमान कितना था?")
        }
        val isResp = listOf("cough", "shortness of breath", "sore throat").any { it in pos } ||
            anyIn("cough", "phlegm", "wheez", "sputum", "kashi", "khansi", "কাশি", "खांसी")
        if (isResp) {
            if (!has("blood|sputum|phlegm|dry|wet|mucus|কফ|রক্ত|बलगम", answered))
                c += InterviewGap("resp_sputum_blood", "character", 1, "Differentiate dry vs productive cough and screen for blood-streaked sputum",
                    "Is the cough dry or bringing up phlegm, and have you seen any blood in your sputum?",
                    "কাশি কি শুকনো নাকি কফ উঠছে, এবং কফের সাথে কি কখনো রক্ত দেখা গেছে?",
                    "क्या खांसी सूखी है या बलगम आ रहा है, और क्या बलगम में कभी खून दिखा है?")
            if (!has("wheez|whistl|night|dust|allergy|শ্বাস|হাঁপানি|सीटी", answered))
                c += InterviewGap("resp_wheeze_triggers", "aggravating", 2, "Screen for asthma/bronchitis patterns (wheezing, night waking, dust trigger)",
                    "Do you hear any whistling or wheezing when breathing, or does it worsen at night or with dust?",
                    "শ্বাস নেওয়ার সময় কি শোঁ শোঁ শব্দ হয়, বা রাতে বা ধুলোয় কাশি বাড়ে?",
                    "क्या सांस लेते समय सीटी जैसी आवाज़ आती है, या रात में या धूल से खांसी बढ़ती है?")
        }
        val isHeadache = listOf("headache", "head heaviness").any { it in pos } ||
            anyIn("headache", "migraine", "sir dard", "matha betha", "মাথাব্যথা", "সর্দি", "सिरदर्द")
        if (isHeadache) {
            // With fever, the fever screen already asks about severe headache and a stiff neck: only what it leaves out
            if ("fever" in pos) {
                if (!has("sudden|thunderclap|blur|double vision|হঠাৎ|ঝাপসা|अचानक|धुंधला", answered))
                    c += InterviewGap("rf_headache_neuro", "associated", 1, "Screen for headache red flags the fever screen leaves out (sudden severe onset, vision changes)",
                        "Did this headache start suddenly and very severely, or come with blurred or double vision?",
                        "এই মাথাব্যথা কি হঠাৎ খুব তীব্রভাবে শুরু হয়েছে, বা চোখে ঝাপসা বা দুটো করে দেখছেন?",
                        "क्या यह सिरदर्द अचानक बहुत तेज़ शुरू हुआ, या साथ में धुंधला या दो-दो दिखाई दे रहा है?")
            } else if (!has("stiff neck|fever|blur|double vision|light|vomit|ঘাড়|আলো|চোখ|रोशनी", answered))
                c += InterviewGap("rf_headache_neuro", "associated", 1, "Screen for red flags in headache (sudden severe onset, neck stiffness, vision changes, fever)",
                    "Did this headache come on suddenly like a thunderclap, or with fever, neck stiffness, or blurred vision?",
                    "এই মাথাব্যথা কি হঠাৎ খুব তীব্রভাবে শুরু হয়েছে, বা সাথে জ্বর, ঘাড় শক্ত লাগা বা চোখে ঝাপসা দেখা আছে?",
                    "क्या यह सिरदर्द अचानक बहुत तेज़ शुरू हुआ, या इसके साथ बुखार, गर्दन में अकड़न या धुंधला दिखना है?")
            if (!has("one side|temple|throb|band|forehead|একপাশ|एक तरफ", answered))
                c += InterviewGap("headache_location_character", "location", 2, "Differentiate unilateral throbbing migraine vs bilateral tension/sinus headache",
                    "Is the pain on one side of the head and throbbing, or like pressure across your forehead or both sides?",
                    "ব্যথা কি মাথার একপাশে দপদপ করছে, নাকি কপাল জুড়ে বা দুই পাশে চাপ ধরার মতো লাগছে?",
                    "क्या दर्द सिर के एक तरफ़ धड़कता हुआ है, या पूरे माथे और दोनों तरफ़ दबाव जैसा लगता है?")
        }
        val isCardiac = listOf("chest pain", "palpitations", "palpitation").any { it in pos } ||
            anyIn("chest discomfort", "chest tightness", "chest pressure", "palpitation", "heart racing", "swollen ankles",
                "leg swelling", "বুক ধড়ফড়", "বুকে ব্যথা", "सीने में दर्द", "धड़कन")
        if (isCardiac) {
            if (!has("walk|stairs|exert|exercise|rest|lying|sitting|হাঁট|সিঁড়ি|বিশ্রাম|चलने|सीढ़ी|आराम", answered))
                c += InterviewGap("cardiac_exertion_vs_rest", "aggravating", 1, "Exertional vs rest symptoms separate stable heart-related causes from urgent ones and from non-cardiac causes",
                    "Does this come on when you walk, climb stairs or exert yourself, or does it also happen while you are resting?",
                    "এটা কি হাঁটলে, সিঁড়ি ভাঙলে বা পরিশ্রম করলে হয়, নাকি বিশ্রামের সময়ও হয়?",
                    "क्या यह चलने, सीढ़ियाँ चढ़ने या मेहनत करने पर होता है, या आराम करते समय भी होता है?")
            if (memory.knownConditions.isEmpty() && !has("diabet|sugar|bp|pressure|hypertens|heart|stent|cholesterol|no (?:diabetes|bp)|ডায়াবেটিস|প্রেসার|हृदय|शुगर", answered))
                c += InterviewGap("cardiac_risk_history", "pmh", 2, "Diabetes, high BP, smoking and previous heart disease change cardiac risk and the right specialist",
                    "Do you have diabetes, high blood pressure, high cholesterol, or any previous heart problem?",
                    "আপনার কি ডায়াবেটিস, উচ্চ রক্তচাপ, কোলেস্টেরল বা আগে কোনো হার্টের সমস্যা আছে?",
                    "क्या आपको शुगर, हाई बीपी, कोलेस्ट्रॉल या पहले कभी दिल की कोई समस्या रही है?")
        }
        if (anyIn("numb", "tingl", "weakness in", "weak arm", "weak leg", "tremor", "seizure", "fits", "convuls", "ঝিঁঝিঁ", "অবশ", "झुनझुनी", "सुन्न", "दौरा")) {
            if (!has("one side|both side|left|right|both hands|both feet|একপাশ|দুই পাশ|বাঁ|ডান|एक तरफ|दोनों", answered))
                c += InterviewGap("neuro_side", "location", 1, "One-sided symptoms raise concern for stroke/TIA; symmetrical hand-foot symptoms suggest a nerve (neuropathy) cause",
                    "Is this affecting one side of your body, or both sides equally — for example both feet or both hands?",
                    "এটা কি শরীরের এক পাশে হচ্ছে, নাকি দুই পাশেই সমানভাবে — যেমন দুই পায়ে বা দুই হাতে?",
                    "क्या यह शरीर के एक तरफ़ हो रहा है, या दोनों तरफ़ बराबर — जैसे दोनों पैरों या दोनों हाथों में?")
            if (!has("sudden|suddenly|gradual|slowly|হঠাৎ|ধীরে|अचानक|धीरे", answered))
                c += InterviewGap("neuro_onset", "onset", 1, "Sudden onset of neurological symptoms needs emergency care; gradual onset is evaluated by a Neurologist",
                    "When did it first begin, and did it start suddenly within minutes or come on slowly over days or weeks?",
                    "এটা প্রথম কবে শুরু হয়েছিল, আর কয়েক মিনিটের মধ্যে হঠাৎ শুরু হয়েছিল নাকি দিন বা সপ্তাহ ধরে ধীরে ধীরে?",
                    "यह पहली बार कब शुरू हुआ, और क्या यह कुछ मिनटों में अचानक हुआ या दिनों-हफ़्तों में धीरे-धीरे?")
        }
        // Trouble swallowing (dysphagia): its own questions. Words like "stomach" in "the food doesn't reach my
        // stomach" must not turn it into a stomach-ache interview.
        val isDysphagia = "difficulty swallowing" in pos
        if (isDysphagia) {
            if (!has("weight|blood|worse|ওজন|রক্ত|वज़न|वजन|खून", answered))
                c += InterviewGap("rf_dysphagia_alarm", "associated", 1, "Trouble swallowing with weight loss, bleeding or steady worsening needs a prompt specialist check",
                    "Along with the trouble swallowing, have you lost weight without trying, vomited blood, or is it getting steadily worse?",
                    "গিলতে কষ্টের সাথে কি না চাইতেই ওজন কমে যাচ্ছে, বমির সাথে রক্ত এসেছে, বা দিন দিন বাড়ছে?",
                    "निगलने में दिक्कत के साथ क्या बिना कोशिश के वज़न घट रहा है, उल्टी में खून आया है, या यह दिन-ब-दिन बढ़ रही है?")
            if (!has("solid|liquid|both|water|শক্ত|তরল|দুটোই|ठोस|पानी|दोनों", answered))
                c += InterviewGap("dysphagia_solids_liquids", "character", 2, "Solids-only vs solids-and-liquids, and throat vs chest, separate a narrowing from a muscle or nerve cause",
                    "Is it harder to swallow solid food, liquids, or both, and do you feel it sticking in your throat or lower down in your chest?",
                    "শক্ত খাবার, তরল, নাকি দুটোই গিলতে কষ্ট হয়, আর খাবারটা কি গলায় আটকায় নাকি বুকের নিচের দিকে?",
                    "ठोस खाना, पानी जैसी चीज़ें या दोनों निगलने में दिक्कत होती है, और खाना गले में अटकता है या सीने में नीचे की तरफ़?")
            if (!has("hurt|pain|cough|chok|ব্যথা|কাশি|বিষম|दर्द|खांसी", answered))
                c += InterviewGap("dysphagia_pain_choke", "associated", 3, "Pain on swallowing suggests infection or inflammation; coughing or choking while eating suggests food going the wrong way",
                    "Does it hurt when you swallow, or do you cough or choke while eating or drinking?",
                    "গেলার সময় কি ব্যথা হয়, বা খাওয়া বা জল খাওয়ার সময় কাশি বা বিষম লাগে?",
                    "क्या निगलते समय दर्द होता है, या खाते-पीते समय खांसी आती है या गला अटकता है?")
        }
        val giSyms = listOf("abdominal pain", "nausea", "vomiting", "diarrhea", "acidity", "constipation").filter { it in pos }.toSet()
        val giCue = anyIn("stomach", "belly", "abdom", "acidity", "heartburn", "bloat", "stool", "pet", "পেট", "অম্বল", "पेट")
        val isGi = giSyms.isNotEmpty() || (giCue && !isDysphagia)
        // Where in the belly only fits pain or discomfort there, not vomiting or loose motions alone
        val bellyPain = giSyms.any { it == "abdominal pain" || it == "acidity" } || (giSyms.isEmpty() && isGi)
        if (isGi) {
            if (!has("blood|black stool|keep water|unable to drink|রক্ত|কালো পায়খানা|खून", answered))
                c += InterviewGap("rf_gi_dehydration_bleed", "associated", 1, "Screen for GI bleeding or severe dehydration (unable to keep fluids down)",
                    "Have you seen any blood in vomit or black stools, or are you unable to keep water down?",
                    "বমি বা পায়খানার সাথে কি রক্ত বা কালো পায়খানা হয়েছে, বা জল খেলেও কি উঠে যাচ্ছে?",
                    "क्या उल्टी में खून या काला मल आया है, या पानी पीने पर भी उल्टी हो रही है?")
            if (bellyPain && !has("upper|lower|right|left|after eat|empty stomach|meal|খাওয়ার পর|খালি পেটে|खाने के", answered))
                c += InterviewGap("gi_location_meals", "aggravating", 2, "Narrow GI etiology by abdominal location and relationship to meals",
                    "Where exactly is the discomfort (upper or lower belly), and does eating make it better or worse?",
                    "পেটের ঠিক কোন অংশে ব্যথা বা অস্বস্তি হচ্ছে, এবং খাওয়ার পর কি এটি বাড়ে না কমে?",
                    "पेट के किस हिस्से में दर्द या तकलीफ़ है (ऊपर या नीचे), और खाना खाने से यह बढ़ती है या कम होती है?")
            val vom = "vomiting" in giSyms; val loose = "diarrhea" in giSyms
            if ((vom || loose) && !has("times|once|twice|\\bbar\\b|বার|बार", answered)) {
                val t = when {
                    vom && loose -> listOf(
                        "How many times have you vomited or had loose motions since this started, and are you passing urine as usual?",
                        "শুরু হওয়ার পর থেকে কতবার বমি বা পাতলা পায়খানা হয়েছে, আর প্রস্রাব কি স্বাভাবিকভাবে হচ্ছে?",
                        "शुरू होने के बाद से कितनी बार उल्टी या दस्त हुए हैं, और क्या पेशाब ठीक से हो रहा है?")
                    vom -> listOf(
                        "How many times have you vomited since this started, and are you passing urine as usual?",
                        "শুরু হওয়ার পর থেকে কতবার বমি হয়েছে, আর প্রস্রাব কি স্বাভাবিকভাবে হচ্ছে?",
                        "शुरू होने के बाद से कितनी बार उल्टी हुई है, और क्या पेशाब ठीक से हो रहा है?")
                    else -> listOf(
                        "How many loose motions have there been since this started, and are you passing urine as usual?",
                        "শুরু হওয়ার পর থেকে কতবার পাতলা পায়খানা হয়েছে, আর প্রস্রাব কি স্বাভাবিকভাবে হচ্ছে?",
                        "शुरू होने के बाद से कितनी बार दस्त हुए हैं, और क्या पेशाब ठीक से हो रहा है?")
                }
                c += InterviewGap("gi_frequency_fluids", "frequency", 2, "How often, and whether urine is passed as usual, shows how much fluid is being lost",
                    t[0], t[1], t[2])
            }
            if (giSyms == setOf("nausea") && !bellyPain && !has("come and go|all the time|after eat|meal|আসে|সবসময়|খাওয়ার পর|हर समय|खाने के", answered))
                c += InterviewGap("gi_nausea_pattern", "frequency", 2, "Constant vs on-and-off nausea, and its link to meals, narrows the cause",
                    "Does the nausea come and go or stay all the time, and is it worse after eating?",
                    "বমি বমি ভাব কি আসে-যায় নাকি সবসময় থাকে, আর খাওয়ার পর কি বাড়ে?",
                    "जी मिचलाना आता-जाता है या हर समय रहता है, और क्या खाने के बाद बढ़ता है?")
        }
        if ("rash" in pos || anyIn("rash", "itch", "hives", "চুলকানি", "ফুসকুড়ি", "खुजली")) {
            if (!has("new medicine|soap|food|spread|fever|বিস্তার|নতুন ওষুধ|दवा", answered))
                c += InterviewGap("skin_trigger_spread", "aggravating", 2, "Clarify rash triggers (new medicine/product/food) and spread or fever",
                    "Did the rash start after any new medicine, food, or soap, and is it spreading quickly or with fever?",
                    "এই র‍্যাশ বা চুলকানি কি কোনো নতুন ওষুধ, খাবার বা সাবানের পর শুরু হয়েছে, এবং সাথে জ্বর আছে কি?",
                    "क्या ये चकत्ते किसी नई दवा, खाने या साबुन के बाद शुरू हुए, और क्या साथ में बुखार भी है?")
        }
        if ("body ache" in pos || anyIn("back pain", "neck pain", "knee pain", "joint pain", "কোমর", "হাঁটু", "कमर")) {
            if (!has("fall|injury|lift|numb|tingl|leg|swell|পড়ে|ঝিঁঝিঁ|ফোলা|सुन्न", answered))
                c += InterviewGap("msk_trauma_radiation", "aggravating", 2, "Check injury/trauma history, swelling, or nerve radiation (numbness/tingling)",
                    "Did this start after a fall or heavy lifting, and do you feel any swelling, numbness, or tingling going down an arm or leg?",
                    "এটি কি পড়ে গিয়ে বা ভারী কিছু তোলার পর শুরু হয়েছে, এবং ফোলা বা হাত-পায়ে ঝিঁঝিঁ বা অবশ ভাব আছে কি?",
                    "क्या यह चोट लगने या भारी सामान उठाने के बाद शुरू हुआ, और क्या सूजन या हाथ-पैर में झुनझुनी या सुन्नपन है?")
        }

        // No symptom named yet ("not feeling well", "not sure"): a short body-system check finds the complaint.
        if (openingTopic == "sweep" && pos.none { it != "malaise" }) {
            if (!has("fever|temperature|hot|shiver|chill|জ্বর|গা গরম|कंपकंपी|बुखार", answered))
                c += InterviewGap("sweep_fever", "associated", 1, "No symptom named yet: check for fever first",
                    "Have you had a fever, or felt hot or shivery?",
                    "আপনার কি জ্বর হয়েছে, বা গা গরম লাগছে বা কাঁপুনি হচ্ছে?",
                    "क्या आपको बुखार हुआ है, या शरीर गरम लग रहा है या कंपकंपी हो रही है?")
            if (!has("pain|ache|hurt|ব্যথা|दर्द", answered))
                c += InterviewGap("sweep_pain", "location", 1, "No symptom named yet: check for pain anywhere",
                    "Do you have any pain or discomfort anywhere — for example your head, stomach, back or joints?",
                    "কোথাও কি ব্যথা বা অস্বস্তি আছে — যেমন মাথা, পেট, কোমর বা গাঁটে?",
                    "क्या कहीं दर्द या बेचैनी है — जैसे सिर, पेट, कमर या जोड़ों में?")
            c += InterviewGap("sweep_appetite_sleep", "associated", 2, "No symptom named yet: appetite, sleep and energy",
                "How have your appetite, sleep and energy been over the last few days?",
                "গত কয়েক দিনে আপনার খিদে, ঘুম আর শক্তি কেমন আছে?",
                "पिछले कुछ दिनों में आपकी भूख, नींद और ताक़त कैसी रही है?")
            c += InterviewGap("sweep_mood", "associated", 3, "No symptom named yet: stress or low mood can feel like being unwell",
                "Have you been feeling stressed, worried or low recently?",
                "ইদানীং কি আপনি চাপ, দুশ্চিন্তা বা মন খারাপ অনুভব করছেন?",
                "क्या हाल में आप तनाव, चिंता या उदासी महसूस कर रहे हैं?")
        }
        if (openingTopic == "sleep_mood") {
            c += InterviewGap("sleep_mood_detail", "character", 1, "Sleep or mood: which it is shapes the rest of the questions",
                "Is it mostly trouble sleeping, feeling low, or feeling worried or stressed — and how is it affecting your day?",
                "সমস্যাটা মূলত ঘুম না হওয়া, মন খারাপ, নাকি দুশ্চিন্তা বা চাপ — আর এতে দিনের কাজে কতটা প্রভাব পড়ছে?",
                "दिक्कत ज़्यादातर नींद न आने की है, उदासी की, या चिंता और तनाव की — और इससे आपके दिन पर कितना असर पड़ रहा है?")
        }

        val hasSignal = pos.isNotEmpty() || memory.hasDiscrepancies || isSymptomTurn
        // The general questions name the complaint ("When did the trouble swallowing start?") when it is one or two
        // named symptoms, so they read as a follow-up to what the patient said rather than a form.
        val lblEn = complaintLabel(pos, "en"); val lblBn = complaintLabel(pos, "bn"); val lblHi = complaintLabel(pos, "hi")
        val hasDur = extraction.symptoms.any { it.duration != null || !it.temporal.isTemporalUncertain } || memory.activeSymptomsHaveDuration
        if (hasSignal && !hasDur)
            c += InterviewGap("onset_duration", "duration", 2, "Onset / duration of current complaint is not yet clear",
                if (lblEn != null) "Roughly when did the $lblEn first start, and was it sudden or gradual?"
                else "Roughly when did this problem first start, and was it sudden or gradual?",
                if (lblBn != null) "$lblBn মোটামুটি কবে থেকে শুরু হয়েছে — হঠাৎ শুরু হয়েছে নাকি ধীরে ধীরে?"
                else "এই সমস্যাটি মোটামুটি কবে থেকে শুরু হয়েছে — হঠাৎ শুরু হয়েছে নাকি ধীরে ধীরে?",
                if (lblHi != null) "$lblHi की शिकायत लगभग कब से है, और यह अचानक शुरू हुई या धीरे-धीरे?"
                else "यह समस्या लगभग कब से शुरू हुई, और अचानक हुई या धीरे-धीरे?")
        val hasSev = extraction.symptoms.any { it.severity != "unknown" || !it.functionalImpact.isNullOrEmpty() } || memory.activeSymptomsHaveSeverity
        if (hasSignal && !hasSev)
            c += InterviewGap("severity_impact", "severity", 3, "Assess symptom severity & functional impairment",
                if (lblEn != null) "How much ${if (" and " in lblEn) "are" else "is"} the $lblEn getting in the way of daily work, eating or sleep right now?"
                else "How much does this bother your normal daily work or walking right now?",
                if (lblBn != null) "$lblBn এখন রোজকার কাজকর্ম, খাওয়া বা ঘুমে কতটা অসুবিধা করছে?"
                else "এটি এখন আপনার রোজকার কাজকর্ম বা হাঁটাচলায় কতটা অসুবিধা করছে?",
                if (lblHi != null) "अभी $lblHi की शिकायत से रोज़मर्रा के काम, खाने या नींद में कितनी रुकावट आ रही है?"
                else "अभी यह तकलीफ़ आपके रोज़मर्रा के काम या चलने-फिरने में कितनी रुकावट डाल रही है?")
        if (memory.hasUnidentifiedMeds || extraction.medications.any { it.unidentified })
            c += InterviewGap("clarify_unidentified_med", "meds", 2, "Patient mentioned an unidentified medicine",
                "For the tablet whose name wasn't clear, could you upload a photo of the strip or tell me what colour/label is printed on it? Never guess — a pharmacist or health worker can check it too.",
                "যে ওষুধটির নাম বোঝা যায়নি, তার পাতার ছবি দিতে পারেন বা কোনো ওষুধের দোকানে দেখিয়ে নামটা জেনে নিতে পারেন?",
                "जिस दवा का नाम साफ़ नहीं था, क्या आप उसके पत्ते की फोटो भेज सकते हैं या फार्मासिस्ट से नाम देखवा सकते हैं?")
        if (memory.hasDiscrepancies)
            c += InterviewGap("clarify_discrepancy", "onset", 2, "Reconcile timeline contradiction without overwriting earlier record",
                "Earlier you gave a slightly different timeline for how long this has been going on — which timeline matches best?",
                "আগে সময় নিয়ে একটু আলাদা কথা বলেছিলেন — এই সমস্যাটি ঠিক কত দিন ধরে হচ্ছে?",
                "पहले आपने इसके शुरू होने का थोड़ा अलग समय बताया था — यह तकलीफ़ असल में कब से है?")
        if (hasSignal && memory.knownConditions.isEmpty() && !has("diabetes|sugar|bp|hypertension|asthma|thyroid|no chronic|ডায়াবেটিস|প্রেসার", answered))
            c += InterviewGap("pmh_chronic_conditions", "pmh", 4, "Ask about long-term conditions (diabetes, high BP, thyroid, anaemia)",
                "Do you have any ongoing health conditions like high blood pressure, sugar (diabetes), or thyroid problems?",
                "আপনার কি আগে থেকেই উচ্চ রক্তচাপ, ডায়াবেটিস বা থাইরয়েডের মতো কোনো সমস্যা আছে?",
                "क्या आपको पहले से ब्लड प्रेशर, शुगर या थायरॉइड जैसी कोई बीमारी है?")
        if (hasSignal && !has("worked? before|happened before|past episode|আগে কখনো|আগে হয়েছিল", answered))
            c += InterviewGap("previous_episodes", "prev_episodes", 4, "Check whether patient experienced similar episodes previously",
                if (lblEn != null) "Have you had $lblEn like this before, or is this the first time?"
                else "Have you ever had a similar spell like this in the past, or is this the first time?",
                if (lblBn != null) "আপনার কি আগে কখনো এমন $lblBn হয়েছে, নাকি এই প্রথমবার হলো?"
                else "আপনার কি আগে কখনো এমন হয়েছে, নাকি এই প্রথমবার হলো?",
                if (lblHi != null) "क्या पहले भी कभी $lblHi की ऐसी शिकायत हुई है, या यह पहली बार है?"
                else "क्या आपको पहले भी कभी ऐसी दिक्कत हुई है, या यह पहली बार है?")

        var subj = SubjectContext.detect(userText)
        if (!subj.isThirdParty) subj = SubjectContext.detect(answered)
        // Who the questions are about: the person they are asking for, or the patient's own profile
        val whoAge = if (subj.isThirdParty) subj.age else memory.ageYears
        val whoFemale = if (subj.isThirdParty) subj.gender == "female" else memory.sex?.trim()?.lowercase() in setOf("f", "female", "woman")
        if (subj.isThirdParty) {
            val rel = subj.relation ?: "family member"
            if (subj.age == null && "subject_gap_age" !in alreadyAsked)
                c.add(0, InterviewGap("subject_gap_age", "subject_gap", 1, "Age of $rel is essential for safe triage, dosing, and risk assessment",
                    "To give accurate guidance for your $rel, how old are they?",
                    "আপনার $rel-এর জন্য সঠিক পরামর্শ দিতে, ওনার বয়স কত জানতে পারি?",
                    "आपके $rel के लिए सही सलाह देने के लिए, उनकी उम्र कितनी है?"))
            if (subj.gender == null && "subject_gap_gender" !in alreadyAsked)
                c.add(if (c.isNotEmpty() && c[0].key == "subject_gap_age") 1 else 0,
                    InterviewGap("subject_gap_gender", "subject_gap", 2, "Gender of $rel helps narrow relevant conditions",
                        "Could you share your $rel's gender?",
                        "আপনার $rel-এর লিঙ্গ (পুরুষ/মহিলা) জানাবেন?",
                        "क्या आप अपने $rel का जेंडर (पुरुष/महिला) बता सकते हैं?"))
            if ("subject_gap_context" !in alreadyAsked &&
                !has("\\b(?:diabetes|bp|hypertension|asthma|thyroid|heart|kidney|medicine|medication|allergy|no condition|none|nothing)\\b", answered))
                c += InterviewGap("subject_gap_context", "subject_gap", 2, "Existing conditions or regular medicines of $rel shape safe recommendations",
                    "Does your $rel have any existing health conditions (like diabetes, BP, asthma) or take regular medicines?",
                    "আপনার $rel-এর কি আগে থেকে কোনো অসুখ (যেমন ডায়াবেটিস, প্রেসার, হাঁপানি) আছে বা নিয়মিত কোনো ওষুধ খান?",
                    "क्या आपके $rel को पहले से कोई बीमारी (जैसे शुगर, बीपी, अस्थमा) है या कोई नियमित दवा चलती है?")
        } else {
            if (!memory.profileAge && "profile_gap_age" !in alreadyAsked)
                c += InterviewGap("profile_gap_age", "profile_gap", 2, "Age helps tailor risk assessment, specialist routing, and safe guidance",
                    "To tailor this better for you, may I ask your age?",
                    "আপনার জন্য আরও সঠিক পরামর্শ দিতে, আপনার বয়স কত জানতে পারি?",
                    "आपके लिए सही सलाह देने के लिए, क्या मैं आपकी उम्र जान सकता हूँ?")
            if (!memory.profileSex && "profile_gap_gender" !in alreadyAsked)
                c += InterviewGap("profile_gap_gender", "profile_gap", 2, "Gender helps personalize clinical risk and screening guidance",
                    "To personalize your health profile, what is your gender?",
                    "আপনার প্রোফাইল অনুযায়ী সঠিক পরামর্শ দিতে, আপনার লিঙ্গ (পুরুষ/মহিলা) জানাবেন?",
                    "आपकी प्रोफ़ाइल के अनुसार सही सलाह देने के लिए, आपका जेंडर (पुरुष/महिला) क्या है?")
            if (!memory.profileName && "profile_gap_name" !in alreadyAsked && alreadyAsked.size >= 2)
                c += InterviewGap("profile_gap_name", "profile_gap", 4, "Full name helps keep the consultation record and doctor summary accurate",
                    "So I can prepare a clear summary for your doctor, may I know your full name?",
                    "আপনার ডাক্তারের জন্য একটি পরিষ্কার সারাংশ তৈরি করতে, আপনার পুরো নাম জানতে পারি?",
                    "आपके डॉक्टर के लिए एक साफ़ सारांश बनाने के लिए, क्या मैं आपका पूरा नाम जान सकता हूँ?")
            if (hasSignal && memory.knownMedications.isEmpty() && extraction.medications.isEmpty() && c.none { it.key == "ortho_bp_sugar_meds" } &&
                "intake_current_meds" !in alreadyAsked && !has("no medic|not taking|কোনো ওষুধ|कोई दवा नहीं|tablet|medicine|দবা|दवा", answered))
                c += InterviewGap("intake_current_meds", "meds", 3, "Current medicines affect safe advice, interactions and which tests are needed",
                    "Are you currently taking any medicines regularly, including BP, sugar, or painkiller tablets?",
                    "আপনি কি এখন নিয়মিত কোনো ওষুধ খান — যেমন প্রেসার, সুগার বা ব্যথার ওষুধ?",
                    "क्या आप अभी नियमित रूप से कोई दवा लेते हैं — जैसे बीपी, शुगर या दर्द की गोली?")
            if (isResp && !memory.profileSmoking && "profile_gap_smoking" !in alreadyAsked && !(whoAge != null && whoAge < 15))
                c += InterviewGap("profile_gap_smoking", "profile_gap", 3, "Smoking or tobacco history helps evaluate cough and breathing symptoms",
                    "Do you currently smoke or use tobacco, or have you in the past?",
                    "আপনি কি বর্তমানে ধূমপান বা তামাক ব্যবহার করেন, বা আগে করতেন?",
                    "क्या आप अभी धूम्रपान या तंबाकू का सेवन करते हैं, या पहले करते थे?")
        }

        // A woman of childbearing age with belly pain, vomiting or nausea: pregnancy changes what it could be and
        // which medicines are safe. Asked only when age and sex are known, never guessed.
        if (whoFemale && whoAge != null && whoAge in 12..50 && giSyms.any { it == "abdominal pain" || it == "vomiting" || it == "nausea" } &&
            !has("pregnan|period|গর্ভ|মাসিক|गर्भ|पीरियड|माहवारी", answered)) {
            val rel = if (subj.isThirdParty) subj.relation.orEmpty() else ""
            c += InterviewGap("pregnancy_possible", "pmh", 2, "Possible pregnancy changes the likely causes of belly pain or vomiting and which medicines are safe",
                if (rel.isNotEmpty()) "Is there any chance your $rel could be pregnant, or is their period late?"
                else "Is there any chance you could be pregnant, or is your period late?",
                if (rel.isNotEmpty()) "আপনার $rel কি গর্ভবতী হতে পারেন, বা মাসিক কি দেরিতে হয়েছে?"
                else "আপনি কি গর্ভবতী হতে পারেন, বা মাসিক কি দেরিতে হয়েছে?",
                if (rel.isNotEmpty()) "क्या आपके $rel के गर्भवती होने की कोई संभावना है, या पीरियड देर से आया है?"
                else "क्या आपके गर्भवती होने की कोई संभावना है, या पीरियड देर से आया है?")
        }

        // A short interview spends its few questions on the complaint itself and its warning signs: background
        // questions (priority 4: previous episodes, long-term conditions, name) wait for a longer one.
        val budgeted = if (budget != null && budget <= 5) c.filter { it.priority < 4 } else c
        // A question whose every topic an earlier question already asked about ("rash, bleeding" after "rash, bleeding gums,
        // stiff neck") is not asked again, whatever the symptom
        val askedTopics = memory.askedTexts.flatMap { QuestionTopics.of(it) }.toSet()
        val remaining = budgeted.filter { it.key !in alreadyAsked && !QuestionTopics.covered(it.en, askedTopics) }.sortedBy { it.priority }   // stable, like Python's sort
        if (remaining.isEmpty()) {
            val next = CARE_LOOP.firstOrNull { it[0] !in alreadyAsked }
            return InterviewResult("SUFFICIENT_INFORMATION", continuationKey = next?.get(0),
                continuationQuestion = next?.let { when (lang) { "bn" -> it[2]; "hi" -> it[3]; else -> it[1] } })
        }
        val pick = remaining[0]
        val q = pick.text(lang)
        return InterviewResult("ADDITIONAL_INFORMATION_REQUIRED",
            FollowUpQuestion(pick.key, pick.dimension, pick.priority, q, pick.reason, answerType(q, pick.dimension)),
            candidatesRemaining = remaining.size - 1)
    }
}
