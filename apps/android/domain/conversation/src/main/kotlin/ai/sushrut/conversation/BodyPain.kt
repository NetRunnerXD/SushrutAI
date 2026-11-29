package ai.sushrut.conversation

/**
 * Pain described the way people say it — "pain in my knee", "my knee hurts", "shoulder is aching", "হাঁটুতে ব্যথা",
 * "घुटने में दर्द" — rewritten in place to the phrases the clinical rules know ("knee pain", "shoulder joint pain" …),
 * so durations in the same sentence still attach. The server gets this from its AI extraction step; the phone has
 * only its rules, and without this "pain in my knee" found no symptom and the interview asked unrelated questions.
 */
object BodyPain {
    /** English body part → the phrase the rules recognise. */
    private val PARTS = linkedMapOf(
        "lower back" to "back pain", "back" to "back pain", "neck" to "neck pain",
        "knees" to "knee pain", "knee" to "knee pain",
        "joints" to "joint pain", "joint" to "joint pain",
        "shoulders" to "shoulder joint pain", "shoulder" to "shoulder joint pain",
        "hips" to "hip joint pain", "hip" to "hip joint pain",
        "ankles" to "ankle joint pain", "ankle" to "ankle joint pain",
        "wrists" to "wrist joint pain", "wrist" to "wrist joint pain",
        "elbows" to "elbow joint pain", "elbow" to "elbow joint pain",
        "legs" to "leg muscle pain", "leg" to "leg muscle pain", "calf" to "leg muscle pain",
        "arms" to "arm muscle pain", "arm" to "arm muscle pain", "muscles" to "muscle pain",
    )
    private val PART = PARTS.keys.joinToString("|") { Regex.escape(it) }
    private const val WHO = "(?:my|the|both|his|her|their|our|left|right|both of my|\\s)*"
    private const val PAIN = "(?:pain|pains|ache|aches|aching|soreness|discomfort)"

    private val PAIN_IN = Regex("(?i)\\b$PAIN\\s+(?:in|on|around|at)\\s+$WHO\\b($PART)\\b")
    private val PART_HURTS = Regex("(?i)\\b(?:$WHO)\\b($PART)\\s+(?:is\\s+|are\\s+|has\\s+been\\s+|have\\s+been\\s+|keeps\\s+)?" +
        "(?:hurts?|hurting|aches?|aching|paining|pains|sore|swollen and painful)\\b")
    private val PART_ACHE = Regex("(?i)\\b($PART)\\s*(?:ache|aches|soreness)\\b")
    private val AREA_HURTS = Regex("(?i)\\b(?:it|this)\\s+hurts\\s+(?:in|at)\\s+$WHO\\b($PART)\\b")

    /** Bengali and Hindi: the rules know কোমর/ঘাড় ব্যথা; knees and other joints are added as "knee pain" etc. */
    private val NATIVE = listOf(
        Regex("হাঁটু(?:তে|র|গুলো|দুটো)?\\s*(?:খুব\\s*)?ব্যথা") to "knee pain",
        Regex("(?:গাঁট|গাঁটে|জয়েন্ট|জয়েন্টে)\\s*(?:খুব\\s*)?ব্যথা") to "joint pain",
        Regex("কাঁধ(?:ে)?\\s*(?:খুব\\s*)?ব্যথা") to "shoulder joint pain",
        Regex("পিঠ(?:ে)?\\s*(?:খুব\\s*)?ব্যথা") to "back pain",
        Regex("घुटन(?:े|ों)\\s*(?:में\\s*)?दर्द") to "knee pain",
        Regex("जोड़ों\\s*(?:में\\s*)?दर्द") to "joint pain",
        Regex("कंधे\\s*(?:में\\s*)?दर्द") to "shoulder joint pain",
        Regex("पीठ\\s*(?:में\\s*)?दर्द") to "back pain",
    )

    fun normalise(text: String): String {
        var t = text
        for (re in listOf(PAIN_IN, PART_HURTS, AREA_HURTS, PART_ACHE)) {
            t = re.replace(t) { m -> PARTS[m.groupValues[1].lowercase()] ?: m.value }
        }
        for ((re, canon) in NATIVE) t = re.replace(t) { m -> "${m.value} ($canon)" }
        return t
    }
}
