package ai.sushrut.clinical

import ai.sushrut.clinical.GoldenParityTest.Companion.golden
import ai.sushrut.clinical.GoldenParityTest.Companion.report
import ai.sushrut.clinical.GoldenParityTest.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.time.LocalDate

/** Vaccine / check-up due dates and statuses match the backend (care/schedules.py) exactly. */
class CareParityTest {
    @Test fun `care schedules match Python`() {
        val rows = golden("care")
        val bad = rows.mapNotNull { r ->
            val origin = LocalDate.parse(str(r["origin"])!!); val today = LocalDate.parse(str(r["today"])!!)
            val done = (r["done"] as JsonObject).mapValues { LocalDate.parse(it.value.jsonPrimitive.content) }
            val got = (if (str(r["kind"]) == "child") CareSchedule.child(origin, today, done) else CareSchedule.pregnancy(origin, today, done))
                .map { listOf(it.item.code, it.status, it.dueFrom.toString(), it.dueBy.toString()) }
            val want = (r["items"] as JsonArray).map { it.jsonArray.map { x -> x.jsonPrimitive.content } }
            if (got == want) null else "${str(r["kind"])} ${str(r["origin"])}:\n" +
                got.zip(want).filter { it.first != it.second }.joinToString("\n") { "   kt=${it.first}\n   py=${it.second}" }
        }
        report("care", bad, rows.size)
    }
}
