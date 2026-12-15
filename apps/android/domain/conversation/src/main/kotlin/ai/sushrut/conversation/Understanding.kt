package ai.sushrut.conversation

import ai.sushrut.clinical.SymptomExtractor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Guided mode, step 1: the text model restates what the person said in plain clinical English, in the words the
 * phone's rules know, so the engine reads every answer the same way whatever language or phrasing was used.
 * The model only rewrites; it never decides. Its output is checked here and thrown away (the person's own words are
 * used instead) when it is empty, too long, or names a symptom the person never mentioned.
 */
object Understanding {
    data class Result(val restated: String, val age: Int?)

    fun prompt(text: String, lastQuestion: String?): String = buildString {
        appendLine("You rewrite what a patient just said into plain clinical English for a rules engine. You never diagnose, advise or add anything they did not say.")
        appendLine("RULES:")
        appendLine("- Short sentences in English, whatever language they spoke.")
        appendLine("- Name each complaint with one of these exact phrases when it fits: ${SymptomExtractor.knownNames().joinToString(", ")}. Otherwise use plain common words such as 'difficulty urinating', 'foamy urine', 'leg pain', 'swelling in the feet'.")
        appendLine("- Keep where it is and what it is like ('pain in the left knee', 'burning pain').")
        appendLine("- A duration is the final one they meant, as a number and unit: 'for 3 weeks'. If they corrected themselves keep only the correction. 'A few weeks' becomes 'for about 3 weeks'.")
        appendLine("- An age is written only as 'Age N years old.' and is never a duration.")
        appendLine("- Denials stay denials: 'No chest pain.'")
        appendLine("- If they answered the question below, write the answer as a full sentence that names what was asked ('Yes, swelling in the feet.', 'No fever.', 'Eating makes the stomach pain worse.').")
        appendLine("- Measurements keep their units ('Temperature 102 F').")
        appendLine("- A question they ask stays a question, at the end.")
        appendLine("Return JSON: {\"restated\": string, \"age\": integer or null}.")
        lastQuestion?.takeIf { it.isNotBlank() }?.let { appendLine("QUESTION THEY WERE ANSWERING: $it") }
        append("PATIENT SAID: ").append(text.trim())
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String?, original: String, lastQuestion: String?, now: java.time.LocalDateTime = java.time.LocalDateTime.now(),
              reported: Set<String> = emptySet()): Result? {
        val o = raw?.let { runCatching { json.parseToJsonElement(it.trim().removePrefix("```json").removeSuffix("```").trim()) as? JsonObject }.getOrNull() } ?: return null
        val restated = (o["restated"] as? JsonPrimitive)?.content?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        if (restated.isBlank() || restated.length > maxOf(400, original.length * 3)) return null
        // Nothing alarming made up: a warning symptom in the restatement must be in the person's words or in the question
        // they answered (everyday wording the rules miss, like "throwing up" for nausea, may be renamed)
        val said = SymptomExtractor.extract(BodyPain.normalise(original), now).symptoms.map { it.name }.toSet() +
            (lastQuestion?.let { q -> SymptomExtractor.extract(q, now).symptoms.map { it.name } } ?: emptyList())
        val added = SymptomExtractor.extract(restated, now).symptoms.map { it.name }.filter { it !in said }
        if (added.any { it in ALARMING }) return null
        // ...nor turn something they said into a denial ("haven't told my doctor about the dizzy spells" is not "No dizziness")
        // A complaint they reported earlier is only denied when the question asked about it
        val deniedNow = SymptomExtractor.extract(restated, now).negatedSymptoms.map { it.name }.toSet()
        val origEx = SymptomExtractor.extract(BodyPain.normalise(original), now)
        val askedAbout = lastQuestion?.let { q -> SymptomExtractor.extract(q, now).let { e -> (e.symptoms + e.negatedSymptoms).map { it.name } } }.orEmpty()
        if (deniedNow.any { n -> (origEx.symptoms.any { it.name == n } && origEx.negatedSymptoms.none { it.name == n }) ||
                (n in reported && n !in askedAbout) }) return null
        val age = (o["age"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..120 }
        return Result(restated, age)
    }

    private val ALARMING = setOf("chest pain", "shortness of breath", "fainting", "palpitations", "vision darkening",
        "difficulty swallowing", "vomiting", "rash", "fever", "abdominal pain", "headache", "blood in urine")
}
