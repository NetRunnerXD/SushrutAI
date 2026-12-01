package ai.sushrut.conversation

/**
 * Who Sushrut AI says it is, and the small conversational turns the phone answers itself: the opening
 * introduction, a plain greeting ("hello", "who are you"), and a sign-off ("thank you", "ok bye"). Also strips the
 * "this is not a diagnosis" disclaimers models like to add (the app never says it).
 */
object Persona {
    // ---- detection -------------------------------------------------------------------------------------------

    private val CLOSER_STRONG = listOf(
        "thank you", "thank u", "thankyou", "thanks", "thanx", "thnx", "thnks", "thx", "ty", "tysm", "tq",
        "bye", "byebye", "bye bye", "goodbye", "good bye", "see you", "see ya", "take care", "good night", "gn",
        "that's all", "thats all", "that is all", "that's it", "thats it", "that is it", "nothing else", "nothing more",
        "no more questions", "no more", "i'm done", "im done", "i am done", "all done",
        "dhonnobad", "dhonyobad", "dhanyabad", "dhanyavad", "dhanyawad", "dhonnobaad", "shukriya", "sukriya", "shukria",
        "alvida", "tata", "phir milenge", "abar kotha hobe", "ar kichu na", "aar kichu na", "ar kichu noy", "bas itna hi",
        "bas itna", "aur kuch nahi", "or kuch nahi",
        "ধন্যবাদ", "বিদায়", "বিদায়", "টাটা", "বাই", "আর কিছু না", "আর কিছু নয়", "আর কিছু নয়", "আর কিছু জানার নেই",
        "ভালো থাকবেন", "শুভ রাত্রি", "আবার কথা হবে",
        "धन्यवाद", "शुक्रिया", "अलविदा", "बाय", "बस इतना ही", "और कुछ नहीं", "फिर मिलेंगे", "शुभ रात्रि",
    )
    private val CLOSER_FILLER = listOf(
        "ok", "okay", "okk", "okey", "k", "alright", "all right", "cool", "great", "perfect", "fine", "good", "nice", "sure",
        "got it", "understood", "noted", "so much", "very much", "a lot", "lot", "again", "for the help", "for your help",
        "for helping", "for the information", "for the info", "for everything", "that helps", "this helps", "that's helpful",
        "thats helpful", "helpful", "appreciate it", "i appreciate it", "appreciate", "you", "u", "sir", "madam", "doctor", "doc", "dr", "ji", "bhai",
        "dada", "didi", "sushrut", "ai", "now", "then", "for now", "really", "much", "and", "so", "yes", "yeah", "haan", "ha",
        "achha", "accha", "acha", "theek hai", "thik hai", "thik ache", "thik achhe", "bujhechi", "samajh gaya", "samajh gayi",
        "i'm", "im", "i am", "feeling", "better", "now", "much better", "anek", "onek", "bahut", "bohot", "bahut bahut", "apnake", "tomake", "aapka", "apka", "everything", "all",
        "আচ্ছা", "ঠিক আছে", "বুঝেছি", "অনেক", "আপনাকে", "তোমাকে", "হ্যাঁ", "ঠিক",
        "अच्छा", "ठीक है", "समझ गया", "समझ गई", "बहुत", "बहुत बहुत", "आपका", "जी", "हाँ", "हां",
    )
    private val GREETING_STRONG = listOf(
        "hello", "helo", "hello there", "hi", "hii", "hiii", "hey", "heya", "hola", "namaste", "namaskar", "nomoshkar",
        "nomoskar", "namaskaram", "vanakkam", "sat sri akal", "salaam", "salam", "assalamualaikum", "good morning",
        "good afternoon", "good evening", "gm",
        "who are you", "what are you", "what is your name", "what's your name", "whats your name", "your name",
        "introduce yourself", "tell me about yourself", "what can you do", "who is this",
        "tumi ke", "apni ke", "aap kaun ho", "aap kaun hain", "tum kaun ho", "apnar naam ki", "tomar naam ki",
        "হ্যালো", "হাই", "নমস্কার", "নমস্তে", "আপনি কে", "তুমি কে", "আপনার নাম কী", "আপনার নাম কি", "তোমার নাম কী",
        "তোমার নাম কি", "সুপ্রভাত", "শুভ সকাল",
        "नमस्ते", "नमस्कार", "हेलो", "हैलो", "हाय", "आप कौन हैं", "आप कौन हो", "तुम कौन हो", "आपका नाम क्या है", "सुप्रभात",
    )
    private val GREETING_FILLER = listOf(
        "there", "sushrut", "ai", "doctor", "doc", "dr", "sir", "madam", "ji", "bot", "assistant", "everyone", "again",
        "how are you", "how r u", "how are u", "kemon acho", "kemon achen", "kaise ho", "kaise hain", "and", "so",
        "please", "dada", "didi", "bhai", "friend",
        "কেমন আছেন", "কেমন আছো", "জি", "कैसे हैं", "कैसे हो", "जी",
    )

    private val SEPARATORS = Regex("\\s+")
    private val CONTRAST = Regex("(?i)\\b(but|however|also|still|kintu|lekin|magar|par)\\b|কিন্তু|তবে|लेकिन|मगर|पर ")

    private fun nfc(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

    private fun normalize(text: String) =
        nfc(text).lowercase().replace('’', '\'').replace(Regex("[^\\p{L}\\p{M}\\p{N}'\\s]"), " ").replace(SEPARATORS, " ").trim()

    /** Removes the [phrases] (longest first, whole words) from [s]; returns what is left and whether any matched. */
    private fun strip(s: String, phrases: List<String>): Pair<String, Boolean> {
        var out = " $s "
        var hit = false
        for (p in phrases.map(::nfc).sortedByDescending { it.length }) {
            val r = Regex("(?<=\\s)" + Regex.escape(p) + "(?=\\s)")
            if (r.containsMatchIn(out)) { hit = true; out = r.replace(out, " ") }
        }
        return out.replace(Regex("\\s+"), " ").trim() to hit
    }

    private val FAREWELL_ONLY = listOf(
        "bye", "byebye", "bye bye", "goodbye", "good bye", "see you", "see ya", "good night", "gn",
        "alvida", "tata", "phir milenge", "abar kotha hobe", "বিদায়", "টাটা", "বাই", "শুভ রাত্রি",
        "আবার কথা হবে", "अलविदा", "बाय", "फिर मिलेंगे", "शुभ रात्रि",
    )

    /** True only for explicit farewells ("bye", "goodbye"), never "no, thanks" during active questioning. */
    fun isExplicitFarewell(text: String): Boolean {
        if (text.isBlank() || '?' in text || text.length > 80 || CONTRAST.containsMatchIn(text)) return false
        val (rest, hit) = strip(normalize(text), FAREWELL_ONLY)
        if (!hit) return false
        return strip(rest, CLOSER_FILLER + CLOSER_STRONG).first.isEmpty()
    }

    /**
     * True when the person is only ending the conversation ("thank you", "thanks doctor", "ok bye", "that's all",
     * "dhonnobad", "ধন্যবাদ", "शुक्रिया"): a short message with a sign-off word, no question and nothing new.
     */
    fun isCloser(text: String): Boolean {
        if (text.isBlank() || '?' in text || text.length > 80 || CONTRAST.containsMatchIn(text)) return false
        val norm = normalize(text)
        if (norm.startsWith("no ") || norm == "no") return false
        val (rest, hit) = strip(norm, CLOSER_STRONG)
        if (!hit) return false
        return strip(rest, CLOSER_FILLER).first.isEmpty()
    }

    /** True for a plain greeting or "who are you" with nothing else in it (no symptom, no question about health). */
    fun isGreeting(text: String): Boolean {
        if (text.isBlank() || text.length > 60) return false
        val (rest, hit) = strip(normalize(text), GREETING_STRONG)
        if (!hit) return false
        return strip(rest, GREETING_FILLER).first.isEmpty()
    }

    // ---- disclaimers --------------------------------------------------------------------------------------------

    private val DISCLAIMER = listOf(
        Regex("(?i)\\b(?:this|that|it|which)\\s+(?:is|isn't|'s|are|was)\\s+(?:only\\s+|just\\s+|general\\s+)*(?:health\\s+)?(?:information|info|guidance)?\\s*,?\\s*(?:and\\s+|but\\s+)?(?:not|n't)\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+|clinical\\s+|final\\s+|proper\\s+)?(?:diagnosis|medical advice)\\b"),
        Regex("(?i)\\b(?:this|that|it)\\s+isn't\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+)?diagnosis\\b"),
        Regex("(?i)\\bnot\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+|clinical\\s+|final\\s+|proper\\s+)?diagnosis\\b"),
        Regex("(?i)\\b(?:i\\s+)?(?:cannot|can't|am unable to|do not|don't)\\s+(?:provide|give|make|offer)\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+)?diagnosis\\b"),
        Regex("(?i)\\b(?:this|it|i)\\s+(?:does\\s+not|doesn't|do\\s+not|don't|cannot|can't|can\\s+not)\\s+(?:replace|substitute\\s+for|constitute|provide|give|make)\\s+(?:a\\s+)?(?:proper\\s+|medical\\s+|professional\\s+|formal\\s+)?(?:diagnosis|medical advice)\\b"),
        Regex("(?i)\\bnot\\s+(?:a\\s+)?(?:substitute|replacement)\\s+for\\s+(?:a\\s+)?(?:professional\\s+|medical\\s+)?(?:diagnosis|medical advice|a doctor)\\b"),
        Regex("(?i)\\b(?:this|that|it)\\s+(?:information|info|guidance)\\s+is\\s+not\\s+medical\\s+advice\\s+or\\s+(?:a\\s+)?diagnosis\\b"),
        Regex("(?i)\\bnot\\s+medical\\s+advice\\s+or\\s+(?:a\\s+)?diagnosis\\b"),
        Regex("(?i)\\b(?:this|is|'s)?\\s*not\\s+medical\\s+advice\\b"),
        Regex("(?:নিশ্চিত\\s*)?রোগ\\s*-?\\s*নির্ণ(?:\\u09DF|\\u09AF\\u09BC)\\s*(?:ন(?:\\u09DF|\\u09AF\\u09BC)|না)"),
        Regex("(?:पक्का\\s*)?निदान\\s*(?:नहीं|नही)"),
    )
    private val LEFTOVER = Regex("(?i)^(?:but|and|however|although|though|so|তবে|কিন্তু|এটা|এটি|लेकिन|पर|यह|this|it|that|is|only|just|general|health|information|info|guidance|স্বাস্থ্য|তথ্য|শুধু|स्वास्थ्य|जानकारी|केवल|है|সাধারণ|এ|,|;|—|-|–|\\s)*$")

    /**
     * Removes "this is not a diagnosis"-style disclaimers (English, Bengali, Hindi). A sentence that is only the
     * disclaimer is dropped; a disclaimer clause inside a longer sentence is cut out.
     */
    fun stripDisclaimers(text: String): String {
        if (DISCLAIMER.none { it.containsMatchIn(text) }) return text
        return text.split("\n").joinToString("\n") { para ->
            para.split(Regex("(?<=[.!?।])\\s+")).mapNotNull { sentence ->
                if (DISCLAIMER.none { it.containsMatchIn(sentence) }) return@mapNotNull sentence
                var s = sentence
                DISCLAIMER.forEach { s = it.replace(s, " ") }
                val core = s.replace(Regex("[.!?।]+\\s*$"), "").trim()
                if (core.isEmpty() || LEFTOVER.matches(core) || core.split(Regex("\\s+")).size < 3) return@mapNotNull null
                val end = Regex("[.!?।]\\s*$").find(sentence.trimEnd())?.value?.trim() ?: "."
                core.replace(Regex("\\s*[—–-]\\s*$|\\s*[,;:]\\s*$"), "")
                    .replace(Regex("\\s*[,;]?\\s*[—–-]?\\s*(?:but|and|however|তবে|কিন্তু|लेकिन)\\s*$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\s{2,}"), " ").replace(Regex("\\s+([,.;])"), "$1").trim()
                    .trimEnd(',', ';', '—', '–', '-', ' ') + end
            }.joinToString(" ")
        }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    // ---- what Sushrut AI says ---------------------------------------------------------------------------------

    private fun pick(lang: String, m: Map<String, String>) = m[lang] ?: m.getValue("en")

    /** Spoken the moment the person opens a voice conversation, while Live is still connecting. */
    fun intro(lang: String) = pick(lang, INTRO)
    /** The reply to "hello" / "who are you": the same words as the introduction (and the same voice clip). */
    fun greetingReply(lang: String) = pick(lang, INTRO)
    /** The reply to "thank you" / "ok bye": a warm sign-off with no question. */
    fun closingReply(lang: String) = pick(lang, CLOSING)

    /**
     * The introduction, word for word what the bundled voice clips say (res/raw/intro_<lang>.m4a, made by
     * tools/gen_intro_tts.py from tools/intro_texts.json). Change all three together.
     */
    private val INTRO = mapOf(
        "en" to "Hello! I'm Sushrut AI, your personal health assistant. I can help you understand symptoms, medicines, and when to see a doctor. What's bothering you today?",
        "bn" to "নমস্কার! আমি Sushrut AI, আপনার ব্যক্তিগত স্বাস্থ্য সহায়ক। উপসর্গ, ওষুধ, আর কখন ডাক্তার দেখানো দরকার — এসব বুঝতে আমি আপনাকে সাহায্য করতে পারি। আজ আপনার কী সমস্যা হচ্ছে?",
        "hi" to "नमस्ते! मैं Sushrut AI हूँ, आपका निजी स्वास्थ्य सहायक। लक्षण, दवाइयाँ, और डॉक्टर को कब दिखाना है — यह समझने में मैं आपकी मदद कर सकती हूँ। आज आपको क्या परेशानी है?",
        "ta" to "வணக்கம்! நான் Sushrut AI, உங்கள் தனிப்பட்ட உடல்நல உதவியாளர். அறிகுறிகள், மருந்துகள், எப்போது மருத்துவரைப் பார்க்க வேண்டும் என்பதைப் புரிந்துகொள்ள நான் உதவ முடியும். இன்று உங்களுக்கு என்ன தொந்தரவு?",
        "te" to "నమస్కారం! నేను Sushrut AI, మీ వ్యక్తిగత ఆరోగ్య సహాయకురాలిని. లక్షణాలు, మందులు, డాక్టర్‌ను ఎప్పుడు కలవాలి అనేవి అర్థం చేసుకోవడంలో నేను సహాయం చేయగలను. ఈరోజు మిమ్మల్ని ఏమి ఇబ్బంది పెడుతోంది?",
        "mr" to "नमस्कार! मी Sushrut AI, तुमचा वैयक्तिक आरोग्य सहाय्यक. लक्षणे, औषधे आणि डॉक्टरांना कधी दाखवायचे हे समजून घेण्यासाठी मी मदत करू शकते. आज तुम्हाला काय त्रास होत आहे?",
        "gu" to "નમસ્તે! હું Sushrut AI છું, તમારો વ્યક્તિગત આરોગ્ય સહાયક. લક્ષણો, દવાઓ અને ડૉક્ટરને ક્યારે બતાવવું તે સમજવામાં હું તમારી મદદ કરી શકું છું. આજે તમને શું તકલીફ છે?",
        "kn" to "ನಮಸ್ಕಾರ! ನಾನು Sushrut AI, ನಿಮ್ಮ ವೈಯಕ್ತಿಕ ಆರೋಗ್ಯ ಸಹಾಯಕ. ಲಕ್ಷಣಗಳು, ಔಷಧಿಗಳು ಮತ್ತು ವೈದ್ಯರನ್ನು ಯಾವಾಗ ಕಾಣಬೇಕು ಎಂಬುದನ್ನು ಅರ್ಥಮಾಡಿಕೊಳ್ಳಲು ನಾನು ಸಹಾಯ ಮಾಡಬಲ್ಲೆ. ಇಂದು ನಿಮಗೆ ಏನು ತೊಂದರೆಯಾಗುತ್ತಿದೆ?",
        "ml" to "നമസ്കാരം! ഞാൻ Sushrut AI, നിങ്ങളുടെ വ്യക്തിഗത ആരോഗ്യ സഹായി. ലക്ഷണങ്ങൾ, മരുന്നുകൾ, എപ്പോൾ ഡോക്ടറെ കാണണം എന്നിവ മനസ്സിലാക്കാൻ ഞാൻ സഹായിക്കാം. ഇന്ന് നിങ്ങളെ അലട്ടുന്നത് എന്താണ്?",
        "or" to "ନମସ୍କାର! ମୁଁ Sushrut AI, ଆପଣଙ୍କ ବ୍ୟକ୍ତିଗତ ସ୍ୱାସ୍ଥ୍ୟ ସହାୟକ। ଲକ୍ଷଣ, ଔଷଧ ଏବଂ କେବେ ଡାକ୍ତର ଦେଖାଇବା ଦରକାର, ତାହା ବୁଝିବାରେ ମୁଁ ଆପଣଙ୍କୁ ସାହାଯ୍ୟ କରିପାରିବି। ଆଜି ଆପଣଙ୍କୁ କଣ ଅସୁବିଧା ହେଉଛି?",
        "pa" to "ਸਤ ਸ੍ਰੀ ਅਕਾਲ! ਮੈਂ Sushrut AI ਹਾਂ, ਤੁਹਾਡਾ ਨਿੱਜੀ ਸਿਹਤ ਸਹਾਇਕ। ਲੱਛਣ, ਦਵਾਈਆਂ, ਅਤੇ ਡਾਕਟਰ ਨੂੰ ਕਦੋਂ ਦਿਖਾਉਣਾ ਹੈ — ਇਹ ਸਮਝਣ ਵਿੱਚ ਮੈਂ ਤੁਹਾਡੀ ਮਦਦ ਕਰ ਸਕਦੀ ਹਾਂ। ਅੱਜ ਤੁਹਾਨੂੰ ਕੀ ਤਕਲੀਫ਼ ਹੈ?",
        "as" to "নমস্কাৰ! মই Sushrut AI, আপোনাৰ ব্যক্তিগত স্বাস্থ্য সহায়ক। লক্ষণ, ঔষধ, আৰু কেতিয়া চিকিৎসকক দেখুৱাব লাগে — এইবোৰ বুজাত মই আপোনাক সহায় কৰিব পাৰোঁ। আজি আপোনাৰ কি অসুবিধা হৈছে?",
    )
    private val CLOSING = mapOf(
        "en" to "You're welcome. Take care, and come back anytime.",
        "bn" to "আপনাকেও ধন্যবাদ। ভালো থাকবেন, আর যখন খুশি আবার আসবেন।",
        "hi" to "आपका स्वागत है। अपना ख़याल रखिए, और जब चाहें फिर आइए।",
        "ta" to "மகிழ்ச்சி. உடலைக் கவனித்துக்கொள்ளுங்கள்; எப்போது வேண்டுமானாலும் மீண்டும் வாருங்கள்.",
        "te" to "మీకు స్వాగతం. జాగ్రత్తగా ఉండండి, ఎప్పుడైనా మళ్లీ రండి.",
        "mr" to "तुमचे स्वागत आहे. काळजी घ्या, आणि कधीही पुन्हा या.",
        "gu" to "તમારું સ્વાગત છે. ધ્યાન રાખજો, અને ગમે ત્યારે ફરી આવજો.",
        "kn" to "ಸ್ವಾಗತ. ಆರೋಗ್ಯ ಕಾಪಾಡಿಕೊಳ್ಳಿ, ಯಾವಾಗ ಬೇಕಾದರೂ ಮತ್ತೆ ಬನ್ನಿ.",
        "ml" to "സ്വാഗതം. ശ്രദ്ധിക്കുക, എപ്പോൾ വേണമെങ്കിലും വീണ്ടും വരൂ.",
        "or" to "ସ୍ୱାଗତ। ନିଜର ଯତ୍ନ ନିଅନ୍ତୁ, ଯେତେବେଳେ ଇଚ୍ଛା ପୁଣି ଆସନ୍ତୁ।",
        "pa" to "ਤੁਹਾਡਾ ਸਵਾਗਤ ਹੈ। ਆਪਣਾ ਖ਼ਿਆਲ ਰੱਖੋ, ਅਤੇ ਕਦੇ ਵੀ ਮੁੜ ਆਓ।",
        "as" to "আপোনাকো ধন্যবাদ। ভালে থাকিব, আৰু যিকোনো সময়তে পুনৰ আহিব।",
    )

    // ---- prompt rules (text chat and Live) --------------------------------------------------------------------

    const val IDENTITY = "IDENTITY: You are Sushrut AI (say it 'Sushrut A-I'), the person's personal health assistant, named after " +
        "Sushruta, the ancient Indian physician. You help people understand symptoms, medicines and when to see a doctor."

    const val RULES = "$IDENTITY\n" +
        "GREETINGS: when the person only greets you or asks who you are (hello, hi, namaste, নমস্কার, नमस्ते, who are you), " +
        "reply warmly with exactly this (in the conversation's language): \"Hello! I'm Sushrut AI, your personal health " +
        "assistant. I can help you understand symptoms, medicines, and when to see a doctor. What's bothering you today?\" No symptom questions, conditions, doctors, tests or cards for a pure greeting.\n" +
        "NO DISCLAIMERS: never say 'this is not a diagnosis', 'not a medical diagnosis', 'this is not medical advice', " +
        "'I can't replace a doctor', 'রোগ নির্ণয় নয়', 'निदान नहीं' or any similar disclaimer. (Emergency advice to call " +
        "108 / 112 is not a disclaimer: always give it when needed.)\n" +
        "CLOSING: when the person ends the conversation (thank you, thanks, ok bye, that's all, nothing else, dhonnobad, " +
        "ধন্যবাদ, shukriya, धन्यवाद, alvida), reply with ONE short warm sign-off such as \"You're welcome. Take care, and come " +
        "back anytime.\" Ask NO question, give no new advice, and do not continue the consultation."
}
