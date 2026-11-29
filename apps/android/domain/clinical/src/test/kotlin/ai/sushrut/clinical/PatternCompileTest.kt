package ai.sushrut.clinical

import ai.sushrut.clinical.data.ClassificationData
import ai.sushrut.clinical.data.ConversationData
import ai.sushrut.clinical.data.ExtractData
import ai.sushrut.clinical.data.InvestigationData
import ai.sushrut.clinical.data.RoutingData
import ai.sushrut.clinical.data.Rx
import ai.sushrut.clinical.data.SafetyData
import ai.sushrut.clinical.data.SpecialistData
import ai.sushrut.clinical.data.TemporalData
import ai.sushrut.clinical.data.VitalsData
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every regex ported from Python must compile under java.util.regex (Python-only syntax would fail here). */
class PatternCompileTest {
    private fun collect(v: Any?, out: MutableList<Rx>, seen: MutableSet<Any> = HashSet()) {
        when (v) {
            null -> return
            is Rx -> out += v
            is Map<*, *> -> v.values.forEach { collect(it, out, seen) }
            is Iterable<*> -> v.forEach { collect(it, out, seen) }
            is Pair<*, *> -> { collect(v.first, out, seen); collect(v.second, out, seen) }
            is String, is Number, is Boolean -> return
            else -> {
                if (!seen.add(v)) return
                if (v.javaClass.name.startsWith("ai.sushrut")) {
                    v.javaClass.declaredFields.forEach { f -> f.isAccessible = true; collect(f.get(v), out, seen) }
                }
            }
        }
    }

    @Test
    fun `all ported patterns compile`() {
        val all = mutableListOf<Rx>()
        listOf(SafetyData, ExtractData, TemporalData, VitalsData, SpecialistData, RoutingData, InvestigationData,
            ClassificationData, ConversationData).forEach { collect(it, all) }
        val failures = all.mapNotNull { rx -> runCatching { rx.pattern }.exceptionOrNull()?.let { "${rx.source} -> ${it.message?.lineSequence()?.first()}" } }
        assertTrue("found ${all.size} patterns", all.size > 150)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
