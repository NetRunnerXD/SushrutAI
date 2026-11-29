package ai.sushrut.clinical.data

import java.text.Normalizer
import java.util.regex.MatchResult
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * A regex ported from Python `re`. Compiled with Unicode case folding and Unicode character classes so `\w`, `\b`,
 * `\d` and `(?i)` behave like Python's str patterns on Bengali / Devanagari text. Patterns and text are NFC
 * normalised (nukta letters can arrive precomposed or decomposed), as in `red_flags._nfc`.
 *
 * On Android the regex engine is ICU, which rejects UNICODE_CHARACTER_CLASS but already treats `\w`, `\b` and `\d`
 * as Unicode (letters, marks, digits), so the flag is only added on the JVM. `RegexOnDeviceTest` (app androidTest)
 * re-runs the golden parity files on a device to prove both engines agree.
 */
class Rx(val source: String, val ignoreCase: Boolean = false) {
    val pattern: Pattern by lazy {
        var flags = Pattern.UNICODE_CASE or UNICODE_CLASS
        if (ignoreCase) flags = flags or Pattern.CASE_INSENSITIVE
        Pattern.compile(nfc(source), flags)
    }

    fun matcher(text: String): Matcher = pattern.matcher(text)
    fun containsMatchIn(text: String): Boolean = pattern.matcher(text).find()
    fun find(text: String, from: Int = 0): Matcher? = pattern.matcher(text).let { if (it.find(from)) it else null }
    fun findAll(text: String): List<MatchResult> {
        val m = pattern.matcher(text)
        val out = mutableListOf<MatchResult>()
        while (m.find()) out += m.toMatchResult()
        return out
    }

    /** Python `re.split` semantics for patterns without groups. */
    fun split(text: String): List<String> {
        val out = mutableListOf<String>()
        val m = pattern.matcher(text)
        var last = 0
        while (m.find()) {
            if (m.end() == m.start() && m.start() == last && m.start() != 0) continue
            out += text.substring(last, m.start())
            last = m.end()
        }
        out += text.substring(last)
        return out
    }

    companion object {
        fun nfc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)

        /** 0 on Android (ICU is Unicode-aware by default), Pattern.UNICODE_CHARACTER_CLASS on a desktop JVM. */
        private val UNICODE_CLASS: Int by lazy {
            runCatching { Pattern.compile("\\w", Pattern.UNICODE_CHARACTER_CLASS); Pattern.UNICODE_CHARACTER_CLASS }.getOrDefault(0)
        }
    }
}

/** `red_flags.Rule` */
data class Rule(
    val id: String,
    val kind: String,
    val patterns: List<Rx>,
    val messageEn: String,
    val messageHi: String,
    val requiresAll: List<List<String>> = emptyList(),
)
typealias RedFlagRule = Rule

/** `extract._SYMPTOM_LEXICON` row. */
data class LexiconEntry(val name: String, val pattern: Rx, val location: String?)

data class LabeledRx(val pattern: Rx, val label: String)

/** `specialist_kb.Specialist` */
data class Specialist(
    val key: String,
    val doctorTitle: String,
    val department: String,
    val specialistQualification: String,
    val superQualification: String? = null,
    val pathway: String = "",
    val conditions: List<String> = emptyList(),
    val gpFirstOk: Boolean = true,
    val gpFirstNote: String = "",
    val superWhen: String = "",
    val carry: List<String> = emptyList(),
    val emergencySigns: List<String> = emptyList(),
)

data class SecondaryReferral(val specialty: String, val whenText: String)

data class MultiSystemPattern(
    val key: String,
    val cueGroups: List<List<String>>,
    val primary: String,
    val whyFirst: String,
    val secondary: List<SecondaryReferral> = emptyList(),
    val considerations: List<String> = emptyList(),
)

/** `routing.SpecialtyProfile` */
data class SpecialtyProfile(
    val specialty: String,
    val primaryCues: List<String>,
    val comboCues: List<List<String>>,
    val dmMchCues: List<String> = emptyList(),
    val minDaysForSpecialist: Double = 0.0,
)

/** `investigations.InvestigationTemplate` */
data class InvestigationTemplate(
    val name: String,
    val group: String,
    val aliases: List<String>,
    val purposeCategory: String,
    val whyRelevant: String,
    val whatItEvaluates: String,
    val triggerCues: List<String>,
    val minDurationDays: Double = 0.0,
    val urgentCues: List<String> = emptyList(),
    val laterOnly: Boolean = false,
    val invasive: Boolean = false,
    val radiation: Boolean = false,
    val contrastRisk: Boolean = false,
    val limitations: String = "",
    val interpretedBy: String = "",
    val requiresAll: List<String> = emptyList(),
)
