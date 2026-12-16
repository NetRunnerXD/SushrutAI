package ai.sushrut.clinical

import ai.sushrut.clinical.GoldenParityTest.Companion.golden
import ai.sushrut.clinical.GoldenParityTest.Companion.num
import ai.sushrut.clinical.GoldenParityTest.Companion.str
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone marks the same lab readings for a second look as the server (services/api/app/clinical/lab_checks.py). */
class LabChecksGoldenTest {
    @Test fun `golden cases match Python`() {
        val cases = golden("lab_checks").filter { it.containsKey("rows") }
        assertTrue(cases.size >= 30)
        val bad = cases.mapNotNull { c ->
            val rows = c["rows"]!!.jsonArray.map { it.jsonObject }
            val codes = rows.map { LabChecks.loincFor(str(it["name"])!!) }
            val want = c["codes"]!!.jsonArray.map { str(it) }
            val got = LabChecks.checkRows(rows.mapIndexed { i, r -> LabChecks.Row(codes[i], num(r["value"]), str(r["unit"])) })
            val wantChecks = c["checks"]!!.jsonArray.map { str(it) }
            if (codes == want && got == wantChecks) null else "${str(c["note"])}: codes $codes vs $want, checks $got vs $wantChecks"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `units read the way reports print them`() {
        assertEquals("g/dl", LabChecks.normUnit("gm/dL"))
        assertEquals("g/dl", LabChecks.normUnit("gm%"))
        assertEquals("umol/l", LabChecks.normUnit("µmol/L"))
        assertEquals("meq/l", LabChecks.normUnit("mEq/Litre"))
        assertEquals("786-4", LabChecks.loincFor("M.C.H.C."))
        assertEquals("751-8", LabChecks.loincFor("Absolute neutrophil count"))
    }
}
