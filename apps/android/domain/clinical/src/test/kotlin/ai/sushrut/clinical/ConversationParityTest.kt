package ai.sushrut.clinical

import ai.sushrut.clinical.GoldenParityTest.Companion.REF
import ai.sushrut.clinical.GoldenParityTest.Companion.golden
import ai.sushrut.clinical.GoldenParityTest.Companion.report
import ai.sushrut.clinical.GoldenParityTest.Companion.str
import ai.sushrut.clinical.GoldenParityTest.Companion.strs
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** Multi-turn parity: interview question sequence, classify_exchange over scripted consultations, working differential. */
class ConversationParityTest {
    @Test
    fun `interview picks the same first three questions as Python`() {
        val rows = golden("interview")
        val bad = rows.mapNotNull { r ->
            val text = str(r["text"])!!; val lang = str(r["lang"])!!
            val e = SymptomExtractor.extract(text, REF)
            val s = ClinicalSafety.evaluate(text, lang, extraction = e)
            val asked = mutableSetOf<String>()
            val want = (r["steps"] as JsonArray).map { it.jsonObject.let { o ->
                listOf(str(o["outcome"]), str(o["key"]), str(o["q"]), str(o["answer_type"]), o["remaining"]?.jsonPrimitive?.intOrNull?.toString(), str(o["cont"])) } }
            val got = mutableListOf<List<String?>>()
            repeat(want.size) {
                val res = InterviewEngine.nextQuestion(text, e, s, alreadyAsked = asked, lang = lang, isSymptomTurn = e.symptoms.isNotEmpty())
                got += listOf(res.outcome, res.question?.key, res.question?.question, res.question?.answerType,
                    res.candidatesRemaining.toString(), res.continuationQuestion)
                res.question?.let { asked += it.key }
                res.continuationKey?.let { asked += it }
            }
            if (text in RELEVANCE_FIXES) {
                // The app deliberately leaves out screens the complaint doesn't point to (Python still asks them)
                val wrong = got.mapNotNull { it[1] }.filter { it in setOf("rf_chest_breath", "skin_trigger_spread", "rf_fainting") }
                return@mapNotNull if (wrong.isEmpty()) null else "[$lang] $text\n   unrelated screen asked: $wrong"
            }
            if (sameQuestions(want, got) || text in GoldenParityTest.KNOWN_PY_BUGS) null else "[$lang] $text\n   py=$want\n   kt=$got"
        }
        report("interview", bad, rows.size)
    }

    /**
     * The same questions, in the same order, with the same wording and answer type. Two things are left out on
     * purpose: how many candidates remain (the server counts only the questions it would still ask), and the
     * server's stop. The server stops once no warning-sign or key question is left; the app keeps going until its
     * own question budget (Diagnose depth) runs out, so after the server's stop the app may still ask background
     * questions such as the patient's name.
     */
    private fun sameQuestions(want: List<List<String?>>, got: List<List<String?>>): Boolean {
        for ((w, g) in want.zip(got)) {
            if (w[0] == "SUFFICIENT_INFORMATION" && g[0] == "ADDITIONAL_INFORMATION_REQUIRED") return true
            if (w.subList(0, 4) != g.subList(0, 4)) return false
        }
        return want.size == got.size
    }

    /**
     * Complaints where Python asks a screen the symptoms don't point to: a heart/lung screen for tiredness or weakness
     * alone, "you mentioned feeling unsteady when standing" when nobody did, or a rash question because "kharash"
     * (a scratchy throat) contains "rash". The app no longer asks these; the test checks it doesn't.
     */
    private val RELEVANCE_FIXES = setOf(
        "I feel tired after lunch every day",
        "2 din se naak beh rahi hai, cheenk aa rahi hai aur gale me halki kharash hai",
        "Fever for 7 days, stomach pain and weakness, doctor said maybe typhoid",
        "सात दिन से बुखार, पेट दर्द और कमजोरी है, डॉक्टर ने टाइफाइड बोला",
        "7 din se bukhar, pet dard aur kamzori hai, doctor ne typhoid bola",
        "I feel tired all the time, my Hb is 9. What foods help?",
        "हमेशा थकान रहती है, मेरा हीमोग्लोबिन 9 है। कौन से खाने मदद करेंगे?",
        "I can't sleep at night and feel tired",
        "I can't sleep at night and wake up tired. What should I do?",
        "I feel weak and have a headache after working in the sun. What should I do?",
        "numbness and weakness on one side since 2 days",
        "mild tiredness since today",
    )

    private fun conds(r: JsonObject) = strs(r["conds"]).map { PossibleCondition(it) }

    @Test
    fun `classify_exchange matches Python across scripted consultations`() {
        val rows = golden("conversations")
        val hist = mutableMapOf<Int, MutableList<HistoryTurn>>()
        val bad = rows.mapNotNull { r ->
            val conv = r["conv"]!!.jsonPrimitive.intOrNull!!
            val h = hist.getOrPut(conv) { mutableListOf() }
            val kind = str(r["kind"]); val dim = str(r["dim"]); val user = str(r["user"])!!; val reply = str(r["reply"])!!
            val facts = ReplyFacts(kind = kind, conditionNames = strs(r["conds"]), redFlag = kind == "emergency", followupDimension = dim)
            val x = ConversationClassifier.classifyExchange(user, reply, str(r["lang"])!!, h.toList(), facts, REF)
            h += HistoryTurn("user", user, x.patient)
            h += HistoryTurn("assistant", reply, x.assistant, hasPossibleConditions = facts.conditionNames.isNotEmpty())
            fun row(c: Classification) = listOf(c.primaryCategory, c.secondaryCategories.toString(), c.consultationStage, c.responseType, c.safetyLevel)
            fun pyRow(a: JsonArray) = listOf(a[0].jsonPrimitive.content, a[1].jsonArray.map { it.jsonPrimitive.content }.toString(),
                a[2].jsonPrimitive.content, a[3].jsonPrimitive.content, a[4].jsonPrimitive.content)
            val pg = r["progress"]!!.jsonArray
            val want = listOf(pyRow(r["p"]!!.jsonArray), pyRow(r["a"]!!.jsonArray),
                listOf(strs(pg[0]).toString(), str(pg[1]), pg[2].jsonPrimitive.booleanOrNull.toString()))
            val got = listOf(row(x.patient), row(x.assistant),
                listOf(x.progress.visited.toString(), x.progress.active, x.progress.emergency.toString()))
            if (want == got) null else "conv $conv: $user\n   py=$want\n   kt=$got"
        }
        report("conversations", bad, rows.size)
    }

    @Test
    fun `working differential matches Python turn by turn`() {
        val rows = golden("differential")
        val turns = mutableMapOf<Int, MutableList<Pair<WorkingDifferential?, List<PossibleCondition>>>>()
        val bad = rows.mapNotNull { r ->
            val conv = r["conv"]!!.jsonPrimitive.intOrNull!!
            val t = turns.getOrPut(conv) { mutableListOf() }
            val cur = conds(r)
            val wd = Differential.build(cur, Differential.previousDifferential(t))
            t += wd to cur
            val pyWd = r["wd"]?.takeIf { it !is JsonNull }?.jsonObject
            val want = pyWd?.let { o -> listOf((o["items"] as JsonArray).map { it.jsonArray.map { x -> x.jsonPrimitive.content } }.toString(),
                str(o["changed"]), str(o["updated"])) }
            val got = wd?.let { w -> listOf(w.conditions.map { listOf(it.condition.name, it.trend, it.status) }.toString(),
                w.changed.toString(), w.updatedThisTurn.toString()) }
            val line = Differential.differentialLine(wd, str(r["lang"])!!, str(r["reply"])!!)
            val pyLine = str(r["line"])?.let(::withoutDisclaimer)
            if (want == got && line == pyLine) null else "conv $conv ${strs(r["conds"])}\n   py=$want $pyLine\n   kt=$got $line"
        }
        report("differential", bad, rows.size)
    }

    /** The app no longer says "not a diagnosis"; the Python reference still does, so its line is compared without it. */
    private fun withoutDisclaimer(line: String) = line
        .replace(" — but that is not a confirmed diagnosis.", ". A doctor can confirm it after an examination.")
        .replace("-এর সাথে — তবে এটা নিশ্চিত নির্ণয় নয়।", "-এর সাথে। ডাক্তার পরীক্ষা করে নিশ্চিত করবেন।")
        .replace(" से मेल खाता है — लेकिन यह पक्का निदान नहीं है।", " से मेल खाता है। डॉक्टर जांच करके पक्का करेंगे।")
}
