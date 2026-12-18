package ai.sushrut.clinical

import ai.sushrut.clinical.LabPanels.Panel
import ai.sushrut.clinical.LabPanels.Row
import ai.sushrut.clinical.LabPanels.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same rules as the server's readout (services/api/app/clinical/readout.py). */
class LabPanelsTest {
    @Test fun `tests go in their panel`() {
        assertEquals(Panel.SUGAR, LabPanels.panelOf("HbA1c"))
        assertEquals(Panel.SUGAR, LabPanels.panelOf("Fasting glucose"))
        assertEquals(Panel.BLOOD_COUNT, LabPanels.panelOf("Haemoglobin"))
        assertEquals(Panel.KIDNEY, LabPanels.panelOf("Serum Creatinine"))
        assertEquals(Panel.KIDNEY, LabPanels.panelOf("Potassium"))
        assertEquals(Panel.LIPIDS, LabPanels.panelOf("LDL cholesterol"))
        assertEquals(Panel.THYROID, LabPanels.panelOf("TSH"))
        assertEquals(Panel.OTHER, LabPanels.panelOf("Widal test"))
    }

    @Test fun `bar position, middle half is the usual range`() {
        assertEquals(0.25, LabPanels.barPosition(70.0, 70.0, 100.0)!!, 1e-9)
        assertEquals(0.75, LabPanels.barPosition(100.0, 70.0, 100.0)!!, 1e-9)
        assertEquals(1.0, LabPanels.barPosition(400.0, 70.0, 100.0)!!, 1e-9)
        assertEquals(1.0, LabPanels.barPosition(138.0, null, 100.0)!!, 1e-9)   // "below 100": left three quarters
        assertEquals(0.375, LabPanels.barPosition(50.0, null, 100.0)!!, 1e-9)
        assertNull(LabPanels.barPosition(5.0, null, null))
    }

    @Test fun `how far out and status`() {
        assertEquals(Status.HIGH, LabPanels.status(142.0, 70.0, 100.0, null))
        assertEquals(Status.LOW, LabPanels.status(9.0, 13.0, 17.0, null))
        assertEquals(Status.HIGH, LabPanels.status(90.0, 70.0, 100.0, "H"))      // the report's own mark wins
        assertEquals(Status.NO_RANGE, LabPanels.status(5.0, null, null, null))
        assertEquals(42 to false, LabPanels.howFar(Status.HIGH, 142.0, 70.0, 100.0))
        assertEquals(true, LabPanels.howFar(Status.HIGH, 250.0, 70.0, 100.0).second)
    }

    @Test fun `report puts panels with a value outside first and keeps row indexes`() {
        val r = LabPanels.report(listOf(
            Row("Haemoglobin", 13.6, 13.0, 17.0),
            Row("HbA1c", 7.8, 4.0, 5.6),
            Row("Creatinine", 0.9, 0.7, 1.3),
            Row("Potassium", 45.0, 3.5, 5.1, check = "implausible"),
            Row("Fasting glucose", 142.0, 70.0, 100.0),
            Row("LDL cholesterol", 138.0, null, 100.0),
        ))
        assertEquals(listOf(Panel.SUGAR, Panel.LIPIDS, Panel.BLOOD_COUNT, Panel.KIDNEY), r.panels.map { it.panel })
        assertEquals(3, r.outside)
        assertEquals(1, r.check)
        val kidney = r.panels.last()
        assertEquals(listOf("Potassium", "Creatinine"), kidney.values.map { it.row.name })  // to check before normal
        assertEquals(3, kidney.values.first().index)
        assertNull(kidney.values.first().position)       // a misread value gets no bar
        assertTrue(r.panels.first().values.all { it.status.outside })
        assertFalse(r.panels.first().values.any { it.far })
    }
}
