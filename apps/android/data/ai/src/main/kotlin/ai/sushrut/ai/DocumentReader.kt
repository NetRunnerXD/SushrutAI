package ai.sushrut.ai

import ai.sushrut.clinical.LabChecks
import ai.sushrut.clinical.MedicineMatcher
import ai.sushrut.conversation.AiFailure
import ai.sushrut.data.HealthRecord
import ai.sushrut.data.ImageFinding
import ai.sushrut.data.ImageReading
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

/** Result of reading a photo of a prescription, lab report or medical image. */
sealed interface ReadOutcome {
    data class Ok(val record: HealthRecord) : ReadOutcome
    data class Failed(val reason: AiFailure, val detail: String) : ReadOutcome
}

/** Reads a prescription (`kind = "prescription"`), lab report (`"lab"`) or X-ray / medical image (`"xray"`) photo.
 *  [lang] (en, bn, hi …) is the language the X-ray summary is written in. */
interface DocumentReader {
    suspend fun read(kind: String, image: ByteArray, mime: String, lang: String): ReadOutcome
}

/** Turning the readers' JSON into records (pure, so it is unit-tested). The rules match the server's readers
 *  (services/api/app/ocr/transcript.py, clinical/labs.py, vision/gemini_xray.py), so both routes read alike. */
object DocumentParsing {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun obj(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()).jsonObject }.getOrNull()

    private fun JsonObject.s(k: String): String = (this[k] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content?.trim().orEmpty()
    private fun JsonObject.strings(k: String): List<String> =
        (this[k] as? JsonArray)?.mapNotNull { e -> when (e) { is JsonPrimitive -> e.content; is JsonObject -> e.s("text").ifBlank { e.s("name") }; else -> null } }
            ?.map { it.trim() }?.filter { it.isNotEmpty() && it != "null" }.orEmpty()
    private fun JsonObject.objects(k: String): List<JsonObject> = (this[k] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: Readings.number(it.content) }
    private fun letters(s: String) = s.count { it.isLetter() }

    private val formPrefix = Regex("""^(?:tab|tabs|tablet|cap|caps|capsule|syp|syr|syrup|inj|injection|susp|drops?|oint|ointment|sachet|cream|gel|rx)\b\.?\s*""", RegexOption.IGNORE_CASE)
    private val adviceLine = Regex("""^(?:avoid|drink|plenty|rest|diet|walk|exercise|review|follow|come|repeat|test|investigation|x-?ray|usg|cbc)\b""", RegexOption.IGNORE_CASE)

    /** "5 days", "x 10d", "1 week", "2 wks", "1 month", "10 din" → days; null when it can't tell. */
    fun days(text: String): Int? {
        val m = Regex("""(\d+)\s*(d|day|days|din|w|wk|wks|week|weeks|m|mo|month|months)\b""", RegexOption.IGNORE_CASE).find(text) ?: return null
        val n = m.groupValues[1].toIntOrNull() ?: return null
        return when (m.groupValues[2].lowercase().first()) { 'w' -> n * 7; 'm' -> n * 30; else -> n }.takeIf { it in 1..365 }
    }

    /** Gemini's prescription JSON (RX_SCHEMA in [FirebaseDocumentReader]). Every part is copied as written; a line
     *  that is not a medicine order is dropped, and so is a second copy of the same medicine. */
    fun geminiPrescription(o: JsonObject): PrescriptionReading {
        if (o.bool("is_prescription") == false) return PrescriptionReading()
        val seen = HashSet<String>()
        val meds = o.objects("medicines").mapNotNull { m ->
            val line = m.s("as_written").replace(Regex("""\s+"""), " ")
            val raw = m.s("name").replace(Regex("""\s+"""), " ").trim(' ', '.', ',', ':', ';', '-')
            val name = formPrefix.replace(raw, "").trim().ifBlank { raw }
            if (letters(name) < 2 || adviceLine.containsMatchIn(name) || !seen.add(name.lowercase().filter { it.isLetterOrDigit() })) return@mapNotNull null
            val legibility = m.s("legibility").ifBlank { "clear" }
            val duration = m.s("duration")
            RxMedicine(name, m.s("strength"), m.s("form"), m.s("frequency"), m.s("timing"),
                (m["duration_days"] as? JsonPrimitive)?.intOrNull ?: days(duration) ?: days(line), m.s("instructions"),
                unsure = legibility != "clear" || (m["unsure"] as? JsonPrimitive)?.booleanOrNull == true,
                otherReadings = (m["other_readings"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf { t -> t.isNotEmpty() } }.orEmpty().take(2))
        }
        return PrescriptionReading(
            doctor = o.s("doctor_name").ifBlank { o.s("doctor") }.ifBlank { o.s("clinic") }, date = o.s("date"), medicines = meds,
            diagnosis = o.strings("diagnosis"), tests = o.strings("tests"),
            advice = o.strings("advice") + listOf(o.s("follow_up")).filter { it.isNotBlank() },
        )
    }

    /** Each medicine checked against the catalogue (the same three bands as the server's matcher). The written name
     *  is never changed: only an accept is linked; a confirm carries up to three names to pick from; anything but an
     *  accept is left for the person to check. Without a catalogue the reading is returned as it is. */
    fun matchMedicines(r: PrescriptionReading, index: MedicineMatcher.Index?): PrescriptionReading {
        if (index == null || index.size == 0) return r
        return r.copy(medicines = r.medicines.map { m ->
            val res = index.matchReadings(listOf(m.name) + m.otherReadings, m.strength, m.form)
            val offered = if (res.band == MedicineMatcher.Band.CONFIRM) res.candidates.map { it.entry } else emptyList()
            m.copy(matchBand = res.band.wire, matchedName = res.accepted?.entry?.name.orEmpty(),
                productId = res.accepted?.entry?.id.orEmpty(), salts = res.accepted?.entry?.let(::salts).orEmpty(),
                choices = offered.map { it.name }, choiceIds = offered.map { it.id }, choiceSalts = offered.map(::salts),
                unsure = m.unsure || res.band != MedicineMatcher.Band.ACCEPT)
        })
    }

    /** What a catalogue medicine contains, in words: "Metformin 500 mg + Glimepiride 1 mg" (strengths are in mg in
     *  the catalogue; a medicine whose strengths are not all known is named by its salts alone). */
    fun salts(e: MedicineMatcher.Entry): String {
        val names = e.generics.map { g -> g.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } }
        return if (e.strengths.size == names.size) names.zip(e.strengths).joinToString(" + ") { (n, mg) -> "$n ${ServerParsing.num(mg.toString())} mg" }
        else names.joinToString(" + ")
    }

    /** Marks readings that cannot be right as read (ai.sushrut.clinical.LabChecks, the same checks as the server). */
    fun checkLab(r: LabReading): LabReading {
        val codes = LabChecks.checkRows(r.results.map { LabChecks.Row(LabChecks.loincFor(it.test), Readings.number(it.value), it.unit) })
        return r.copy(results = r.results.mapIndexed { i, v -> v.copy(check = codes[i] ?: v.check) })
    }

    /** Gemini's lab JSON (LAB_SCHEMA). The high/low flag comes from the printed range; the report's own H/L mark is
     *  used only for a row with no printed range, so a flag is never taken on the model's word alone. */
    fun geminiLab(o: JsonObject): LabReading {
        if (o.bool("is_lab_report") == false) return LabReading()
        val rows = o.objects("tests").ifEmpty { o.objects("results") }
        return checkLab(Readings.normalise(LabReading(
            lab = o.s("lab"), date = o.s("report_date").ifBlank { o.s("date") },
            results = rows.mapNotNull { r ->
                val name = r.s("name").ifBlank { r.s("test") }.replace(Regex("""\s+"""), " ").trim(' ', ':', '-', '|')
                    .replace(Regex("""^[^\p{L}\p{N}(]+"""), "")        // "{ # } MPV", "* Haemoglobin": footnote markers
                val value = r.s("result").ifBlank { r.s("value") }
                if (letters(name) < 2 || value.isBlank()) return@mapNotNull null
                val range = r.s("reference_range")
                LabValue(name, value, r.s("unit"), refText = range,
                    flag = r.s("flag").uppercase().takeIf { range.isBlank() && (it == "H" || it == "L") })
            },
        )))
    }

    // services/api/app/vision/gemini_xray.py: calibrated on labelled films. Without the server's chest screening
    // model as a second opinion, a finding is shown only at the strict cutoff, and called "likely" at 95.
    const val SHOW_AT = 90
    const val LIKELY_AT = 95
    private val documents = setOf("lab_report", "prescription", "document", "photo", "other")

    /** Gemini's image JSON (XRAY_SCHEMA): the findings sure enough to show, strongest first; devices are not findings. */
    fun geminiImage(o: JsonObject): ImageReading {
        val modality = o.s("modality").ifBlank { "other" }
        val findings = o.objects("findings").mapNotNull { f ->
            val conf = f["confidence"].num()?.let { Math.round(it).toInt() } ?: return@mapNotNull null
            val cat = f.s("category").ifBlank { "other" }
            if (cat == "device" || conf < SHOW_AT) return@mapNotNull null
            ImageFinding(f.s("plain").ifBlank { f.s("label") }, f.s("label"), f.s("location"), cat, conf.coerceIn(0, 100),
                if (conf >= LIKELY_AT) "likely" else "possible", f.bool("urgent") == true, box(f["box_2d"]))
        }.sortedByDescending { it.confidence }.take(6)
        return ImageReading(modality, o.s("body_part"), o.s("view"), o.s("image_quality").ifBlank { "good" },
            o.s("summary"), if (modality in documents) emptyList() else findings, supported = modality !in documents)
    }

    /** [ymin, xmin, ymax, xmax] in 0-1000, or null for a dot or the whole image. */
    fun box(e: JsonElement?): List<Int>? {
        val v = (e as? JsonArray)?.mapNotNull { it.num() } ?: return null
        if (v.size != 4) return null
        val (y0, x0, y1, x1) = v.map { it.coerceIn(0.0, 1000.0) }
        if (y1 - y0 < 8 || x1 - x0 < 8 || (y1 - y0) * (x1 - x0) > 0.95e6) return null
        return listOf(y0, x0, y1, x1).map { Math.round(it).toInt() }
    }

    /** The SushrutAI server's `GET /prescriptions/{id}`. */
    fun serverPrescription(o: JsonObject) = PrescriptionReading(
        doctor = (o["doctor"] as? JsonObject)?.s("name").orEmpty(), date = o.s("date"),
        medicines = o.objects("medications").map { m ->
            val timing = (m["timing"] as? JsonPrimitive)?.content ?: (m["timing"] as? JsonObject)?.s("text").orEmpty()
            RxMedicine(m.s("name"), m.s("strength"), m.s("form"), m.s("frequency_raw").ifBlank { m.s("raw") }, timing.takeIf { it != "null" }.orEmpty(),
                (m["duration_days"] as? JsonPrimitive)?.intOrNull, m.s("instructions"), (m["needs_review"] as? JsonPrimitive)?.booleanOrNull ?: false,
                matchBand = m.s("match_band"),
                matchedName = m.s("product_id").takeIf { it.isNotBlank() }?.let { pid ->
                    m.objects("candidates").firstOrNull { it.s("id") == pid }?.s("name") }.orEmpty(),
                productId = m.s("product_id"),
                choices = if (m.s("match_band") == "confirm") m.objects("candidates").map { it.s("name") }.filter { it.isNotBlank() } else emptyList(),
                choiceIds = if (m.s("match_band") == "confirm") m.objects("candidates").filter { it.s("name").isNotBlank() }.map { it.s("id") } else emptyList())
        }.filter { it.name.isNotBlank() },
        diagnosis = o.strings("diagnosis"), tests = o.strings("tests"), advice = o.strings("advice"),
        alerts = o.objects("alerts").map { it.s("text") }.filter { it.isNotBlank() },
    )

    /** The server's `POST /reports/parse`. */
    fun serverLab(o: JsonObject) = Readings.normalise(LabReading(results = o.objects("results").map { r ->
        LabValue(r.s("display").ifBlank { r.s("test_name") }, r.s("value_text").ifBlank { r.s("value") }, r.s("unit"),
            r["ref_low"].num(), r["ref_high"].num(), flag = r.s("flag").uppercase().takeIf { it == "H" || it == "L" },
            check = r.s("check"))
    }))

    /** The server's `POST /images/analyze` (its findings are already filtered, with the chest screening model's say). */
    fun serverImage(o: JsonObject): ImageReading {
        val modality = o.s("modality").ifBlank { "other" }
        if (o.bool("supported") == false) return ImageReading(modality, summary = o.s("message"), supported = false)
        return ImageReading(modality, o.s("body_part"), o.s("view"), o.s("image_quality").ifBlank { "good" }, o.s("description"),
            o.objects("findings").map { f ->
                ImageFinding(f.s("text").ifBlank { f.s("label") }, f.s("label"), f.s("location"), f.s("key").ifBlank { "other" },
                    f["confidence"].num()?.toInt() ?: 0, f.s("band").ifBlank { "possible" }, f.bool("urgent") == true, box(f["box_2d"]))
            })
    }
}

/** Gemini reads the photo on the phone's route (Firebase AI Logic, App Check protected), with the same prompts and
 *  schemas the server uses, at temperature 0 so the same page reads the same way twice. */
class FirebaseDocumentReader(
    private val context: Context,
    private val modelName: String,
    /** The medicine catalogue for checking read names (null when none is on the phone yet). */
    private val catalogue: (suspend () -> MedicineMatcher.Index?)? = null,
) : DocumentReader {
    private val str get() = Schema.string()
    private val strings get() = Schema.array(Schema.string())

    private val rxSchema by lazy {
        Schema.obj(mapOf(
            "is_prescription" to Schema.boolean(),
            "doctor_name" to str, "clinic" to str, "date" to str, "diagnosis" to strings,
            "medicines" to Schema.array(Schema.obj(mapOf(
                "as_written" to str, "name" to str, "form" to str, "strength" to str, "frequency" to str, "timing" to str,
                "duration" to str, "legibility" to Schema.enumeration(listOf("clear", "partly", "unclear")),
                "other_readings" to strings,
            ), optionalProperties = listOf("form", "strength", "frequency", "timing", "duration", "other_readings"))),
            "tests" to strings, "advice" to strings, "follow_up" to str,
        ), optionalProperties = listOf("doctor_name", "clinic", "date", "diagnosis", "tests", "advice", "follow_up"))
    }

    private val labSchema by lazy {
        Schema.obj(mapOf(
            "is_lab_report" to Schema.boolean(), "lab" to str, "report_date" to str,
            "tests" to Schema.array(Schema.obj(mapOf(
                "name" to str, "result" to str, "unit" to str, "reference_range" to str,
                "flag" to Schema.enumeration(listOf("H", "L", "none")),
            ))),
        ), optionalProperties = listOf("lab", "report_date"))
    }

    private val xraySchema by lazy {
        Schema.obj(mapOf(
            "modality" to Schema.enumeration(MODALITIES), "body_part" to str, "view" to str,
            "image_quality" to Schema.enumeration(listOf("good", "limited", "poor")),
            "review" to str,
            "findings" to Schema.array(Schema.obj(mapOf(
                "label" to str,
                "category" to Schema.enumeration(listOf("lung_opacity", "effusion", "cardiomegaly", "pneumothorax", "edema",
                    "nodule_mass", "fracture", "dislocation", "device", "other")),
                "plain" to str, "location" to str, "confidence" to Schema.integer(),
                "box_2d" to Schema.array(Schema.integer()), "urgent" to Schema.boolean(),
            ))),
            "summary" to str,
        ), optionalProperties = listOf("body_part", "view", "review"))
    }

    override suspend fun read(kind: String, image: ByteArray, mime: String, lang: String): ReadOutcome {
        if (FirebaseApp.getApps(context).isEmpty()) return ReadOutcome.Failed(AiFailure.NOT_CONFIGURED, "Firebase is not set up in this build")
        val (system, prompt, schema) = when (kind) {
            "lab" -> Triple(LAB_SYSTEM, LAB_PROMPT, labSchema)
            "xray" -> Triple(XRAY_SYSTEM, XRAY_PROMPT.replace("{lang}", LANG_NAMES[lang] ?: "English"), xraySchema)
            else -> Triple(RX_SYSTEM, RX_PROMPT, rxSchema)
        }
        val model = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = schema
                temperature = 0f
                maxOutputTokens = if (kind == "lab") 8192 else 4096
                thinkingConfig = thinkingConfig { thinkingBudget = FirebaseAiProvider.THINKING_BUDGET }
            },
            systemInstruction = content { text(system) },
        )
        val text = try {
            model.generateContent(content { inlineData(image, mime); text(prompt) }).text.orEmpty()
        } catch (e: Exception) {
            return ReadOutcome.Failed(if (e is IOException || e.cause is IOException) AiFailure.OFFLINE else AiFailure.SERVER_ERROR,
                e.message?.take(200) ?: e.javaClass.simpleName)
        }
        val o = DocumentParsing.obj(text) ?: return ReadOutcome.Failed(AiFailure.BAD_RESPONSE, "Gemini returned no usable reading")
        return ReadOutcome.Ok(when (kind) {
            "lab" -> HealthRecord("lab", "gemini", lab = DocumentParsing.geminiLab(o))
            "xray" -> HealthRecord("xray", "gemini", image = DocumentParsing.geminiImage(o))
            else -> HealthRecord("prescription", "gemini", prescription = DocumentParsing.matchMedicines(
                DocumentParsing.geminiPrescription(o), runCatching { catalogue?.invoke() }.getOrNull()))
        })
    }

    companion object {
        val MODALITIES = listOf("chest_xray", "other_xray", "ct", "mri", "ultrasound", "skin", "eye_fundus", "ecg", "lab_report",
            "prescription", "document", "photo", "other")
        val LANG_NAMES = mapOf("en" to "English", "bn" to "Bengali", "hi" to "Hindi", "as" to "Assamese", "gu" to "Gujarati",
            "kn" to "Kannada", "ml" to "Malayalam", "mr" to "Marathi", "or" to "Odia", "pa" to "Punjabi", "ta" to "Tamil", "te" to "Telugu")

        // services/api/app/ocr/transcript.py
        const val RX_SYSTEM = "You transcribe Indian doctors' prescriptions for a patient app. Accuracy matters more than " +
            "completeness: never guess a medicine name you cannot read, never add anything not written."
        const val RX_PROMPT = """Read this prescription (printed and/or handwritten, may mix English with Indian languages).

medicines: only the medicines the doctor is prescribing now - lines that start with Tab, Cap, Syp, Inj, Susp, Drops,
Oint, Sachet, Cream, Gel, Rx or a number. NOT: tests/investigations, advice (diet, rest, exercise), the clinic's
letterhead, printed adverts or logos, medicine names in the history or allergy section, or crossed-out lines.
For each one, copy as written:
- as_written: the whole line (name, strength, dose, how often, when, how long)
- name: the medicine's name without Tab/Cap/Syp prefix and without the dose schedule (keep suffixes like D, DSR, XL, 625, Forte)
- form: tablet, capsule, syrup, injection, drops, ointment, cream, gel, sachet, suspension, inhaler or other
- strength: e.g. "500 mg", "60K", "5 ml" ("" if not written)
- frequency: as written, e.g. "1-0-1", "BD", "TDS", "OD", "SOS", "once a week" ("" if not written)
- timing: e.g. "after food", "before breakfast", "at night" ("" if not written)
- duration: e.g. "5 days", "1 month", "x 10d" ("" if not written)
- legibility: clear, partly (some letters guessed) or unclear (the name itself is uncertain)
- other_readings: when legibility is partly or unclear, up to 2 other ways the name could be read, most likely
  first, spelled as letters you see (do not invent a medicine to fit); [] when the name is clear
tests: tests or investigations advised. diagnosis: the diagnosis or complaint if written.
advice: non-medicine instructions. follow_up: when to come back, as written.
doctor_name, clinic, date: as printed or written ("" if absent).
is_prescription: false if this page is not a prescription at all."""

        // services/api/app/clinical/labs.py
        const val LAB_SYSTEM = "You transcribe printed medical laboratory reports for a patient app. Copy numbers exactly as printed " +
            "- a wrong digit is worse than a missing row. Never interpret, never add rows that are not printed."
        const val LAB_PROMPT = """Read every test result row on this lab report (all tables, all sections, every page part
shown). One entry per measured test:
- name: the test name as printed (e.g. "Haemoglobin", "S. Creatinine", "SGPT (ALT)")
- result: the measured value exactly as printed, digits and decimal point unchanged (e.g. "10.2", "<0.5", "1,52,000")
- unit: as printed ("" if none)
- reference_range: the printed reference / normal / biological range for this row exactly as printed
  (e.g. "13.0 - 17.0", "< 200", "Up to 40", "0.6-1.1"); "" if none is printed for this row
- flag: "H" or "L" only if the report itself marks the result high or low (H, L, *, bold, arrow), else "none"
Skip headings, method names, specimen lines, comments and interpretation text. Rows whose result is a word
(Negative, Reactive, Pale yellow) go in with that word as the result.
lab: the laboratory's name ("" if absent). report_date: the date the sample was collected or reported ("" if absent).
is_lab_report: false if this page is not a lab report."""

        // services/api/app/vision/gemini_xray.py (v2, the version the server uses)
        const val XRAY_SYSTEM = "You are a careful radiology assistant for a patient app in India. Report only what is visible on this " +
            "image. Normal films are common, but subtle findings (a faint lung patch, a thin fracture line) are easy " +
            "to miss: look systematically before you decide. Never give a definitive diagnosis."
        const val XRAY_PROMPT = """Look at this medical image.
modality: one of chest_xray, other_xray, ct, mri, ultrasound, skin, eye_fundus, ecg, lab_report, prescription,
document, photo, other. body_part and view (e.g. "chest", "PA"; "left wrist", "lateral").
image_quality: good, limited (rotated, under/over-exposed, cropped) or poor.
review: before listing findings, check systematically in under 80 words.
- Chest film: each lung zone (upper, middle, lower; right and left) for patchy or hazy opacity, air bronchograms
  or loss of a heart or diaphragm border; costophrenic angles; heart size; pleura for a lung edge.
- Bone or joint film: trace the outer edge (cortex) of every bone shown for a break, step, bulge or buckle; look
  for a dark or bright line across the bone, angulation, joint alignment and soft-tissue swelling.
findings: each abnormality you see after this review, most important first (at most 6). Lines, tubes, leads and
other devices are not findings: leave them out. For each:
- label: the radiology term (e.g. "right lower zone consolidation", "left pleural effusion", "distal radius fracture")
- category: one of lung_opacity, effusion, cardiomegaly, pneumothorax, edema, nodule_mass, fracture, dislocation,
  device, other
- plain: the same in simple words a patient understands, without frightening language
- location: where it is on the patient's body (patient's left/right; the film's left is the patient's right)
- confidence: 0-100, how sure you are that this finding is truly present (50 = coin flip)
- box_2d: [ymin, xmin, ymax, xmax] tightly around the finding, normalised to 0-1000 on this image
- urgent: true only for findings that need same-day care (e.g. large pneumothorax, displaced fracture)
summary: 2-4 short sentences in {lang} for the patient: what kind of image it is, what looks normal, what may
need a doctor's attention. If you report no fracture on a bone film, say none was clearly seen and that small breaks
can be missed on an X-ray; never say the bone is definitely not broken. No diagnosis, no medicines."""
    }
}
