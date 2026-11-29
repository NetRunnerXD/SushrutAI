package ai.sushrut.conversation

/**
 * The consultation languages — the web app's list without Urdu. The language chosen in Settings is the conversation's
 * language: every reply, spoken or written, is in it. The phone's own rule-written sentences exist in English, Bengali and
 * Hindi ([hasEngineText]); for the other languages the AI writes the whole answer, the doctor, tests and question included.
 */
object Languages {
    data class Lang(val code: String, val english: String, val native: String)

    val ALL = listOf(
        Lang("en", "English", "English"),
        Lang("hi", "Hindi", "हिन्दी"),
        Lang("bn", "Bengali", "বাংলা"),
        Lang("ta", "Tamil", "தமிழ்"),
        Lang("te", "Telugu", "తెలుగు"),
        Lang("mr", "Marathi", "मराठी"),
        Lang("gu", "Gujarati", "ગુજરાતી"),
        Lang("kn", "Kannada", "ಕನ್ನಡ"),
        Lang("ml", "Malayalam", "മലയാളം"),
        Lang("or", "Odia", "ଓଡ଼ିଆ"),
        Lang("pa", "Punjabi", "ਪੰਜਾਬੀ"),
        Lang("as", "Assamese", "অসমীয়া"),
    )
    val SUPPORTED = ALL.map { it.code }

    fun name(code: String) = ALL.firstOrNull { it.code == code }?.english ?: "English"
    fun native(code: String) = ALL.firstOrNull { it.code == code }?.native ?: "English"
    /** BCP-47 code for Gemini's spoken voice and the phone's text-to-speech. */
    fun bcp47(code: String) = if (code in SUPPORTED) "$code-IN" else "en-IN"

    /** The phone's rules have their own sentences in these languages; others are written whole by the AI. */
    fun hasEngineText(code: String) = code in setOf("en", "bn", "hi")

    /**
     * The language of [text] by its script. Scripts shared by several languages (Bengali–Assamese script, Devanagari
     * for Hindi and Marathi) keep [fallback] when it uses that script. Text with too few letters keeps [fallback].
     */
    fun detect(text: String, fallback: String): String {
        val counts = HashMap<String, Int>()
        for (c in text) {
            val script = when (Character.UnicodeBlock.of(c)) {
                Character.UnicodeBlock.BENGALI -> if (fallback == "as") "as" else "bn"
                Character.UnicodeBlock.DEVANAGARI -> if (fallback == "mr") "mr" else "hi"
                Character.UnicodeBlock.TAMIL -> "ta"
                Character.UnicodeBlock.TELUGU -> "te"
                Character.UnicodeBlock.GUJARATI -> "gu"
                Character.UnicodeBlock.KANNADA -> "kn"
                Character.UnicodeBlock.MALAYALAM -> "ml"
                Character.UnicodeBlock.ORIYA -> "or"
                Character.UnicodeBlock.GURMUKHI -> "pa"
                Character.UnicodeBlock.BASIC_LATIN -> if (c.isLetter()) "en" else null
                else -> null
            } ?: continue
            counts[script] = (counts[script] ?: 0) + 1
        }
        val best = counts.maxByOrNull { it.value } ?: return fallback
        return if (best.value < 3) fallback else best.key
    }

    /** The language a turn is answered in: the chosen one (locked), or the one this message is in. */
    fun forTurn(text: String, selected: String, locked: Boolean) = if (locked) selected else detect(text, selected)
}
