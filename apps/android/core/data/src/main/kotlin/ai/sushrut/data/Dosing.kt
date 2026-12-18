package ai.sushrut.data

import java.time.LocalTime

/**
 * When in the day a prescribed medicine is taken: which times of day (morning, afternoon, night, bedtime), how much
 * at each, and whether before or after food. Read from the prescription as written ("1-0-1 after food", "BD",
 * "HS", "before breakfast"), or as the person set it while checking. Reminder times follow from it.
 */
object Dosing {
    enum class Slot(val key: String, val at: LocalTime) {
        MORNING("morning", LocalTime.of(8, 0)),
        AFTERNOON("afternoon", LocalTime.of(14, 0)),
        NIGHT("night", LocalTime.of(20, 0)),
        BEDTIME("bedtime", LocalTime.of(22, 0));

        companion object {
            fun of(key: String): Slot? = entries.firstOrNull { it.key == key }

            /** The time of day a reminder time falls in, for labelling a time ("Morning 8:00 AM"). */
            fun around(t: LocalTime): Slot = when {
                t.isBefore(LocalTime.of(12, 0)) -> MORNING
                t.isBefore(LocalTime.of(17, 0)) -> AFTERNOON
                t.isBefore(LocalTime.of(21, 30)) -> NIGHT
                else -> BEDTIME
            }
        }
    }

    enum class Meal(val key: String) {
        BEFORE("before"), AFTER("after"), WITH("with"), EMPTY("empty");

        companion object { fun of(key: String?): Meal? = entries.firstOrNull { it.key == key } }
    }

    /** One time of day and how much ("1", "½", "2"). */
    data class Dose(val slot: Slot, val amount: String = "1")

    data class Schedule(val doses: List<Dose>, val meal: Meal?) {
        val slots: List<Slot> get() = doses.map { it.slot }
        /** Units a day (½ counts as half), for working out what a course costs; null when nothing is known. */
        val perDay: Double? get() = doses.takeIf { it.isNotEmpty() }?.sumOf { amount(it.amount) ?: 1.0 }
    }

    private val pattern = Regex("""^\s*([0-9½¼]+(?:\.5)?)\s*[-–x×]\s*([0-9½¼]+(?:\.5)?)\s*[-–x×]\s*([0-9½¼]+(?:\.5)?)(?:\s*[-–x×]\s*([0-9½¼]+(?:\.5)?))?""")

    fun amount(s: String): Double? = when (s) {
        "½" -> 0.5; "¼" -> 0.25
        else -> s.replace("½", ".5").replace("¼", ".25").toDoubleOrNull()
    }

    /** Times of day as written. "1-0-1" is morning-afternoon-night (with a fourth part, bedtime); Latin
     *  abbreviations and plain words too. Empty when it can't tell (then the person picks). */
    fun doses(frequency: String): List<Dose> {
        val f = frequency.lowercase().trim()
        pattern.find(f)?.let { g ->
            val parts = g.groupValues.drop(1).filter { it.isNotEmpty() }
            val slots = if (parts.size == 4) Slot.entries else listOf(Slot.MORNING, Slot.AFTERNOON, Slot.NIGHT)
            return slots.zip(parts).filter { (_, a) -> (amount(a) ?: 0.0) > 0.0 }.map { (s, a) -> Dose(s, a) }
        }
        val slots = when {
            Regex("""\b(qid|qds|four times|4 times)\b""").containsMatchIn(f) -> Slot.entries
            Regex("""\b(tds|tid|thrice|three times|3 times)\b""").containsMatchIn(f) -> listOf(Slot.MORNING, Slot.AFTERNOON, Slot.NIGHT)
            Regex("""\b(bd|bid|twice|two times|2 times)\b""").containsMatchIn(f) -> listOf(Slot.MORNING, Slot.NIGHT)
            Regex("""\b(hs|at bedtime|bedtime|at night|night)\b""").containsMatchIn(f) -> listOf(Slot.BEDTIME)
            Regex("""\b(od|qd|once|daily|every morning|morning)\b""").containsMatchIn(f) -> listOf(Slot.MORNING)
            else -> emptyList()
        }
        return slots.map { Dose(it) }
    }

    /** Before or after food, from any of the written parts ("after food", "AC", "empty stomach", "khane ke baad"). */
    fun meal(vararg written: String): Meal? {
        val t = written.joinToString(" ").lowercase()
        return when {
            Regex("""empty stomach|khali pet|खाली पेट""").containsMatchIn(t) -> Meal.EMPTY
            Regex("""\bbefore\s+(food|meals?|breakfast|lunch|dinner|eating)|\b(ac|a\.c\.|bbf)\b|khane se pehle|खाने से पहले|भोजन से पहले""").containsMatchIn(t) -> Meal.BEFORE
            Regex("""\bafter\s+(food|meals?|breakfast|lunch|dinner|eating)|\b(pc|p\.c\.)\b|khane ke baad|खाने के बाद|भोजन के बाद""").containsMatchIn(t) -> Meal.AFTER
            Regex("""\bwith\s+(food|meals?|milk|breakfast|lunch|dinner)""").containsMatchIn(t) -> Meal.WITH
            else -> null
        }
    }

    /** The schedule shown and reminded: what the person set while checking, else what the prescription says. */
    fun schedule(m: RxMedicine): Schedule {
        val written = doses(m.frequency)
        val doses = if (m.slots.isNotEmpty())
            m.slots.mapNotNull(Slot::of).distinct().sorted().map { s -> written.firstOrNull { it.slot == s } ?: Dose(s) }
        else written
        val meal = if (m.meal != null) Meal.of(m.meal) else meal(m.timing, m.instructions, m.frequency)
        return Schedule(doses, meal)
    }

    /** Reminder times: each time of day's usual hour, half an hour earlier when it is taken before food and an hour
     *  earlier on an empty stomach (bedtime doses are not moved). */
    fun times(s: Schedule): List<LocalTime> = s.slots.map { slot ->
        when {
            slot == Slot.BEDTIME -> slot.at
            s.meal == Meal.BEFORE -> slot.at.minusMinutes(30)
            s.meal == Meal.EMPTY -> slot.at.minusMinutes(60)
            else -> slot.at
        }
    }.distinct().sorted()

    fun times(m: RxMedicine): List<LocalTime> = times(schedule(m))
}
