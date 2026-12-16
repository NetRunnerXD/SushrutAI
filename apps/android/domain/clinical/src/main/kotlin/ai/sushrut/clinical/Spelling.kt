package ai.sushrut.clinical

import ai.sushrut.clinical.data.LexiconEntry
import ai.sushrut.clinical.data.Rx

/**
 * Everyday spoken spellings the generated lexicon (from the Python API) doesn't know. Speech-to-text writes
 * "মাথা ব্যাথা" and "মাথা যন্ত্রণা", not the dictionary "মাথাব্যথা": a Bengali headache found no symptom at all,
 * so the consultation never started its questions.
 */
object Spelling {
    // য় is written either as one letter (U+09DF) or as য + nukta
    private const val Y = "(?:য়|য়)"

    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("ব্যাথ্যা|ব্যাথা|ব্যথ্যা|বেথা") to "ব্যথা",
        Regex("যন্ত্রনা") to "যন্ত্রণা",
        // "মাথায় ব্যথা", "মাথা যন্ত্রণা", "মাথা ধরেছে" → headache
        Regex("মাথা$Y?\\s*(?:ব্যথা|যন্ত্রণা|ধরা|ধরেছে|ধরছে|ধরে\\s*আছে)") to "মাথাব্যথা",
        Regex("(?:सर|सिर)\\s*(?:में\\s*)?(?:बहुत\\s*)?दर्द") to "सिरदर्द",
        Regex("(?i)\\b(?:sar|sir)\\s+(?:me\\s+|mein\\s+)?(?:bahut\\s+)?dard\\b") to "sir dard",
    )

    fun normalize(text: String): String = RULES.fold(text) { t, (rx, to) -> rx.replace(t, to) }

    /** Complaints the generated lexicon lacks: poor appetite and poor sleep are a reason to start the questions. */
    val EXTRA_SYMPTOMS: List<LexiconEntry> = listOf(
        LexiconEntry("loss of appetite", Rx(
            "(?i)\\b(?:loss\\s+of\\s+appetite|no\\s+appetite|poor\\s+appetite|(?:don'?t|do\\s+not)\\s+feel\\s+like\\s+eating|not\\s+feeling\\s+like\\s+eating)\\b|" +
                "খিদে\\s*(?:নেই|পাচ্ছে\\s*না|কমে)|খিদা\\s*(?:নেই|লাগছে\\s*না)|(?:খেতে|খাওয়ার)\\s*(?:একদম\\s*)?(?:ইচ্ছা|ইচ্ছে|রুচি)\\s*(?:করছে|হচ্ছে|লাগছে)?\\s*না|রুচি\\s*নেই|অরুচি|" +
                "भूख\\s*(?:नहीं|कम)|खाने\\s*का\\s*मन\\s*नहीं|bhook\\s+nahi|bhukh\\s+nahi", true), "generalized"),
        LexiconEntry("insomnia", Rx(
            "(?i)\\b(?:insomnia|(?:can'?t|cannot|unable\\s+to)\\s+sleep|not\\s+(?:able\\s+to\\s+)?sleep(?:ing)?\\s+(?:well|at\\s+night)|trouble\\s+sleeping|no\\s+sleep)\\b|" +
                "ঘুম\\s*(?:আসছে|হচ্ছে|আসে|হয়)\\s*না|ঘুমাতে\\s*পারছি\\s*না|ঘুমোতে\\s*পারছি\\s*না|অনিদ্রা|" +
                "नींद\\s*(?:नहीं|कम)|सो\\s*नहीं\\s*पा|neend\\s+nahi", true), "generalized"),
        // Urinary and swelling complaints: kidney and bladder problems were read as nothing at all
        LexiconEntry("difficulty urinating", Rx(
            "(?i)\\b(?:difficult(?:y)?\\s+(?:while\\s+|in\\s+|with\\s+)?(?:urinating|passing\\s+urine|peeing|doing\\s+urine)|trouble\\s+(?:urinating|peeing|passing\\s+urine)|" +
                "(?:weak|slow|poor)\\s+(?:urine\\s+)?stream|straining\\s+to\\s+(?:urinate|pee)|can'?t\\s+(?:urinate|pee)\\s+properly)\\b|" +
                "প্রস্রাব\\s*(?:করতে\\s*)?(?:কষ্ট|অসুবিধা)|পেচ্ছাপ\\s*(?:করতে\\s*)?(?:কষ্ট|অসুবিধা)|पेशाब\\s*(?:करने\\s*में\\s*)?(?:दिक्कत|तकलीफ|परेशानी)", true), "generalized"),
        LexiconEntry("foamy urine", Rx(
            "(?i)\\b(?:foam(?:y|ing)?|froth(?:y)?|bubbl(?:y|es))\\b[^.?!]{0,25}\\b(?:urine|pee)\\b|\\b(?:urine|pee)\\b[^.?!]{0,25}\\b(?:foam(?:y|ing)?|froth(?:y)?|bubbl(?:y|es))\\b|" +
                "প্রস্রাবে\\s*ফেনা|ফেনা\\s*(?:যুক্ত\\s*)?প্রস্রাব|पेशाब\\s*में\\s*झाग|झागदार\\s*पेशाब", true), "generalized"),
        LexiconEntry("frequent urination", Rx(
            "(?i)\\b(?:frequent(?:ly)?\\s+(?:urination|urinating|peeing)|(?:urinat(?:e|ing)|pee(?:ing)?)\\s+(?:very\\s+)?(?:often|frequently|a\\s+lot)|passing\\s+urine\\s+(?:often|frequently))\\b|" +
                "বারবার\\s*প্রস্রাব|ঘন\\s*ঘন\\s*প্রস্রাব|बार\\s*बार\\s*पेशाब", true), "generalized"),
        LexiconEntry("blood in urine", Rx(
            "(?i)\\b(?:blood\\s+in\\s+(?:my\\s+|the\\s+)?(?:urine|pee)|(?:red|bloody|pink)\\s+urine|hematuria|haematuria)\\b|প্রস্রাবে\\s*রক্ত|पेशाब\\s*में\\s*खून", true), "generalized"),
        LexiconEntry("swelling", Rx(
            "(?i)\\b(?:swelling|swollen|puffy|puffiness|oedema|edema)\\b[^.?!]{0,30}\\b(?:feet|foot|ankles?|legs?|face|eyes?|hands?)\\b|" +
                "\\b(?:feet|foot|ankles?|legs?|face|eyes?|hands?)\\b[^.?!]{0,20}\\b(?:swelling|swollen|puffy)\\b|(?:পা|মুখ|গোড়ালি)\\s*(?:ফুলে|ফোলা)|(?:पैर|पैरों|चेहरे?)\\s*(?:में\\s*)?सूजन", true), "generalized"),
    )
}
