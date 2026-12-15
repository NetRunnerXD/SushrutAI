package ai.sushrut.conversation

/** Engine-generated phrases in English, Bengali and Hindi (UI chrome strings live in Android resources). */
internal object EngineText {
    private fun pick(lang: String, en: String, bn: String, hi: String) = when (lang) { "bn" -> bn; "hi" -> hi; else -> en }

    private val SYMPTOMS = mapOf(
        "dizziness" to listOf("dizziness", "মাথা ঘোরা", "चक्कर"),
        "head heaviness" to listOf("head heaviness", "মাথা ভার", "सिर भारी"),
        "headache" to listOf("headache", "মাথাব্যথা", "सिरदर्द"),
        "loss of appetite" to listOf("loss of appetite", "খিদে না থাকা", "भूख न लगना"),
        "insomnia" to listOf("trouble sleeping", "ঘুম না হওয়া", "नींद न आना"),
        "difficulty urinating" to listOf("difficulty urinating", "প্রস্রাবে কষ্ট", "पेशाब में दिक्कत"),
        "foamy urine" to listOf("foamy urine", "প্রস্রাবে ফেনা", "पेशाब में झाग"),
        "frequent urination" to listOf("frequent urination", "বারবার প্রস্রাব", "बार-बार पेशाब"),
        "blood in urine" to listOf("blood in urine", "প্রস্রাবে রক্ত", "पेशाब में खून"),
        "swelling" to listOf("swelling", "ফোলা", "सूजन"),
        "weakness" to listOf("weakness", "দুর্বলতা", "कमज़ोरी"),
        "malaise" to listOf("feeling unwell", "অস্বস্তি", "बेचैनी"),
        "fever" to listOf("fever", "জ্বর", "बुखार"),
        "cough" to listOf("cough", "কাশি", "खांसी"),
        "chest pain" to listOf("chest pain", "বুকে ব্যথা", "सीने में दर्द"),
        "shortness of breath" to listOf("shortness of breath", "শ্বাসকষ্ট", "सांस फूलना"),
        "nausea" to listOf("nausea", "বমি বমি ভাব", "जी मिचलाना"),
        "vomiting" to listOf("vomiting", "বমি", "उल्टी"),
        "diarrhea" to listOf("diarrhoea", "পাতলা পায়খানা", "दस्त"),
        "abdominal pain" to listOf("abdominal pain", "পেটে ব্যথা", "पेट दर्द"),
        "vision darkening" to listOf("vision going dark", "চোখে অন্ধকার দেখা", "आँखों के आगे अंधेरा"),
        "fainting" to listOf("fainting", "অজ্ঞান হওয়া", "बेहोशी"),
        "rash" to listOf("rash", "র‍্যাশ / চুলকানি", "चकत्ते"),
        "body ache" to listOf("body ache", "গা ব্যথা", "बदन दर्द"),
        "chills" to listOf("chills", "কাঁপুনি", "ठंड लगना"),
        "acidity" to listOf("acidity", "অম্বল", "एसिडिटी"),
        "constipation" to listOf("constipation", "কোষ্ঠকাঠিন্য", "कब्ज़"),
        "palpitations" to listOf("palpitations", "বুক ধড়ফড়", "धड़कन तेज़"),
        "sore throat" to listOf("sore throat", "গলা ব্যথা", "गले में खराश"),
        "burning urination" to listOf("burning urination", "প্রস্রাবে জ্বালা", "पेशाब में जलन"),
        "difficulty swallowing" to listOf("trouble swallowing", "গিলতে কষ্ট", "निगलने में दिक्कत"),
    )

    fun symptom(name: String, lang: String): String =
        SYMPTOMS[name]?.let { pick(lang, it[0], it[1], it[2]) } ?: name

    fun noted(labels: List<String>, lang: String): String {
        val list = labels.joinToString(", ")
        return pick(lang, "Thank you. I've noted: $list.", "ধন্যবাদ। আমি লিখে রাখলাম: $list।", "धन्यवाद। मैंने नोट किया: $list।")
    }

    fun greeting(lang: String) = pick(lang, "Hello, I'm SushrutAI.", "নমস্কার, আমি সুশ্রুতAI।", "नमस्ते, मैं सुश्रुतAI हूँ।")

    fun closing(lang: String) = pick(lang,
        "Take care. If anything gets worse, please see a doctor — and in an emergency call 108 or 112.",
        "ভালো থাকবেন। কিছু খারাপ হলে ডাক্তার দেখান — আর জরুরি অবস্থায় ১০৮ বা ১১২-এ ফোন করুন।",
        "अपना ध्यान रखें। तकलीफ़ बढ़े तो डॉक्टर को दिखाएँ — और आपात स्थिति में 108 या 112 पर कॉल करें।")

    fun testsIntro(tests: List<String>, lang: String) = pick(lang,
        "From what you've described, these tests may help your doctor: ${tests.joinToString(", ")}.",
        "আপনার কথা অনুযায়ী এই পরীক্ষাগুলো ডাক্তারকে সাহায্য করতে পারে: ${tests.joinToString(", ")}।",
        "आपकी बातों के अनुसार ये जाँचें डॉक्टर की मदद कर सकती हैं: ${tests.joinToString(", ")}।")

    fun noTestsYet(lang: String) = pick(lang,
        "I need to know a little more about your symptoms before suggesting any tests.",
        "পরীক্ষার কথা বলার আগে আপনার উপসর্গ সম্পর্কে আরেকটু জানা দরকার।",
        "जाँच सुझाने से पहले मुझे आपके लक्षणों के बारे में थोड़ा और जानना होगा।")

    /** Honest note for questions only a language model can answer well (shown until an AI engine is connected). */
    fun needsAi(lang: String) = pick(lang,
        "Explaining possible causes and treatment needs the AI engine, which isn't connected yet (Settings → AI engine). I can still check warning signs and tell you which doctor and tests fit.",
        "সম্ভাব্য কারণ ও চিকিৎসা বোঝাতে AI ইঞ্জিন লাগবে, সেটা এখনো যুক্ত হয়নি (সেটিংস → AI ইঞ্জিন)। তবে আমি বিপদের লক্ষণ দেখতে এবং কোন ডাক্তার ও পরীক্ষা উপযুক্ত তা বলতে পারি।",
        "संभावित कारण और इलाज समझाने के लिए AI इंजन चाहिए, जो अभी जुड़ा नहीं है (सेटिंग्स → AI इंजन)। फिर भी मैं ख़तरे के संकेत देख सकता हूँ और सही डॉक्टर व जाँच बता सकता हूँ।")

    /** A general health question (diet, exercise, sleep …) with no AI available: say so, and ask nothing unrelated. */
    fun generalNeedsAi(lang: String) = pick(lang,
        "I can't answer general health questions like this right now because the AI engine isn't available (no connection, AI turned off, or its usage limit reached). If you have a symptom, tell me about it and I can still check warning signs and suggest the right doctor.",
        "এই ধরনের সাধারণ স্বাস্থ্য প্রশ্নের উত্তর এখন দিতে পারছি না, কারণ AI ইঞ্জিন পাওয়া যাচ্ছে না (সংযোগ নেই, AI বন্ধ, বা ব্যবহারের সীমা শেষ)। কোনো উপসর্গ থাকলে বলুন — বিপদের লক্ষণ দেখে সঠিক ডাক্তার জানাতে পারব।",
        "ऐसे सामान्य स्वास्थ्य सवालों का जवाब अभी नहीं दे सकता, क्योंकि AI इंजन उपलब्ध नहीं है (कनेक्शन नहीं, AI बंद, या उपयोग सीमा खत्म)। कोई लक्षण हो तो बताइए — ख़तरे के संकेत देखकर सही डॉक्टर बता सकता हूँ।")

    fun quickReplies(answerType: String, lang: String): List<String> = when (answerType) {
        "yes_no" -> listOf(pick(lang, "Yes", "হ্যাঁ", "हाँ"), pick(lang, "No", "না", "नहीं"), pick(lang, "Not sure", "ঠিক জানি না", "पता नहीं"))
        "duration" -> listOf(pick(lang, "Since today", "আজ থেকে", "आज से"), pick(lang, "2–3 days", "২–৩ দিন", "2–3 दिन"),
            pick(lang, "About a week", "প্রায় এক সপ্তাহ", "लगभग एक हफ़्ता"), pick(lang, "More than 2 weeks", "২ সপ্তাহের বেশি", "2 हफ़्ते से ज़्यादा"))
        "severity" -> listOf(pick(lang, "Mild", "হালকা", "हल्का"), pick(lang, "Moderate", "মাঝারি", "मध्यम"), pick(lang, "Severe", "খুব বেশি", "बहुत ज़्यादा"))
        else -> emptyList()
    }

    fun summary(symptoms: List<String>, doctor: String?, timing: String?, tests: List<String>, emergency: Boolean, lang: String): String {
        val parts = mutableListOf<String>()
        @Suppress("NAME_SHADOWING") val timing = timing?.trimEnd('.', '।', ' ')
        if (symptoms.isNotEmpty()) parts += pick(lang, "You told me about: ${symptoms.joinToString(", ")}.",
            "আপনি জানিয়েছেন: ${symptoms.joinToString(", ")}।", "आपने बताया: ${symptoms.joinToString(", ")}।")
        if (emergency) parts += pick(lang, "Warning signs came up — emergency care (108 / 112) was advised.",
            "বিপদের লক্ষণ ছিল — জরুরি চিকিৎসার (১০৮ / ১১২) পরামর্শ দেওয়া হয়েছে।", "ख़तरे के संकेत मिले — आपातकालीन इलाज (108 / 112) की सलाह दी गई।")
        if (doctor != null) parts += pick(lang, "Suggested doctor: $doctor${timing?.let { " — $it" } ?: ""}.",
            "পরামর্শ: $doctor${timing?.let { " — $it" } ?: ""}।", "सुझाया गया डॉक्टर: $doctor${timing?.let { " — $it" } ?: ""}।")
        if (tests.isNotEmpty()) parts += pick(lang, "Tests to discuss: ${tests.joinToString(", ")}.",
            "যে পরীক্ষাগুলো নিয়ে কথা বলবেন: ${tests.joinToString(", ")}।", "जिन जाँचों पर बात करें: ${tests.joinToString(", ")}।")
        return parts.joinToString(" ")
    }
}
