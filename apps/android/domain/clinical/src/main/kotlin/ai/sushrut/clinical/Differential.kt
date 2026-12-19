package ai.sushrut.clinical

import ai.sushrut.clinical.data.RoutingData
import ai.sushrut.clinical.data.ConversationData

/** Port of `conversation/differential.py` — the running list of possible conditions, revised every turn. */
data class PossibleCondition(
    val name: String,
    val nameEn: String = name,
    val likelihood: String? = "moderate",
    val urgency: String? = null,
    val supporting: List<String> = emptyList(),
    val against: List<String> = emptyList(),
)

data class DifferentialItem(val condition: PossibleCondition, val trend: String, val status: String) // trend new|up|down|same; status active|less_likely

data class WorkingDifferential(
    val conditions: List<DifferentialItem>,
    val updatedThisTurn: Boolean,
    val changed: Boolean,
    val stage: String?,
    val note: String = "Possibilities that match your symptoms so far. A doctor confirms after examination.",
)

/** What doctor/tests were last spoken, stored with the assistant turn so they are only repeated on change. */
/** What the consultation has already told the person about the doctor, tests and how soon ([urgency]). */
data class RoutingSaid(val doctor: String, val tests: List<String>, val urgency: String? = null)

object Differential {
    private fun key(c: PossibleCondition) = c.nameEn.ifEmpty { c.name }.trim().lowercase()

    private fun canon(k: String): String {
        var s = k
        for (q in ConversationData.QUALIFIERS) s = s.replace(q, "")
        return s.replace("(", " ").replace(")", " ").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun match(k: String, keys: Iterable<String>): String? {
        val ck = canon(k)
        for (o in keys) {
            val co = canon(o)
            if (ck == co || (ck.length > 4 && ck in co) || (co.length > 4 && co in ck)) return o
        }
        return null
    }

    /** Most recent differential (or raw possible conditions) from earlier assistant turns, oldest first in [assistantTurns]. */
    fun previousDifferential(assistantTurns: List<Pair<WorkingDifferential?, List<PossibleCondition>>>): List<PossibleCondition> {
        for ((wd, conds) in assistantTurns.asReversed()) {
            if (wd != null && wd.conditions.isNotEmpty()) return wd.conditions.filter { it.status != "less_likely" }.map { it.condition }
            val named = conds.filter { key(it).isNotEmpty() }
            if (named.isNotEmpty()) return named
        }
        return emptyList()
    }

    /** prev = the previous turn's active conditions (status != less_likely), most likely first. */
    fun build(current: List<PossibleCondition>, previous: List<PossibleCondition>, stage: String? = null, maxItems: Int = 5): WorkingDifferential? {
        val cur = current.filter { key(it).isNotEmpty() }
        val prev = previous.filter { key(it).isNotEmpty() }
        if (prev.isEmpty() && cur.isEmpty()) return null
        val prevRank = LinkedHashMap<String, Int>().apply { prev.forEachIndexed { i, c -> putIfAbsent(key(c), i) } }
        val out = mutableListOf<DifferentialItem>()
        val seen = LinkedHashSet<String>()
        val source = cur.ifEmpty { prev }
        source.forEachIndexed { i, c ->
            val k = key(c)
            if (match(k, seen) != null) return@forEachIndexed
            seen += k
            val pk = match(k, prevRank.keys)
            if (pk != null) seen += pk
            val trend = when {
                cur.isEmpty() -> "same"
                pk == null -> "new"
                i < prevRank.getValue(pk) -> "up"
                i > prevRank.getValue(pk) -> "down"
                else -> "same"
            }
            out += DifferentialItem(c.copy(likelihood = c.likelihood?.ifEmpty { null } ?: "moderate",
                supporting = c.supporting.take(4), against = c.against.take(3)), trend, "active")
        }
        if (cur.isNotEmpty()) for (c in prev) {
            if (match(key(c), seen) == null && out.size < maxItems + 2) { seen += key(c); out += DifferentialItem(c, "down", "less_likely") }
        }
        val active = out.filter { it.status == "active" }.take(maxItems)
        val less = out.filter { it.status == "less_likely" }.take(2)
        val changed = active.any { it.trend in setOf("new", "up", "down") } || less.isNotEmpty()
        return WorkingDifferential(active + less, cur.isNotEmpty(), changed, stage)
    }

    fun differentialLine(wd: WorkingDifferential?, lang: String, reply: String): String? {
        if (wd == null || !wd.changed) return null
        val active = wd.conditions.filter { it.status == "active" }.take(2)
        if (active.isEmpty()) return null
        val low = reply.lowercase()
        val lead = active[0].condition
        if (listOf(lead.name, lead.nameEn).any { it.isNotEmpty() && it.lowercase().take(10) in low }) return null
        val names = active.map { it.condition.name.ifEmpty { it.condition.nameEn } }
        val joined = if (names.size == 1) names[0] else when (lang) {
            "bn" -> "${names[0]} বা ${names[1]}"; "hi" -> "${names[0]} या ${names[1]}"; else -> "${names[0]} or ${names[1]}"
        }
        return when (lang) {
            "bn" -> "এখন পর্যন্ত যা বলেছেন, তাতে সবচেয়ে কাছাকাছি মিল $joined-এর সাথে। ডাক্তার পরীক্ষা করে নিশ্চিত করবেন।"
            "hi" -> "अब तक की बातों से यह सबसे ज़्यादा $joined से मेल खाता है। डॉक्टर जांच करके पक्का करेंगे।"
            else -> "From what you've told me so far, this most closely matches $joined. A doctor can confirm it after an examination."
        }
    }

    private fun short(name: String) = name.replace(Regex("\\s*\\([^()]*\\)"), "").trim()

    /** One sentence naming the specialist and key tests; only when first identified or changed. */
    fun routingLine(routing: Routing?, investigations: List<Investigation>, lang: String, reply: String,
                    previouslySaid: RoutingSaid?): Pair<String?, RoutingSaid?> {
        if (routing == null || routing.qualificationTier == "emergency") return null to null
        val doctor = routing.doctorTitle.trim()
        if (doctor.isEmpty()) return null to null
        val qual = short(routing.recommendedQualification)
        val tests = if (routing.everyday) emptyList() else investigations.filter { it.priority in setOf("Routine", "Urgent") && it.name.isNotEmpty() }.map { short(it.name) }.take(3)
        val said = RoutingSaid(doctor, tests, routing.urgency)
        // Said once: repeated only when it materially changes (another specialist, other tests, or more urgent)
        if (!changed(previouslySaid, said)) return null to previouslySaid
        val nameDoctor = short(doctor).split(" ")[0].lowercase() !in reply.lowercase()
        if (routing.everyday) return (if (nameDoctor) RoutingData.EVERYDAY_LINE[lang] ?: RoutingData.EVERYDAY_LINE.getValue("en") else null) to said
        val urgent = routing.urgency == "priority"
        val parts = mutableListOf<String>()
        when (lang) {
            "bn" -> {
                val whenText = if (urgent) "আগামী ২৪–৪৮ ঘণ্টার মধ্যে" else "এক সপ্তাহের মধ্যে"
                if (nameDoctor) parts += "$whenText একজন $doctor ($qual) দেখান।"
                if (tests.isNotEmpty()) parts += "যে পরীক্ষাগুলো সাহায্য করতে পারে: ${tests.joinToString(", ")}।"
            }
            "hi" -> {
                val whenText = if (urgent) "अगले 24–48 घंटों में" else "एक हफ़्ते के अंदर"
                if (nameDoctor) parts += "$whenText किसी $doctor ($qual) को दिखाएँ।"
                if (tests.isNotEmpty()) parts += "ये जाँचें मदद कर सकती हैं: ${tests.joinToString(", ")}।"
            }
            else -> {
                val whenText = if (urgent) "within the next 24–48 hours" else "within the next week"
                if (nameDoctor) parts += if (routing.confidence == "best_guess")
                    "The most suitable doctor is a $doctor ($qual) — please see one $whenText." else "Please see a $doctor ($qual) $whenText."
                if (tests.isNotEmpty()) parts += "Tests that may help: ${tests.joinToString(", ")}."
            }
        }
        return parts.joinToString(" ").trim().ifEmpty { null } to said
    }

    /** The doctor, tests and urgency as the consultation would tell them for [routing] (null: nothing to tell). */
    fun routingSaidFor(routing: Routing?, investigations: List<Investigation>): RoutingSaid? {
        if (routing == null || routing.qualificationTier == "emergency") return null
        val doctor = routing.doctorTitle.trim().ifEmpty { return null }
        val tests = if (routing.everyday) emptyList() else investigations.filter { it.priority in setOf("Routine", "Urgent") && it.name.isNotEmpty() }.map { short(it.name) }.take(3)
        return RoutingSaid(doctor, tests, routing.urgency)
    }

    private val URGENCY_RANK = mapOf("routine" to 0, "soon" to 1, "priority" to 2, "urgent" to 3, "emergency" to 4)

    /**
     * True when [now] is worth telling again after [before]: a different specialist, different tests, or a rise in
     * urgency. Being less urgent, or the same, is not news (it was repeated every turn).
     */
    fun changed(before: RoutingSaid?, now: RoutingSaid?): Boolean {
        if (now == null) return false
        if (before == null) return true
        if (before.doctor != now.doctor) return true
        if (now.tests.toSet() != before.tests.toSet() && !before.tests.containsAll(now.tests)) return true
        val b = URGENCY_RANK[before.urgency] ?: 0; val n = URGENCY_RANK[now.urgency] ?: 0
        return before.urgency != null && n > b
    }

    /** Put the sentence before the reply's closing question, so the turn still ends by asking. */
    fun weaveIntoReply(reply: String, line: String?): String {
        if (line.isNullOrEmpty()) return reply
        val text = reply.trimEnd()
        val base = QuestionLoop.dropTrailingQuestions(text)
        val tail = if (text.startsWith(base)) text.substring(base.length).trim() else ""
        return "$base\n\n$line" + if (tail.isNotEmpty()) " $tail" else ""
    }
}
