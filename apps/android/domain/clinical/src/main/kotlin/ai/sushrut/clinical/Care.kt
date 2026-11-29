package ai.sushrut.clinical

import ai.sushrut.clinical.data.CareData
import ai.sushrut.clinical.data.CareItem
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Port of `care/schedules.py`: India's child immunisation schedule and antenatal check-ups. */
data class CareStatus(
    val item: CareItem,
    val dueFrom: LocalDate,
    val dueBy: LocalDate,
    val status: String,           // done | overdue | due | soon | upcoming
    val doneOn: LocalDate?,
)

object CareSchedule {
    const val CHILD_UNTIL_YEARS = 17

    /** Python's round() rounds halves to even; Math.rint does the same. */
    private fun days(d: Double) = Math.rint(d).toLong()

    fun status(item: CareItem, origin: LocalDate, today: LocalDate, done: Map<String, LocalDate>, soonDays: Int = 30): CareStatus {
        var start = origin.plusDays(days(item.start))
        val end = origin.plusDays(days(item.end))
        if (item.code == "td2") done["td1"]?.let { td1 -> start = maxOf(start, td1.plusDays(28)) }   // ≥ 4 weeks after the actual Td-1
        val st = when {
            item.code in done -> "done"
            today.isAfter(end) -> "overdue"
            !today.isBefore(start) -> "due"
            ChronoUnit.DAYS.between(today, start) <= soonDays -> "soon"
            else -> "upcoming"
        }
        return CareStatus(item, start, end, st, done[item.code])
    }

    fun child(dob: LocalDate, today: LocalDate, done: Map<String, LocalDate>) = CareData.CHILD.map { status(it, dob, today, done) }
    fun pregnancy(lmp: LocalDate, today: LocalDate, done: Map<String, LocalDate>) = CareData.PREGNANCY.map { status(it, lmp, today, done) }

    /** Children get the vaccine schedule until 17; an active pregnancy (≤ 44 weeks) gets the check-ups. */
    fun isChild(dob: LocalDate, today: LocalDate) = ChronoUnit.DAYS.between(dob, today) < CHILD_UNTIL_YEARS * 365.25
    fun pregnancyWeeks(lmp: LocalDate, today: LocalDate) = (ChronoUnit.DAYS.between(lmp, today) / 7).toInt()
    fun dueDate(lmp: LocalDate): LocalDate = lmp.plusDays(280)
}
