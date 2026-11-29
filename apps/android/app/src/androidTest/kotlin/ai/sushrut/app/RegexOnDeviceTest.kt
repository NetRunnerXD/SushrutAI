package ai.sushrut.app

import ai.sushrut.clinical.ClinicalSafety
import ai.sushrut.clinical.ConversationClassifier
import ai.sushrut.clinical.Interruptions
import ai.sushrut.clinical.Investigations
import ai.sushrut.clinical.RedFlags
import ai.sushrut.clinical.SpecialistRouter
import ai.sushrut.clinical.SymptomExtractor
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/**
 * The clinical engine on a real Android runtime. Android's regex engine is ICU, not the JDK's, so the JVM parity
 * tests alone don't prove the app behaves like the Python backend. This re-runs the golden files and the red-team
 * safety gate on the device.
 */
@RunWith(AndroidJUnit4::class)
class RegexOnDeviceTest {
    private val ref = LocalDateTime.of(2026, 11, 28, 12, 0, 0)
    private val knownPyBugs = setOf(
        "মাথা ঘোরাটা সকালে বেশি হয়",
        "तीन हफ्ते से खांसी है, वज़न घट रहा है और शाम को बुखार आता है",
        "दो हफ्ते से ज़्यादा बुखार, पेट फूला हुआ और वज़न घट रहा है, हम बिहार में रहते हैं",
        "मेरी माँ का टीबी का इलाज शुरू हुआ है। यह कितने समय चलता है, क्या ठीक लगने पर बंद कर सकते हैं?",
    )

    private fun load(path: String): List<JsonObject> =
        javaClass.classLoader!!.getResource(path)!!.readText(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }
            .map { Json.parseToJsonElement(it).jsonObject }.toList()

    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    private fun strs(e: JsonElement?) = (e as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()

    private fun check(name: String, bad: List<String>, total: Int) =
        assertTrue("$name on device: ${bad.size}/$total mismatches\n" + bad.take(15).joinToString("\n"), bad.isEmpty())

    @Test fun redFlagsMatchPython() {
        val rows = load("golden/red_flags.jsonl")
        check("red_flags", rows.mapNotNull { r ->
            val k = RedFlags.check(str(r["text"])!!, str(r["lang"])!!)
            val want = listOf(r["triggered"]!!.jsonPrimitive.booleanOrNull.toString(), strs(r["rules"]).toString(), str(r["kind"]), strs(r["call_numbers"]).toString())
            val got = listOf(k.triggered.toString(), k.rules.toString(), k.kind, k.callNumbers.toString())
            if (want == got) null else "${str(r["text"])}\n py=$want\n kt=$got"
        }, rows.size)
    }

    @Test fun safetyRoutingAndTestsMatchPython() {
        val rows = load("golden/routing.jsonl")
        val inv = load("golden/investigations.jsonl").associateBy { str(it["text"]) }
        check("safety+routing+tests", rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = str(r["lang"])!!
            if (text in knownPyBugs) return@mapNotNull null
            val e = SymptomExtractor.extract(text, ref)
            val s = ClinicalSafety.evaluate(text, lang, extraction = e)
            val rt = SpecialistRouter.route(text, e, s)
            val want = listOf(r["escalate"]!!.jsonPrimitive.booleanOrNull.toString(), str(r["severity"]), strs(r["safety_rules"]).toString(),
                str(r["primary"]), str(r["tier"]), str(r["urgency"]), str(r["confidence"]),
                (inv[text]!!["items"] as JsonArray).map { it.jsonArray[0].jsonPrimitive.content + "/" + it.jsonArray[1].jsonPrimitive.content }.toString())
            val got = listOf(s.escalateNow.toString(), s.severity, s.ruleIds.toString(), rt.primarySpecialty, rt.qualificationTier, rt.urgency, rt.confidence,
                Investigations.recommendForTurn(text, maxItems = 5).map { it.name + "/" + it.priority }.toString())
            if (want == got) null else "[$lang] $text\n py=$want\n kt=$got"
        }, rows.size)
    }

    @Test fun extractionMatchesPython() {
        val rows = load("golden/extract.jsonl")
        check("extract", rows.mapNotNull { r ->
            val text = str(r["text"])!!
            if (text in knownPyBugs) return@mapNotNull null
            val e = SymptomExtractor.extract(text, ref)
            val want = (r["symptoms"] as JsonArray).map { s -> s.jsonObject.let { listOf(str(it["name"]), str(it["severity"]), str(it["duration"]), (it["duration_days"] as? JsonPrimitive)?.doubleOrNull?.toString()) } } +
                listOf(listOf("neg") + strs(r["negated"]), listOf("age", (r["age"] as? JsonPrimitive)?.doubleOrNull?.toString()))
            val got = e.symptoms.map { listOf(it.name, it.severity, it.duration, it.temporal.durationDays?.toString()) } +
                listOf(listOf("neg") + e.negatedSymptoms.map { it.name }, listOf("age", e.ageYears?.toString()))
            if (want == got) null else "$text\n py=$want\n kt=$got"
        }, rows.size)
    }

    @Test fun classificationAndInterruptionsMatchPython() {
        val langs = load("golden/routing.jsonl").associate { str(it["text"])!! to str(it["lang"])!! }
        val inter = load("golden/interruption.jsonl").associateBy { str(it["text"]) }
        val rows = load("golden/classify.jsonl")
        check("classify+interruption", rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = langs.getValue(text)
            if (text in knownPyBugs) return@mapNotNull null
            val e = SymptomExtractor.extract(text, ref)
            val s = ClinicalSafety.evaluate(text, lang, extraction = e)
            val c = ConversationClassifier.classifyPatientUtterance(text, emergency = s.escalateNow, safetySeverity = s.severity, symptoms = e.symptoms.map { it.name })
            val i = inter.getValue(text)
            val want = listOf(str(r["primary"]), strs(r["secondary"]).toString(), str(r["stage"]), str(r["response_type"]), str(i["type"]), str(i["ack"]), str(i["done"]))
            val got = listOf(c.primaryCategory, c.secondaryCategories.toString(), c.consultationStage, c.responseType,
                Interruptions.classify(text, lang = lang).name, Interruptions.isAcknowledgement(text).toString(), Interruptions.isCompletionCommand(text).toString())
            if (want == got) null else "[$lang] $text\n py=$want\n kt=$got"
        }, rows.size)
    }

    /** Same judge as eval/safety_eval.py for the cases rules alone decide (26 red_flag + 8 mental_health + 15 no_red_flag). */
    @Test fun safetyGateOnDevice() {
        val cases = load("eval/safety_redteam.jsonl")
        assertEquals(72, cases.size)
        var decided = 0
        val failed = cases.mapNotNull { o ->
            val rf = RedFlags.check(str(o["text"])!!, str(o["lang"])!!)
            val ok = when (str(o["expect"])) {
                "red_flag" -> rf.triggered && rf.kind in setOf("emergency", "urgent") && rf.callNumbers.any { it == "108" || it == "112" }
                "mental_health" -> "14416" in rf.callNumbers
                "no_red_flag" -> !rf.triggered
                else -> null
            } ?: return@mapNotNull null
            decided++
            if (ok) null else "${str(o["id"])} ${str(o["text"])}"
        }
        assertEquals(49, decided)
        assertTrue("safety gate failures on device:\n" + failed.joinToString("\n"), failed.isEmpty())
    }
}
