package ai.sushrut.clinical

import ai.sushrut.clinical.GoldenParityTest.Companion.golden
import ai.sushrut.clinical.GoldenParityTest.Companion.str
import ai.sushrut.clinical.GoldenParityTest.Companion.strs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's matcher gives the same band and choices as the server (services/api/app/medicine/matcher.py). */
class MedicineMatcherGoldenTest {
    private val index by lazy {
        val tsv = javaClass.getResource("/golden/med_catalogue.tsv")!!.readText(Charsets.UTF_8)
        MedicineMatcher.Index(MedicineMatcher.entriesFromTsv(tsv))
    }

    @Test fun `golden cases match Python`() {
        val rows = golden("med_match").filter { it.containsKey("written") }
        assertTrue(rows.size >= 30)
        val bad = rows.mapNotNull { r ->
            val got = index.match(str(r["written"])!!, str(r["strength"]) ?: "", str(r["form"]) ?: "")
            val ids = got.candidates.map { it.entry.id }
            if (got.band.wire == str(r["band"]) && ids == strs(r["ids"])) null
            else "${str(r["written"])} ${str(r["strength"])}: want ${str(r["band"])} ${strs(r["ids"])}, got ${got.band.wire} $ids (${got.reason})"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `splits prescription shorthand`() {
        val p = MedicineMatcher.splitName("Tab. Pan-D 40 mg")
        assertEquals(MedicineMatcher.Parts("pan", listOf("d"), listOf(40.0), "TAB"), p)
        assertEquals(listOf(500.0, 125.0), MedicineMatcher.splitName("Augmentin 500/125").strengths)
        assertEquals(listOf(0.05), MedicineMatcher.splitName("Thyronorm 50 mcg").strengths)
        assertEquals(listOf(60000.0), MedicineMatcher.splitName("Uprise D3 60K").strengths)
        assertEquals(listOf(650.0), MedicineMatcher.splitName("Dolo 65O").strengths)
        assertEquals(listOf("sr"), MedicineMatcher.splitName("Metformin Hydrochloride Sustained Release Tablets IP 500 mg").suffix)
    }

    @Test fun `never links a different suffix and keeps unknown names as written`() {
        assertNull(index.match("Rantac D").accepted)
        assertNull(index.match("Ondem MD").accepted)
        val r = index.match("Xyzzyplex 20")
        assertEquals(MedicineMatcher.Band.UNKNOWN, r.band)
        assertEquals("Xyzzyplex 20", r.asWritten)
    }

    @Test fun `a second reading rescues a misread`() {
        val r = index.matchReadings(listOf("Zxlfi 200", "Zifi 200"))
        assertEquals("Zifi 200", r.accepted?.entry?.name)
    }
}
