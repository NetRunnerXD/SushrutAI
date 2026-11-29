package ai.sushrut.conversation

/** The consultation languages, and telling them apart from what someone wrote or said. */
object Languages {
    val SUPPORTED = listOf("bn", "en", "hi")
    fun name(code: String) = when (code) { "bn" -> "Bengali"; "hi" -> "Hindi"; else -> "English" }
    fun native(code: String) = when (code) { "bn" -> "বাংলা"; "hi" -> "हिन्दी"; else -> "English" }
    /** BCP-47 code for Gemini's spoken voice. */
    fun bcp47(code: String) = when (code) { "bn" -> "bn-IN"; "hi" -> "hi-IN"; else -> "en-IN" }

    /**
     * The language of [text] by its script: Bengali letters → bn, Devanagari → hi, Latin → en. Mixed text goes by
     * the majority of letters; text with no letters keeps [fallback]. (Romanised Bengali/Hindi reads as English —
     * the lock is the way to hold the conversation in one language then.)
     */
    fun detect(text: String, fallback: String): String {
        var bn = 0; var hi = 0; var latin = 0
        for (c in text) when (Character.UnicodeBlock.of(c)) {
            Character.UnicodeBlock.BENGALI -> bn++
            Character.UnicodeBlock.DEVANAGARI -> hi++
            Character.UnicodeBlock.BASIC_LATIN -> if (c.isLetter()) latin++
            else -> {}
        }
        val best = maxOf(bn, hi, latin)
        return when {
            best < 3 -> fallback
            best == bn -> "bn"
            best == hi -> "hi"
            else -> "en"
        }
    }

    /** The language a turn is answered in: the locked one, or the one this message is in. */
    fun forTurn(text: String, selected: String, locked: Boolean) = if (locked) selected else detect(text, selected)
}
