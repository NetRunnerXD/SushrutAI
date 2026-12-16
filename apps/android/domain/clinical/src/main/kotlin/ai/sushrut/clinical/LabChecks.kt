package ai.sushrut.clinical

import kotlin.math.abs

/**
 * Plausibility checks on lab values read from a report: a port of services/api/app/clinical/lab_checks.py, tested
 * against the same cases (src/test/resources/golden/lab_checks.jsonl).
 *
 * A reader can drop a decimal point, read "11.2" as "112", or put a value on the wrong row. A check marks a value that
 * cannot be right so the person looks at it again against the report. It never changes a value and never says
 * anything about health. Codes: implausible, unit, indices, differential (see the Python module for what each means).
 */
object LabChecks {
    const val VERSION = "labcheck-1.0"

    /** Test-name patterns to LOINC codes, in the same order as services/api/app/clinical/labs.py LOINC. */
    private val LOINC: List<Pair<Regex, String>> = listOf(
        """h(a)?emoglobin|\bhb\b|\bhgb\b""" to "718-7",
        """total (wbc|leu[ck]ocyte)|\btlc\b|\bwbc\b|white blood cell""" to "6690-2",
        """platelet|\bplt\b""" to "777-3",
        """\brbc\b|red blood cell|erythrocyte count""" to "789-8",
        """\bpcv\b|h(a)?ematocrit|\bhct\b""" to "4544-3",
        """\bmcv\b""" to "787-2",
        """\bmch\b(?!c)""" to "785-6",
        """\bmchc\b""" to "786-4",
        """absolute neutrophil|\banc\b""" to "751-8",
        """absolute lymphocyte|\balc\b""" to "731-0",
        """absolute monocyte|\bamc\b""" to "742-7",
        """absolute eosinophil|\baec\b""" to "711-2",
        """neutrophil|polymorph""" to "770-8",
        """lymphocyte""" to "736-9",
        """eosinophil""" to "713-8",
        """monocyte""" to "5905-5",
        """basophil""" to "706-2",
        """\brdw\b|red (cell|blood cell) distribution""" to "788-0",
        """\bmpv\b|mean platelet volume""" to "32623-1",
        """\besr\b|erythrocyte sedimentation""" to "4537-7",
        """fasting (blood |plasma )?(glucose|sugar)|\bfbs\b|\bfpg\b""" to "1558-6",
        """(post ?prandial|\bpp\b|\bppbs\b).*(glucose|sugar)|\bppbs\b""" to "1521-4",
        """random (blood )?(glucose|sugar)|\brbs\b""" to "2345-7",
        """hba1c|glycated h(a)?emoglobin|glycosylated""" to "4548-4",
        """(serum )?creatinine""" to "2160-0",
        """\bbun\b|blood urea nitrogen""" to "3094-0",
        """(blood |serum )?urea\b""" to "3091-6",
        """uric acid""" to "3084-1",
        """\begfr\b|estimated gfr""" to "62238-1",
        """sodium|\bna\+?\b""" to "2951-2",
        """potassium|\bk\+?\b""" to "2823-3",
        """chloride|\bcl-?\b""" to "2075-0",
        """calcium""" to "17861-6",
        """total bilirubin|bilirubin,? total|bilirubin total""" to "1975-2",
        """direct bilirubin|bilirubin,? direct|conjugated""" to "1968-7",
        """\bsgpt\b|\balt\b|alanine""" to "1742-6",
        """\bsgot\b|\bast\b|aspartate""" to "1920-8",
        """alkaline phosphatase|\balp\b""" to "6768-6",
        """\bggt\b|gamma""" to "2324-2",
        """albumin""" to "1751-7",
        """total protein""" to "2885-2",
        """total cholesterol|cholesterol,? total|^cholesterol""" to "2093-3",
        """\bhdl\b""" to "2085-9",
        """\bldl\b""" to "13457-7",
        """triglyceride""" to "2571-8",
        """\btsh\b|thyroid stimulating""" to "3016-3",
        """free t4|\bft4\b""" to "3024-7",
        """free t3|\bft3\b""" to "3051-0",
        """\bt4\b|thyroxine""" to "3026-2",
        """\bt3\b|triiodothyronine""" to "3053-6",
        """vitamin d|25.?oh|25.?hydroxy""" to "1989-3",
        """vitamin b.?12|cobalamin""" to "2132-9",
        """ferritin""" to "2276-4",
        """serum iron|\biron\b""" to "2498-4",
        """\btibc\b""" to "2500-7",
        """\bcrp\b|c.reactive""" to "1988-5",
        """\bpsa\b""" to "2857-1"
    ).map { (p, c) -> Regex(p, RegexOption.IGNORE_CASE) to c }

    private val squash1 = Regex("""\b([A-Za-z])[.\s]+(?=[A-Za-z]\b)""")
    private val squash2 = Regex("""(?<=\b[A-Z])\.(?=\s|$)""")

    /** The LOINC code for a test name as printed ("M.C.H.C." reads as MCHC), or null. */
    fun loincFor(name: String): String? {
        val squashed = squash2.replace(squash1.replace(name, "$1"), "")
        return LOINC.firstOrNull { (re, _) -> re.containsMatchIn(squashed) || re.containsMatchIn(name) }?.second
    }

    private class Scale(val lo: Double, val hi: Double, val units: Set<String>?)
    private fun sc(lo: Number, hi: Number, vararg units: String) =
        Scale(lo.toDouble(), hi.toDouble(), if (units.isEmpty()) null else units.toSet())

    private val SCALES: Map<String, List<Scale>> = mapOf(
        "718-7" to listOf(sc(2, 25, "g/dl"), sc(20, 250, "g/l")),
        "6690-2" to listOf(sc(0.1, 500_000)),
        "777-3" to listOf(sc(0.01, 2_000_000)),
        "789-8" to listOf(sc(0.5, 9)),
        "4544-3" to listOf(sc(5, 75, "%"), sc(0.05, 0.75, "l/l")),
        "787-2" to listOf(sc(40, 160)),
        "785-6" to listOf(sc(10, 60)),
        "786-4" to listOf(sc(20, 45, "g/dl", "%"), sc(200, 450, "g/l")),
        "770-8" to listOf(sc(0, 100, "%")), "736-9" to listOf(sc(0, 100, "%")), "713-8" to listOf(sc(0, 100, "%")),
        "5905-5" to listOf(sc(0, 100, "%")), "706-2" to listOf(sc(0, 100, "%")),
        "4537-7" to listOf(sc(0, 160)),
        "1558-6" to listOf(sc(10, 1500, "mg/dl"), sc(0.5, 85, "mmol/l")),
        "1521-4" to listOf(sc(10, 1500, "mg/dl"), sc(0.5, 85, "mmol/l")),
        "2345-7" to listOf(sc(10, 1500, "mg/dl"), sc(0.5, 85, "mmol/l")),
        "4548-4" to listOf(sc(3, 20, "%"), sc(9, 190, "mmol/mol")),
        "2160-0" to listOf(sc(0.1, 25, "mg/dl"), sc(8, 2200, "umol/l")),
        "3091-6" to listOf(sc(2, 500, "mg/dl"), sc(0.5, 80, "mmol/l")),
        "3094-0" to listOf(sc(1, 250, "mg/dl"), sc(0.3, 90, "mmol/l")),
        "3084-1" to listOf(sc(0.5, 25, "mg/dl"), sc(30, 1500, "umol/l")),
        "2951-2" to listOf(sc(100, 190, "mmol/l", "meq/l")),
        "2823-3" to listOf(sc(1.5, 10, "mmol/l", "meq/l")),
        "2075-0" to listOf(sc(60, 150, "mmol/l", "meq/l")),
        "17861-6" to listOf(sc(3, 20, "mg/dl"), sc(0.8, 5, "mmol/l")),
        "1975-2" to listOf(sc(0, 50, "mg/dl"), sc(0, 850, "umol/l")),
        "1968-7" to listOf(sc(0, 40, "mg/dl"), sc(0, 700, "umol/l")),
        "1742-6" to listOf(sc(1, 20_000)), "1920-8" to listOf(sc(1, 20_000)),
        "6768-6" to listOf(sc(5, 5000)),
        "1751-7" to listOf(sc(0.5, 7, "g/dl"), sc(5, 70, "g/l")),
        "2885-2" to listOf(sc(2, 15, "g/dl"), sc(20, 150, "g/l")),
        "2093-3" to listOf(sc(30, 1000, "mg/dl"), sc(0.8, 26, "mmol/l")),
        "2085-9" to listOf(sc(5, 200, "mg/dl"), sc(0.1, 5.2, "mmol/l")),
        "13457-7" to listOf(sc(5, 800, "mg/dl"), sc(0.1, 20, "mmol/l")),
        "2571-8" to listOf(sc(10, 10_000, "mg/dl"), sc(0.1, 113, "mmol/l")),
        "3016-3" to listOf(sc(0, 500)),
        "1989-3" to listOf(sc(1, 300, "ng/ml"), sc(2, 750, "nmol/l")),
        "2132-9" to listOf(sc(20, 5000, "pg/ml"), sc(15, 3700, "pmol/l")),
        "1988-5" to listOf(sc(0, 600, "mg/l"), sc(0, 60, "mg/dl")),
    )
    private val DIFFERENTIAL = listOf("770-8", "736-9", "713-8", "5905-5", "706-2")
    private val ORDER = listOf("implausible", "unit", "indices", "differential")

    fun normUnit(unit: String?): String {
        var u = (unit ?: "").lowercase().replace("µ", "u").replace("μ", "u").replace(" ", "")
        u = u.replace(Regex("""gms?(?=/|%|$)"""), "g")
        u = u.replace(Regex("""mcmol|micromol"""), "umol")
        u = u.replace(Regex("""lit(re|er)s?$|ltr$"""), "l")
        return mapOf("g%" to "g/dl", "mg%" to "mg/dl", "meq/litre" to "meq/l")[u] ?: u
    }

    private fun Scale.has(v: Double) = v in lo..hi

    fun valueCheck(code: String?, value: Double?, unit: String?): String? {
        val scales = SCALES[code ?: ""] ?: return null
        if (value == null) return null
        val u = normUnit(unit)
        val own = if (u.isNotEmpty()) scales.filter { it.units != null && u in it.units } else emptyList()
        if (own.isNotEmpty()) {
            if (own.any { it.has(value) }) return null
            return if (scales.any { it.has(value) }) "unit" else "implausible"
        }
        if (u.isNotEmpty() && scales.all { it.units != null }) return null  // a unit this check does not know
        return if (scales.any { it.has(value) }) null else "implausible"
    }

    data class Row(val code: String?, val value: Double?, val unit: String?)

    private fun off(a: Double, b: Double, tol: Double = 0.10) = abs(a - b) > tol * maxOf(abs(b), 1e-9)

    /** One code or null per row, in the same order. */
    fun checkRows(rows: List<Row>): List<String?> {
        val out = rows.map { mutableSetOf<String>() }
        rows.forEachIndexed { i, r -> valueCheck(r.code, r.value, r.unit)?.let { out[i].add(it) } }

        fun first(code: String, okUnits: Set<String>, lo: Double, hi: Double): Pair<Int, Double>? {
            rows.forEachIndexed { i, r ->
                val v = r.value
                if (r.code == code && v != null && (r.unit.isNullOrEmpty() || normUnit(r.unit) in okUnits) &&
                    v in lo..hi && out[i].isEmpty()) return i to v
            }
            return null
        }
        val hb = first("718-7", setOf("g/dl"), 2.0, 25.0)
        val pcv = first("4544-3", setOf("%"), 5.0, 75.0)
        val rbc = first("789-8", setOf("10^6/ul", "mill/cumm", "million/cumm", "10^6/mm3", "x10^6/ul", "10^12/l"), 0.5, 9.0)
        val relations = mutableListOf<Triple<Pair<Int, Double>?, Double, List<Pair<Int, Double>>>>()
        if (hb != null && pcv != null) relations += Triple(first("786-4", setOf("g/dl", "%"), 20.0, 45.0), hb.second / pcv.second * 100, listOf(hb, pcv))
        if (pcv != null && rbc != null) relations += Triple(first("787-2", setOf("fl"), 40.0, 160.0), pcv.second / rbc.second * 10, listOf(pcv, rbc))
        if (hb != null && rbc != null) relations += Triple(first("785-6", setOf("pg"), 10.0, 60.0), hb.second / rbc.second * 10, listOf(hb, rbc))
        for ((printed, computed, inputs) in relations) {
            if (printed != null && off(computed, printed.second)) (listOf(printed) + inputs).forEach { out[it.first].add("indices") }
        }

        val diff = linkedMapOf<String, Pair<Int, Double>>()
        rows.forEachIndexed { i, r ->
            val v = r.value
            if (r.code in DIFFERENTIAL && r.code !in diff && v != null && normUnit(r.unit) in setOf("", "%") && out[i].isEmpty())
                diff[r.code!!] = i to v
        }
        if (diff.size >= 4 && "770-8" in diff && "736-9" in diff) {
            val total = diff.values.sumOf { it.second }
            if (total < 95 || total > 105) diff.values.forEach { out[it.first].add("differential") }
        }
        return out.map { s -> ORDER.firstOrNull { it in s } }
    }
}
