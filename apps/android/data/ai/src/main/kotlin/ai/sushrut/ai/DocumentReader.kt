package ai.sushrut.ai

import ai.sushrut.conversation.AiFailure
import ai.sushrut.data.HealthRecord
import ai.sushrut.data.LabReading
import ai.sushrut.data.LabValue
import ai.sushrut.data.PrescriptionReading
import ai.sushrut.data.Readings
import ai.sushrut.data.RxMedicine
import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException

/** Result of reading a photo of a prescription or lab report. */
sealed interface ReadOutcome {
    data class Ok(val record: HealthRecord) : ReadOutcome
    data class Failed(val reason: AiFailure, val detail: String) : ReadOutcome
}

/** Reads a prescription (`kind = "prescription"`) or lab report (`kind = "lab"`) photo. */
interface DocumentReader {
    suspend fun read(kind: String, image: ByteArray, mime: String): ReadOutcome
}

/** Turning the readers' JSON into records (pure, so it is unit-tested). */
object DocumentParsing {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun obj(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()).jsonObject }.getOrNull()

    private fun JsonObject.s(k: String): String = (this[k] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content?.trim().orEmpty()
    private fun JsonObject.strings(k: String): List<String> =
        (this[k] as? JsonArray)?.mapNotNull { e -> when (e) { is JsonPrimitive -> e.content; is JsonObject -> e.s("text").ifBlank { e.s("name") }; else -> null } }
            ?.map { it.trim() }?.filter { it.isNotEmpty() && it != "null" }.orEmpty()
    private fun JsonObject.objects(k: String): List<JsonObject> = (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: Readings.number(it.content) }

    /** Gemini's prescription JSON (schema in [FirebaseDocumentReader]). */
    fun geminiPrescription(o: JsonObject) = PrescriptionReading(
        doctor = o.s("doctor"), date = o.s("date"),
        medicines = o.objects("medicines").map { m ->
            RxMedicine(m.s("name"), m.s("strength"), m.s("form"), m.s("frequency"), m.s("timing"),
                (m["duration_days"] as? JsonPrimitive)?.intOrNull, m.s("instructions"), (m["unsure"] as? JsonPrimitive)?.booleanOrNull ?: false)
        }.filter { it.name.isNotBlank() },
        diagnosis = o.strings("diagnosis"), tests = o.strings("tests"), advice = o.strings("advice"),
    )

    fun geminiLab(o: JsonObject) = Readings.normalise(LabReading(
        lab = o.s("lab"), date = o.s("date"),
        results = o.objects("results").map { r ->
            LabValue(r.s("test"), r.s("value"), r.s("unit"), refText = r.s("reference_range"),
                flag = r.s("flag").uppercase().takeIf { it == "H" || it == "L" })
        },
    ))

    /** The SushrutAI server's `GET /prescriptions/{id}`. */
    fun serverPrescription(o: JsonObject) = PrescriptionReading(
        doctor = (o["doctor"] as? JsonObject)?.s("name").orEmpty(), date = o.s("date"),
        medicines = o.objects("medications").map { m ->
            val timing = (m["timing"] as? JsonPrimitive)?.content ?: (m["timing"] as? JsonObject)?.s("text").orEmpty()
            RxMedicine(m.s("name"), m.s("strength"), m.s("form"), m.s("frequency_raw").ifBlank { m.s("raw") }, timing.takeIf { it != "null" }.orEmpty(),
                (m["duration_days"] as? JsonPrimitive)?.intOrNull, m.s("instructions"), (m["needs_review"] as? JsonPrimitive)?.booleanOrNull ?: false)
        }.filter { it.name.isNotBlank() },
        diagnosis = o.strings("diagnosis"), tests = o.strings("tests"), advice = o.strings("advice"),
        alerts = o.objects("alerts").map { it.s("text") }.filter { it.isNotBlank() },
    )

    /** The server's `POST /reports/parse`. */
    fun serverLab(o: JsonObject) = Readings.normalise(LabReading(results = o.objects("results").map { r ->
        LabValue(r.s("display").ifBlank { r.s("test_name") }, r.s("value_text").ifBlank { r.s("value") }, r.s("unit"),
            r["ref_low"].num(), r["ref_high"].num(), flag = r.s("flag").uppercase().takeIf { it == "H" || it == "L" })
    }))
}

/** Gemini reads the photo on the phone's route (Firebase AI Logic, App Check protected). */
class FirebaseDocumentReader(private val context: Context, private val modelName: String) : DocumentReader {
    private val strings get() = Schema.array(Schema.string())

    private val rxSchema by lazy {
        Schema.obj(mapOf(
            "doctor" to Schema.string(), "date" to Schema.string(),
            "medicines" to Schema.array(Schema.obj(mapOf(
                "name" to Schema.string(), "strength" to Schema.string(), "form" to Schema.string(),
                "frequency" to Schema.string(), "timing" to Schema.string(), "duration_days" to Schema.integer(),
                "instructions" to Schema.string(), "unsure" to Schema.boolean(),
            ), optionalProperties = listOf("strength", "form", "timing", "duration_days", "instructions"))),
            "diagnosis" to strings, "tests" to strings, "advice" to strings,
        ), optionalProperties = listOf("doctor", "date", "diagnosis", "tests", "advice"))
    }

    private val labSchema by lazy {
        Schema.obj(mapOf(
            "lab" to Schema.string(), "date" to Schema.string(),
            "results" to Schema.array(Schema.obj(mapOf(
                "test" to Schema.string(), "value" to Schema.string(), "unit" to Schema.string(),
                "reference_range" to Schema.string(), "flag" to Schema.enumeration(listOf("H", "L", "N")),
            ), optionalProperties = listOf("unit", "reference_range", "flag"))),
        ), optionalProperties = listOf("lab", "date"))
    }

    override suspend fun read(kind: String, image: ByteArray, mime: String): ReadOutcome {
        if (FirebaseApp.getApps(context).isEmpty()) return ReadOutcome.Failed(AiFailure.NOT_CONFIGURED, "Firebase is not set up in this build")
        val lab = kind == "lab"
        val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = if (lab) labSchema else rxSchema
                temperature = 0f
                thinkingConfig = thinkingConfig { thinkingBudget = FirebaseAiProvider.THINKING_BUDGET }
            },
        )
        val text = try {
            model.generateContent(content { inlineData(image, mime); text(if (lab) LAB_PROMPT else RX_PROMPT) }).text.orEmpty()
        } catch (e: Exception) {
            return ReadOutcome.Failed(if (e is IOException || e.cause is IOException) AiFailure.OFFLINE else AiFailure.SERVER_ERROR,
                e.message?.take(200) ?: e.javaClass.simpleName)
        }
        val o = DocumentParsing.obj(text) ?: return ReadOutcome.Failed(AiFailure.BAD_RESPONSE, "Gemini returned no usable reading")
        return ReadOutcome.Ok(if (lab) HealthRecord("lab", "gemini", lab = DocumentParsing.geminiLab(o))
            else HealthRecord("prescription", "gemini", prescription = DocumentParsing.geminiPrescription(o)))
    }

    companion object {
        const val RX_PROMPT = "This is a photo of a doctor's prescription, often handwritten, usually from India. Transcribe it " +
            "exactly; do not guess. For each medicine give the name as written (brand or generic), strength, form (tablet, " +
            "syrup …), how often exactly as written (e.g. \"1-0-1\", \"BD\", \"twice daily\"), timing (before/after food), " +
            "number of days if written, and any instructions. Set unsure=true for any medicine you cannot read clearly. " +
            "Also list the diagnosis, tests ordered and advice if written, the doctor's name and the date. If the image is " +
            "not a prescription, return an empty medicines list."
        const val LAB_PROMPT = "This is a photo of a medical laboratory report. Transcribe every test result exactly as printed: " +
            "test name, the value exactly as printed, unit, the reference range exactly as printed, and flag H or L only " +
            "if the report marks it (otherwise N). Also give the laboratory's name and the report date. Do not interpret, " +
            "do not add tests that are not printed. If the image is not a lab report, return an empty results list."
    }
}
