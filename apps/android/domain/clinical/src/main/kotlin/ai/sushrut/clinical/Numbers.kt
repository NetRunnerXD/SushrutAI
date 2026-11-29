package ai.sushrut.clinical

/**
 * Numbers as people write them: "15", "১৫" (Bengali), "१५" (Devanagari), "12,5", "1,200". The rules were ported from
 * Python, whose float()/int() read any Unicode digits; Kotlin's toDouble() throws on "১৫", which crashed a long Bengali
 * voice message ("১৫ দিন ধরে…"). Use these for every number taken out of the patient's text.
 */
fun asciiDigits(s: String): String = buildString(s.length) {
    for (c in s) append(if (Character.isDigit(c)) ('0' + Character.digit(c, 10)) else c)
}

fun String.asNumberOrNull(): Double? {
    val t = asciiDigits(trim()).replace(Regex("(?<=\\d),(?=\\d{3}(\\D|$))"), "").replace(',', '.')
    return t.toDoubleOrNull()
}

fun String.asNumber(): Double = asNumberOrNull() ?: 0.0

fun String.asIntOrNull(): Int? = asciiDigits(trim()).toIntOrNull()
