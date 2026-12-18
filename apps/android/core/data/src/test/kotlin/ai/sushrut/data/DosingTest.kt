package ai.sushrut.data

import ai.sushrut.data.Dosing.Meal
import ai.sushrut.data.Dosing.Slot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalTime

class DosingTest {
    private fun t(vararg hm: Int) = hm.toList().chunked(2).map { LocalTime.of(it[0], it[1]) }

    @Test fun `times of day as written`() {
        assertEquals(listOf(Slot.MORNING, Slot.NIGHT), Dosing.doses("1-0-1").map { it.slot })
        assertEquals(listOf(Slot.MORNING, Slot.AFTERNOON, Slot.NIGHT), Dosing.doses("TDS x 5 days").map { it.slot })
        assertEquals(listOf(Slot.BEDTIME), Dosing.doses("HS").map { it.slot })
        assertEquals(listOf(Slot.MORNING, Slot.BEDTIME), Dosing.doses("1-0-0-1").map { it.slot })
        assertEquals(listOf("½", "1"), Dosing.doses("½-0-1").map { it.amount })
        assertEquals(emptyList<Dosing.Dose>(), Dosing.doses("SOS if fever"))
    }

    @Test fun `before or after food`() {
        assertEquals(Meal.AFTER, Dosing.meal("1-0-1 after food"))
        assertEquals(Meal.BEFORE, Dosing.meal("", "before breakfast"))
        assertEquals(Meal.BEFORE, Dosing.meal("AC"))
        assertEquals(Meal.EMPTY, Dosing.meal("on an empty stomach"))
        assertEquals(Meal.AFTER, Dosing.meal("खाने के बाद"))
        assertEquals(Meal.WITH, Dosing.meal("with milk"))
        assertNull(Dosing.meal("1-0-1"))
    }

    @Test fun `reminder times follow the time of day and food`() {
        val metformin = RxMedicine("Metformin", "500 mg", frequency = "1-0-1", timing = "after food")
        assertEquals(t(8, 0, 20, 0), Dosing.times(metformin))
        val pantoprazole = RxMedicine("Pantoprazole", "40 mg", frequency = "1-0-0", timing = "before breakfast")
        assertEquals(t(7, 30), Dosing.times(pantoprazole))
        assertEquals(t(7, 0), Dosing.times(pantoprazole.copy(meal = "empty")))
        assertEquals(t(22, 0), Dosing.times(RxMedicine("Clonazepam", frequency = "HS", timing = "before food")))
    }

    @Test fun `what the person set wins over what is written`() {
        val m = RxMedicine("Metformin", frequency = "½-0-1", timing = "after food", slots = listOf("night", "morning", "afternoon"), meal = "with")
        val s = Dosing.schedule(m)
        assertEquals(listOf(Slot.MORNING, Slot.AFTERNOON, Slot.NIGHT), s.slots)
        assertEquals(listOf("½", "1", "1"), s.doses.map { it.amount })
        assertEquals(Meal.WITH, s.meal)
        assertEquals(2.5, s.perDay!!, 1e-9)
    }

    @Test fun `a time is labelled with its time of day`() {
        assertEquals(Slot.MORNING, Slot.around(LocalTime.of(7, 30)))
        assertEquals(Slot.AFTERNOON, Slot.around(LocalTime.of(14, 0)))
        assertEquals(Slot.NIGHT, Slot.around(LocalTime.of(20, 0)))
        assertEquals(Slot.BEDTIME, Slot.around(LocalTime.of(22, 0)))
    }
}
