package ai.sushrut.clinical

import ai.sushrut.clinical.GoldenParityTest.Companion.golden
import ai.sushrut.clinical.GoldenParityTest.Companion.num
import ai.sushrut.clinical.GoldenParityTest.Companion.str
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone checks numbers and picks the big-button place the same way as the server (app/emergency_help.py). */
class NearbyHelpGoldenTest {
    private val cases = golden("nearby")

    @Test fun `phone numbers match Python`() {
        val phones = cases.filter { it.containsKey("phone") }
        assertTrue(phones.size >= 20)
        val bad = phones.mapNotNull { c ->
            val got = NearbyHelp.firstDialable(str(c["phone"]))
            val want = str(c["dial"])
            if (got == want) null else "${str(c["phone"])}: got $got, want $want"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `places and the big button match Python`() {
        val placeCases = cases.filter { it.containsKey("overpass") }
        assertTrue(placeCases.size >= 8)
        val bad = placeCases.mapNotNull { c ->
            val reports = c["reports"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray[0].jsonPrimitive.int to v.jsonArray[1].jsonPrimitive.int }
            val places = NearbyHelp.markReports(NearbyHelp.parseOverpass(c["overpass"]!!.jsonObject, num(c["lat"])!!, num(c["lon"])!!), reports)
            val got = places.map { listOf(it.name, it.kind, it.dial, it.distanceKm, it.emergencyDept, it.reportedDead) }
            val want = c["places"]!!.jsonArray.map { row ->
                val r = row.jsonArray
                listOf(str(r[0]), str(r[1]), str(r[2]), num(r[3]), r[4].jsonPrimitive.boolean, r[5].jsonPrimitive.boolean)
            }
            val best = NearbyHelp.pickBest(places)?.name
            val wantBest = (c["best"] as? JsonPrimitive)?.let { str(it) }
            if (got == want && best == wantBest) null else "${str(c["note"])}:\n  got $got best $best\n  want $want best $wantBest"
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `no dialable number, no button`() {
        assertNull(NearbyHelp.pickBest(emptyList()))
        assertEquals("+919830012345", NearbyHelp.dialable("098300 12345"))
    }
}
