package ai.sushrut.clinical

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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Parity with the Python backend: the golden files are produced by apps/android/tools/gen_clinical_kotlin.py by
 * running the real Python modules over ~360 eval texts (safety red-team, chat, intent, advice + extras).
 */
class GoldenParityTest {
    companion object {
        val REF: LocalDateTime = LocalDateTime.of(2026, 11, 28, 12, 0, 0)
        fun golden(name: String): List<JsonObject> =
            GoldenParityTest::class.java.getResource("/golden/$name.jsonl")!!.readText(Charsets.UTF_8)
                .lineSequence().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }.toList()

        fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        fun strs(e: JsonElement?): List<String> = (e as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()
        fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.doubleOrNull

        /**
         * Known, intended divergences where the Kotlin port is MORE correct than Python. Python's `\b` treats
         * Bengali vowel signs (e.g. ি U+09BF) as non-word characters, so "বেশ" (fairly → moderate) matches inside
         * "বেশি" (more). Java's Unicode `\b` does not. Fix in Python: see follow-up in docs/ANDROID_PLAN.md.
         */
        val KNOWN_PY_BUGS = setOf(
            "মাথা ঘোরাটা সকালে বেশি হয়",
            // Same bug in Devanagari: Python misses "<number word> हफ्ते" (\b after the vowel sign े), so 0 days.
            "तीन हफ्ते से खांसी है, वज़न घट रहा है और शाम को बुखार आता है",
            "दो हफ्ते से ज़्यादा बुखार, पेट फूला हुआ और वज़न घट रहा है, हम बिहार में रहते हैं",
            // Python misses "मेरी माँ" (my mother: \b after candrabindu ँ), so it asks the patient's own age instead.
            "मेरी माँ का टीबी का इलाज शुरू हुआ है। यह कितने समय चलता है, क्या ठीक लगने पर बंद कर सकते हैं?",
            // The app recognises poor sleep as a complaint and spoken "सिर में दर्द" as a headache (Spelling.kt);
            // Python finds no symptom in these, so it neither questions nor routes them the same way.
            "I have been feeling sad and hopeless for weeks and can't sleep",
            "कई हफ्तों से उदास और निराश महसूस कर रहा हूँ, नींद नहीं आती",
            "kai hafton se udaas aur hopeless feel kar raha hoon, neend nahi aati",
            "सिर में दर्द और चक्कर",
            "I can't sleep at night and feel tired",
            "I can't sleep at night and wake up tired. What should I do?",
            "मुझे बार-बार आधे सिर में दर्द होता है, क्या करूँ?",
            // The app also reads swelling and urinary complaints (Spelling.kt); Python does not
            "A snake bit my brother in the field, his leg is swelling",
            "breathlessness and leg swelling with tiredness for 3 weeks",
        )

        fun report(name: String, mismatches: List<String>, total: Int) {
            assertTrue("$name: ${mismatches.size}/$total mismatches\n" + mismatches.take(25).joinToString("\n"), mismatches.isEmpty())
        }
    }

    @Test
    fun `red flags match Python on every eval text`() {
        val rows = golden("red_flags")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = str(r["lang"])!!
            val k = RedFlags.check(text, lang)
            val want = Triple(r["triggered"]!!.jsonPrimitive.booleanOrNull, strs(r["rules"]), str(r["kind"]))
            val got = Triple(k.triggered, k.rules, k.kind)
            if (got != want || k.callNumbers != strs(r["call_numbers"]) || k.messages != strs(r["messages"]))
                "[$lang] $text\n   py=$want ${strs(r["call_numbers"])}\n   kt=$got ${k.callNumbers}" else null
        }
        report("red_flags", bad, rows.size)
    }

    @Test
    fun `symptom extraction matches Python`() {
        val rows = golden("extract")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!
            val e = SymptomExtractor.extract(text, REF)
            val wantSyms = (r["symptoms"] as JsonArray).map { s ->
                val o = s.jsonObject
                listOf(str(o["name"]), str(o["severity"]), strs(o["triggers"]).joinToString("|"), str(o["duration"]),
                    num(o["duration_days"])?.toString(), str(o["frequency"]), str(o["progression"]), str(o["location"]), str(o["impact"]))
            }
            val gotSyms = e.symptoms.map {
                listOf(it.name, it.severity, it.triggers.joinToString("|"), it.duration, it.temporal.durationDays?.toString(),
                    it.frequency, it.progression, it.location, it.functionalImpact)
            }
            val wantMeds = (r["meds"] as JsonArray).map { m -> m.jsonArray.map { x -> (x as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content } }
            val gotMeds = e.medications.map { listOf(it.normalizedName, it.unidentified.toString(), it.prescribedOrSelf, it.effectiveness) }
            val wantVitals = (r["vitals"] as JsonArray).map { v -> v.jsonArray.let { listOf(it[0].jsonPrimitive.content, num(it[1]).toString(), it[2].jsonPrimitive.content) } }
            val gotVitals = e.vitals.map { listOf(it.type, it.value.toString(), it.isEstimate.toString()) }
            val checks = listOf(
                "symptoms" to (wantSyms to gotSyms),
                "negated" to (strs(r["negated"]) to e.negatedSymptoms.map { it.name }),
                "meds" to (wantMeds to gotMeds),
                "vitals" to (wantVitals to gotVitals),
                "history" to (strs(r["history"]) to e.history.map { it.normalizedName }),
                "age" to (num(r["age"]) to e.ageYears),
            ).filter { (_, p) -> p.first != p.second }
            if (checks.isEmpty() || text in KNOWN_PY_BUGS) null else "$text\n" + checks.joinToString("\n") { (k, p) -> "   $k py=${p.first}\n   $k kt=${p.second}" }
        }
        report("extract", bad, rows.size)
    }

    @Test
    fun `safety assessment matches Python`() {
        val rows = golden("routing")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = str(r["lang"])!!
            val s = ClinicalSafety.evaluate(text, lang, extraction = SymptomExtractor.extract(text, REF))
            val want = Triple(r["escalate"]!!.jsonPrimitive.booleanOrNull, str(r["severity"]), strs(r["safety_rules"]))
            val got = Triple(s.escalateNow, s.severity, s.ruleIds)
            if (got != want) "[$lang] $text\n   py=$want\n   kt=$got" else null
        }
        report("safety", bad, rows.size)
    }

    @Test
    fun `specialist routing matches Python`() {
        val rows = golden("routing")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = str(r["lang"])!!
            val e = SymptomExtractor.extract(text, REF)
            val rt = SpecialistRouter.route(text, e, ClinicalSafety.evaluate(text, lang, extraction = e))
            val want = listOf(str(r["primary"]), str(r["tier"]), str(r["doctor"]), str(r["qualification"]), str(r["urgency"]),
                str(r["confidence"]), strs(r["secondary"]).toString(), str(r["pattern"]), strs(r["plan"]).toString())
            val got = listOf(rt.primarySpecialty, rt.qualificationTier, rt.doctorTitle, rt.recommendedQualification, rt.urgency,
                rt.confidence, rt.secondarySpecialties.toString(), rt.multiSystemPattern, rt.referralPlan.map { it.specialty }.toString())
            if (want == got || text in KNOWN_PY_BUGS) null else "[$lang] $text\n   py=$want\n   kt=$got"
        }
        report("routing", bad, rows.size)
    }

    @Test
    fun `investigations match Python`() {
        val rows = golden("investigations")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!
            val want = (r["items"] as JsonArray).map { it.jsonArray.let { a -> a[0].jsonPrimitive.content to a[1].jsonPrimitive.content } }
            val got = Investigations.recommendForTurn(text, maxItems = 5).map { it.name to it.priority }
            if (want == got || text in KNOWN_PY_BUGS) null else "$text\n   py=$want\n   kt=$got"
        }
        report("investigations", bad, rows.size)
    }

    @Test
    fun `patient utterance classification matches Python`() {
        val langs = golden("routing").associate { str(it["text"])!! to str(it["lang"])!! }
        val rows = golden("classify")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!
            val lang = langs.getValue(text)
            val e = SymptomExtractor.extract(text, REF)
            val s = ClinicalSafety.evaluate(text, lang, extraction = e)
            val c = ConversationClassifier.classifyPatientUtterance(text, TurnContext(), emergency = s.escalateNow,
                safetySeverity = s.severity, symptoms = e.symptoms.map { it.name })
            val want = listOf(str(r["primary"]), strs(r["secondary"]).toString(), str(r["stage"]), str(r["response_type"]), str(r["safety"]))
            val got = listOf(c.primaryCategory, c.secondaryCategories.toString(), c.consultationStage, c.responseType, c.safetyLevel)
            if (want == got || text in KNOWN_PY_BUGS) null else "[$lang] $text\n   py=$want\n   kt=$got"
        }
        report("classify", bad, rows.size)
    }

    @Test
    fun `interruption classifier matches Python`() {
        val rows = golden("interruption")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = str(r["lang"])!!
            val want = listOf(str(r["type"]), str(r["ack"]), str(r["done"]))
            val got = listOf(Interruptions.classify(text, lang = lang).name, Interruptions.isAcknowledgement(text).toString(),
                Interruptions.isCompletionCommand(text).toString())
            if (want == got) null else "[$lang] $text\n   py=$want\n   kt=$got"
        }
        report("interruption", bad, rows.size)
    }

    @Test
    fun `stage questions match Python for every stage and language`() {
        val rows = golden("stage_questions")
        val bad = rows.mapNotNull { r ->
            val got = QuestionLoop.nextStageQuestion(str(r["stage"]), str(r["lang"])!!)
            if (got == str(r["q"])) null else "${str(r["stage"])}/${str(r["lang"])}\n   py=${str(r["q"])}\n   kt=$got"
        }
        report("stage_questions", bad, rows.size)
    }
}
