package ai.sushrut.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class HealthLogicTest {
    private val start = LocalDate.of(2026, 11, 1)
    private fun reminder(end: LocalDate? = null, active: Boolean = true) =
        Reminder(1, SELF, ReminderDetails("Paracetamol"), Times.parse("20:00,08:00"), start, end, active)

    @Test fun `times parse sorted and format back`() {
        assertEquals(listOf(LocalTime.of(8, 0), LocalTime.of(20, 0)), Times.parse(" 20:00, 08:00 ,bad,08:00"))
        assertEquals("08:00,20:00", Times.format(listOf(LocalTime.of(20, 0), LocalTime.of(8, 0))))
    }

    @Test fun `next dose is later today, then tomorrow morning`() {
        val r = reminder()
        assertEquals(LocalDateTime.of(2026, 11, 3, 20, 0), r.nextDose(LocalDateTime.of(2026, 11, 3, 9, 0)))
        assertEquals(LocalDateTime.of(2026, 11, 4, 8, 0), r.nextDose(LocalDateTime.of(2026, 11, 3, 20, 0)))
    }

    @Test fun `no doses before start, after end, or while paused`() {
        assertEquals(LocalDateTime.of(2026, 11, 1, 8, 0), reminder().nextDose(LocalDateTime.of(2026, 10, 30, 12, 0)))
        assertNull(reminder(end = LocalDate.of(2026, 11, 5)).nextDose(LocalDateTime.of(2026, 11, 5, 21, 0)))
        assertNull(reminder(active = false).nextDose(LocalDateTime.of(2026, 11, 3, 7, 0)))
        assertTrue(reminder(end = LocalDate.of(2026, 11, 5)).dosesOn(LocalDate.of(2026, 11, 6)).isEmpty())
    }

    @Test fun `care plan picks child schedule, pregnancy, or nothing`() {
        val today = LocalDate.of(2026, 11, 29)
        val baby = CareRepository.build(Profile(dob = "2026-09-01"), emptyMap(), today)
        assertNotNull(baby.child); assertNull(baby.pregnancy)
        assertTrue(baby.attention.isNotEmpty())   // 6/10-week vaccines are due or overdue by 3 months

        val adult = CareRepository.build(Profile(dob = "1980-01-01"), emptyMap(), today)
        assertNull(adult.child); assertTrue(adult.hasDob)

        val preg = CareRepository.build(Profile(sex = "female", lmp = "2026-08-30"), emptyMap(), today)
        assertEquals(13, preg.pregnancyWeeks); assertEquals(LocalDate.of(2027, 6, 6), preg.dueDate)

        val old = CareRepository.build(Profile(lmp = "2025-01-01"), emptyMap(), today)   // > 44 weeks: not pregnant any more
        assertNull(old.pregnancy)
    }

    @Test fun `profile age follows date of birth`() {
        assertEquals(6, Profile(dob = "2020-05-10", ageYears = 3).age(LocalDate.of(2026, 11, 29)))
        assertEquals(3, Profile(ageYears = 3).age())
    }
}
