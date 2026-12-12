package ai.sushrut.clinical

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Three-band medicine matcher: a name read off a prescription -> Accept, Confirm or Unknown.
 *
 * A line-for-line port of services/api/app/medicine/matcher.py. Both are checked against the same golden cases
 * (src/test/resources/golden/med_match.jsonl on the shared med_catalogue.tsv), so the phone and the server give the
 * same answer for the same handwriting. Change one, change the other, and regenerate the golden file on purpose.
 *
 * It never changes what the doctor wrote: a product is linked without asking only in the Accept band; Confirm offers
 * up to three choices for the person; Unknown keeps the text as written.
 */
object MedicineMatcher {
    const val VERSION = "match-1.0"

    // thresholds (set on eval/med_match_eval.py)
    const val ACCEPT_SCORE = 92.0
    const val ACCEPT_MARGIN = 6.0
    const val ACCEPT_NAME_SIM = 0.88
    const val CONFIRM_SCORE = 68.0
    const val MAX_CHOICES = 3

    val FORM_WORDS: Map<String, String> = mapOf(
        "tab" to "TAB", "tabs" to "TAB", "tablet" to "TAB", "tablets" to "TAB", "t" to "TAB",
        "cap" to "CAP", "caps" to "CAP", "capsule" to "CAP", "capsules" to "CAP", "c" to "CAP",
        "syp" to "SYP", "syr" to "SYP", "syrup" to "SYP", "susp" to "SUSP", "suspension" to "SUSP",
        "inj" to "INJ", "injection" to "INJ", "infusion" to "INJ",
        "drop" to "DROPS", "drops" to "DROPS", "gtt" to "DROPS",
        "oint" to "OINT", "ointment" to "OINT", "cream" to "CREAM", "crm" to "CREAM", "gel" to "GEL", "lotion" to "LOTION",
        "sachet" to "SACHET", "powder" to "POWDER", "granules" to "GRANULES", "inhaler" to "INHALER", "rotacap" to "ROTACAP",
        "rotacaps" to "ROTACAP", "respule" to "RESPULE", "respules" to "RESPULE", "solution" to "SOL", "spray" to "SPRAY",
    )
    private val FORM_FAMILY: Map<String, String> = mapOf(
        "TAB" to "solid", "CAP" to "solid", "SYP" to "liquid", "SUSP" to "liquid", "SOL" to "liquid", "DROPS" to "drops",
        "OINT" to "topical", "CREAM" to "topical", "GEL" to "topical", "LOTION" to "topical", "INJ" to "inj",
        "SACHET" to "powder", "POWDER" to "powder", "GRANULES" to "powder", "INHALER" to "inhaled",
        "ROTACAP" to "inhaled", "RESPULE" to "inhaled", "SPRAY" to "spray",
        "DRY_SYP" to "liquid", "EYE_DROPS" to "drops", "EAR_DROPS" to "drops", "EYE_OINT" to "topical",
        "NASAL_SPRAY" to "spray",
    )
    private val NOISE = setOf(
        "ip", "bp", "usp", "and", "with", "of", "for", "oral", "film", "coated", "uncoated", "each", "contains",
        "w", "v", "ml", "mg", "mcg", "gm", "g", "iu", "the", "eye", "ear", "nasal", "dispersible", "chewable",
        "gastro", "resistant", "sustained", "extended", "prolonged", "controlled", "modified", "release",
        "delayed", "enteric", "orally", "disintegrating", "mouth", "dissolving", "dry", "new", "sugar", "free",
    )
    private val SUFFIXES = setOf(
        "dsr", "ls", "mr", "sr", "dr", "ec", "odt", "xl", "xr", "cr", "er", "cv", "forte", "plus", "ds", "od", "lc", "mf", "am",
        "gp", "sp", "kid", "kids", "junior", "jr", "duo", "trio", "max", "xt", "nt", "fx", "ez", "ct", "dt", "md",
        "hs", "pg", "gm",
    )
    private val SKEL_MULTI = listOf("rn" to "m", "in" to "m", "cl" to "d", "vv" to "w", "ii" to "u", "nn" to "m",
        "ph" to "f", "ck" to "k")
    private val SKEL_CHAR = mapOf('v' to 'u', 'o' to 'a', 'h' to 'n', '1' to 'l', 'i' to 'l', 'j' to 'l', '0' to 'a',
        '5' to 's', '8' to 'b', 'e' to 'c', 'q' to 'g', 'z' to 's', 'k' to 'c')

    private val STRENGTH = Regex(
        "(?<![a-z0-9])(\\d+(?:\\.\\d+)?)\\s*(k|mg|mcg|ug|µg|gm|g|iu|units?|%)?(?:\\s*/\\s*(\\d+(?:\\.\\d+)?)\\s*(mg|mcg|g|ml)?)?" +
            "(?![a-z0-9])", RegexOption.IGNORE_CASE,
    )
    private val RELEASE = listOf(
        Regex("\\b(sustained|extended|prolonged|controlled)[ -]release\\b") to " sr ",
        Regex("\\bmodified[ -]release\\b") to " mr ",
        Regex("\\b(gastro[ -]?resistant|enteric[ -]coated|delayed[ -]release)\\b") to " dr ",
        Regex("\\b(orally disintegrating|mouth dissolving)\\b") to " md ",
        Regex("\\bdispersible\\b") to " dt ",
    )
    private val FOLD = Regex("(?<![a-z])(?=[0-9ol]*[0-9])[0-9ol]+(?![a-z])")
    private val REPEAT = Regex("(.)\\1+")

    /** A medicine name taken apart. `core` is what is compared; the rest only re-ranks. */
    data class Parts(
        val core: String,
        val suffix: List<String> = emptyList(),
        val strengths: List<Double> = emptyList(),   // mg (or IU)
        val form: String = "",
    )

    class Entry(
        val id: String,
        val name: String,
        val generics: List<String> = emptyList(),
        val strengths: List<Double> = emptyList(),
        val form: String = "",
        val compositionKey: String = "",
        val source: String = "",
    ) {
        val parts: Parts = splitName(name).let { p ->
            Parts(p.core, p.suffix, strengths.ifEmpty { p.strengths }, form.ifEmpty { p.form })
        }
        /** Two entries with the same identity are the same medicine for the person (different pack sizes). */
        val identity: List<Any> get() = listOf(parts.core, parts.suffix, parts.strengths.sorted(), parts.form)
    }

    class Candidate(val entry: Entry, var score: Double, val nameSim: Double, val reading: String, val why: List<String>)

    class MatchResult(val asWritten: String, val band: Band, val candidates: List<Candidate>, val reason: String = "") {
        val accepted: Candidate? get() = if (band == Band.ACCEPT) candidates.firstOrNull() else null
    }

    enum class Band(val wire: String) { ACCEPT("accept"), CONFIRM("confirm"), UNKNOWN("unknown") }

    private fun ascii(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKD).filter { it.code < 128 }

    private fun round(x: Double, places: Int): Double {
        val f = Math.pow(10.0, places.toDouble())
        return Math.round(x * f) / f
    }

    fun toMg(value: Double, unit: String): Double = when (unit.lowercase()) {
        "g", "gm" -> value * 1000
        "mcg", "ug", "µg" -> value / 1000
        "k" -> value * 1000
        else -> value
    }

    fun parseStrengths(text: String): List<Double> {
        val out = LinkedHashSet<Double>()
        for (m in STRENGTH.findAll(text.lowercase())) {
            val a = m.groupValues[1]; val ua = m.groupValues[2]; val b = m.groupValues[3]; val ub = m.groupValues[4]
            if (ua.lowercase() == "ml") continue
            out.add(round(toMg(a.toDouble(), ua), 4))
            if (b.isNotEmpty() && ub.lowercase() != "ml") out.add(round(toMg(b.toDouble(), ub.ifEmpty { ua }), 4))
        }
        return out.toList()
    }

    /** '65O' -> '650', '5OO mg' -> '500 mg': letters read in place of digits inside a number. */
    fun foldDigits(t: String): String = FOLD.replace(t) { it.value.replace('o', '0').replace('l', '1') }

    /** 'Tab. Pan-D 40 mg' -> core 'pan', suffix [d], strengths [40.0], form 'TAB'. */
    fun splitName(text: String, formHint: String = ""): Parts {
        var t = foldDigits(ascii(text).lowercase())
        val strengths = parseStrengths(t)
        t = t.replace(Regex("\\(.*?\\)"), " ")
        t = STRENGTH.replace(t, " ")
        for ((pat, code) in RELEASE) t = pat.replace(t, code)
        t = t.replace(Regex("[^a-z0-9 ]+"), " ")
        var form = ""
        val core = mutableListOf<String>()
        val suffix = mutableListOf<String>()
        t.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEachIndexed { i, w ->
            if (w in FORM_WORDS && (i == 0 || w.length > 1)) {
                if (form.isEmpty()) form = FORM_WORDS.getValue(w)
                return@forEachIndexed
            }
            if (w in NOISE || w.all { it.isDigit() }) return@forEachIndexed
            if (core.isNotEmpty() && (w in SUFFIXES || (w.length == 1 && w[0].isLetter()))) {
                suffix.add(w); return@forEachIndexed
            }
            core.add(w)
        }
        if (form.isEmpty() && formHint.isNotEmpty()) {
            form = FORM_WORDS[formHint.lowercase().trim(' ', '.')]
                ?: if (formHint.uppercase() in FORM_FAMILY) formHint.uppercase() else ""
        }
        return Parts(core.joinToString(" "), suffix, strengths, form)
    }

    fun levenshtein(a0: String, b0: String): Int {
        if (a0 == b0) return 0
        val (a, b) = if (a0.length < b0.length) b0 to a0 else a0 to b0
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = min(min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + if (a[i - 1] != b[j - 1]) 1 else 0)
            }
            prev = cur
        }
        return prev[b.length]
    }

    fun ratio(a: String, b: String): Double =
        if (a.isEmpty() || b.isEmpty()) 0.0 else 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)

    fun skeleton(s0: String): String {
        var s = s0.replace(" ", "")
        for ((x, y) in SKEL_MULTI) s = s.replace(x, y)
        s = String(s.map { SKEL_CHAR[it] ?: it }.toCharArray())
        return REPEAT.replace(s, "$1")
    }

    /** A small phonetic key (a reduced Metaphone): 'Cefixime', 'Sefiksim' and 'Cefexime' share 'SFKSM'. */
    fun soundKey(s: String): String {
        var w = s.lowercase().replace(Regex("[^a-z]"), "")
        if (w.isEmpty()) return ""
        for ((x, y) in listOf("ph" to "f", "gh" to "g", "ck" to "k", "sch" to "sk", "th" to "t", "qu" to "kw",
            "x" to "ks", "wh" to "w", "kn" to "n", "ce" to "se", "ci" to "si", "cy" to "si", "ge" to "je",
            "gi" to "ji", "dg" to "j")) w = w.replace(x, y)
        val tr = mapOf('c' to 'k', 'q' to 'k', 'z' to 's', 'v' to 'f', 'y' to 'i', 'w' to 'u')
        w = String(w.map { tr[it] ?: it }.toCharArray())
        val head = w[0]
        val tail = w.substring(1).replace(Regex("[aeiouh]"), "")
        val key = REPEAT.replace((if (head !in "aeiou") head.toString() else "A") + tail, "$1")
        return key.uppercase()
    }

    /** 0..1 between two name cores, forgiving handwriting confusions and word order. */
    fun nameSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        var best = max(ratio(a.replace(" ", ""), b.replace(" ", "")), 0.97 * ratio(skeleton(a), skeleton(b)))
        val ta = a.split(" ").filter { it.isNotEmpty() }
        val tb = b.split(" ").filter { it.isNotEmpty() }
        if (ta.size > 1 || tb.size > 1) {
            best = max(best, ratio(ta.sorted().joinToString(" "), tb.sorted().joinToString(" ")))
            val per = ta.map { x -> tb.maxOf { y -> max(ratio(x, y), 0.97 * ratio(skeleton(x), skeleton(y))) } }
            val cover = per.sum() / per.size
            if (ta.size <= tb.size) best = max(best, cover * (0.8 + 0.2 * ta.size / tb.size))
        }
        if (soundKey(ta[0]) == soundKey(tb[0]) && ta.size == tb.size) best = max(best, 0.9 * best + 0.1)
        return round(min(best, 1.0), 4)
    }

    private fun trigrams(s: String): Set<String> {
        val t = "  ${s.replace(" ", "")} "
        return (0 until t.length - 2).map { t.substring(it, it + 3) }.toSet()
    }

    /** In-memory index over catalogue entries. Building it is cheap; rebuild after the catalogue changes. */
    class Index(entries: List<Entry> = emptyList()) {
        var entries: List<Entry> = emptyList(); private set
        private val tri = HashMap<String, MutableList<Int>>()
        private val sound = HashMap<String, MutableList<Int>>()
        private val coreIdx = HashMap<String, MutableList<Int>>()

        init { if (entries.isNotEmpty()) build(entries) }

        val size: Int get() = entries.size

        fun build(all: List<Entry>): Index {
            entries = all.filter { it.parts.core.isNotEmpty() }
            tri.clear(); sound.clear(); coreIdx.clear()
            entries.forEachIndexed { i, e ->
                val core = e.parts.core
                coreIdx.getOrPut(core) { mutableListOf() }.add(i)
                for (g in trigrams(core) + trigrams(skeleton(core)).map { "#$it" }) tri.getOrPut(g) { mutableListOf() }.add(i)
                sound.getOrPut(soundKey(core.split(" ")[0])) { mutableListOf() }.add(i)
            }
            return this
        }

        private fun shortlist(core: String, limit: Int = 60): List<Int> {
            val counts = HashMap<Int, Int>()
            for (g in trigrams(core) + trigrams(skeleton(core)).map { "#$it" }) {
                for (i in tri[g].orEmpty()) counts[i] = (counts[i] ?: 0) + 1
            }
            val ranked = counts.keys.sortedWith(compareBy<Int>({ -counts.getValue(it) }, { it }))
            val out = LinkedHashSet<Int>(ranked.take(limit))
            sound[soundKey(core.split(" ")[0])].orEmpty().take(200).forEach { out.add(it) }
            coreIdx[core].orEmpty().forEach { out.add(it) }
            return out.toList()
        }

        fun score(written: Parts, e: Entry, reading: String): Candidate {
            val sim = nameSimilarity(written.core, e.parts.core)
            var score = 100.0 * sim
            val why = mutableListOf("name %.2f".format(java.util.Locale.ROOT, sim))
            val ws = written.suffix.toSet(); val es = e.parts.suffix.toSet()
            if (ws != es) {
                score -= if (ws.isNotEmpty() && es.isNotEmpty()) 12.0 else 8.0
                why.add("different suffix")
            } else if (ws.isNotEmpty()) {
                score += 3.0; why.add("same suffix")
            }
            if (written.strengths.isNotEmpty() && e.parts.strengths.isNotEmpty()) {
                val total = round(e.parts.strengths.sum(), 4)
                val have = e.parts.strengths.toSet() + e.parts.strengths.filter { it < 1 }.map { round(it * 1000, 4) }
                if (have.containsAll(written.strengths) || written.strengths == listOf(total)) {
                    score += 6.0; why.add("strength exists")
                } else {
                    score -= 15.0; why.add("strength differs")
                }
            }
            val fw = FORM_FAMILY[written.form]; val fe = FORM_FAMILY[e.parts.form]
            if (fw != null && fe != null) {
                if (fw == fe) score += 2.0 else { score -= 10.0; why.add("form differs") }
            }
            return Candidate(e, round(max(0.0, score), 1), sim, reading, why)
        }

        fun match(reading: String, strength: String = "", form: String = ""): MatchResult =
            matchReadings(listOf(reading), strength, form, keepBlank = true)

        /** `readings`: the reader's spellings of one medicine, best first. */
        fun matchReadings(readings0: List<String>, strength: String = "", form: String = "", keepBlank: Boolean = false): MatchResult {
            val readings = if (keepBlank) readings0 else readings0.filter { it.isNotBlank() }
            val asWritten = readings.firstOrNull()?.trim() ?: ""
            val best = LinkedHashMap<Int, Candidate>()
            var writtenFirst: Parts? = null
            readings.take(3).forEachIndexed { rank, r ->
                var p = splitName("$r $strength", form)
                if (p.strengths.isEmpty() && strength.isNotEmpty()) p = Parts(p.core, p.suffix, parseStrengths(strength), p.form)
                if (writtenFirst == null) writtenFirst = p
                if (p.core.isEmpty() || p.core.replace(" ", "").length < 2) return@forEachIndexed
                for (i in shortlist(p.core)) {
                    val c = score(p, entries[i], r)
                    c.score = round(c.score - 2.0 * rank, 1)
                    val old = best[i]
                    if (old == null || c.score > old.score) best[i] = c
                }
            }
            val ranked = best.values.sortedWith(compareBy<Candidate>({ -it.score }, { -it.nameSim }, { it.entry.name }))
            val seen = HashSet<List<Any>>()
            val uniq = ranked.filter { seen.add(it.entry.identity) }
            if (uniq.isEmpty() || uniq[0].score < CONFIRM_SCORE) {
                return MatchResult(asWritten, Band.UNKNOWN, emptyList(), "no catalogue medicine is close to what is written")
            }
            val top = uniq[0]
            val runner = if (uniq.size > 1) uniq[1].score else 0.0
            val strengthBad = "strength differs" in top.why
            val suffixBad = "different suffix" in top.why
            val formBad = "form differs" in top.why
            val wf = writtenFirst
            val writtenHasStrength = wf != null && wf.strengths.isNotEmpty()
            val siblingStrengths = wf != null && !writtenHasStrength && uniq.drop(1).take(3).any {
                it.entry.parts.core == top.entry.parts.core && it.entry.parts.suffix == top.entry.parts.suffix &&
                    it.entry.parts.strengths != top.entry.parts.strengths
            }
            if (top.score >= ACCEPT_SCORE && top.score - runner >= ACCEPT_MARGIN && top.nameSim >= ACCEPT_NAME_SIM &&
                !strengthBad && !suffixBad && !formBad && !siblingStrengths) {
                return MatchResult(asWritten, Band.ACCEPT, listOf(top), "clear match")
            }
            val choices = uniq.take(MAX_CHOICES).filter { it.score >= CONFIRM_SCORE - 4 }
            val reason = when {
                strengthBad -> "the written strength is not made for this medicine"
                suffixBad -> "the closest medicine has a different suffix (such as D, SR or MD)"
                formBad -> "the closest medicine comes in a different form"
                siblingStrengths -> "made in more than one strength and none is written"
                top.score - runner < ACCEPT_MARGIN -> "two or more medicines are close"
                else -> "close, but not close enough to link without asking"
            }
            return MatchResult(asWritten, Band.CONFIRM, choices, reason)
        }
    }

    /** The shared catalogue format (golden/med_catalogue.tsv, and GET /medicines/match-index):
     *  id, name, generic:mg|..., form, source. */
    fun entriesFromTsv(text: String): List<Entry> = text.lines().mapNotNull { line ->
        if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
        val cols = (line.split("\t") + List(5) { "" }).take(5)
        val generics = mutableListOf<String>(); val strengths = mutableListOf<Double>()
        for (part in cols[2].split("|")) {
            val g = part.substringBefore(":").trim()
            val mg = part.substringAfter(":", "").trim()
            if (g.isNotEmpty()) generics.add(g.lowercase())
            if (mg.isNotEmpty()) mg.toDoubleOrNull()?.let { strengths.add(it) }
        }
        val key = if (strengths.isNotEmpty()) generics.zip(strengths).map { (g, s) -> "$g:${s}mg" }.sorted().joinToString("+")
        else generics.sorted().joinToString("+")
        Entry(cols[0], cols[1], generics, strengths, cols[3].trim().uppercase(), key, cols[4].trim())
    }
}
