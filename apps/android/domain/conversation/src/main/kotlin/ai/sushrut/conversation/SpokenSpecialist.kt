package ai.sushrut.conversation

/**
 * The specialist a spoken (Gemini Live) conclusion named, in English, Bengali or Hindi. The doctor card must match
 * what the person heard: the voice once said "an infectious disease specialist" while the card showed Neurologist.
 */
object SpokenSpecialist {
    /** Specialty key (as in RoutingData.LEGACY_SPECIALIST) → the words that name it. Most specific first. */
    private val NAMES: List<Pair<String, List<String>>> = listOf(
        "Infectious Disease" to listOf("infectious disease", "infection specialist", "ইনফেকশাস ডিজিজ", "ইনফেকশন বিশেষজ্ঞ", "সংক্রামক রোগ", "संक्रामक रोग", "इन्फेक्शियस डिजीज"),
        "Neurosurgery" to listOf("neurosurgeon", "নিউরোসার্জন", "न्यूरोसर्जन"),
        "Neurology" to listOf("neurologist", "নিউরোলজিস্ট", "স্নায়ুরোগ বিশেষজ্ঞ", "न्यूरोलॉजिस्ट", "न्यूरोलोजिस्ट"),
        "Cardiology" to listOf("cardiologist", "heart specialist", "কার্ডিওলজিস্ট", "হৃদরোগ বিশেষজ্ঞ", "कार्डियोलॉजिस्ट", "हृदय रोग विशेषज्ञ"),
        "Gastroenterology" to listOf("gastroenterologist", "গ্যাস্ট্রোএন্টারোলজিস্ট", "গ্যাস্ট্রোএন্টেরোলজিস্ট", "गैस्ट्रोएंटेरोलॉजिस्ट"),
        "Hepatology" to listOf("hepatologist", "liver specialist", "হেপাটোলজিস্ট", "हेपेटोलॉजिस्ट"),
        "Nephrology" to listOf("nephrologist", "kidney specialist", "নেফ্রোলজিস্ট", "नेफ्रोलॉजिस्ट"),
        "Urology" to listOf("urologist", "ইউরোলজিস্ট", "यूरोलॉजिस्ट"),
        "Pulmonology" to listOf("pulmonologist", "chest specialist", "lung specialist", "পালমোনোলজিস্ট", "বক্ষরোগ বিশেষজ্ঞ", "पल्मोनोलॉजिस्ट"),
        "Dermatology" to listOf("dermatologist", "skin specialist", "ডার্মাটোলজিস্ট", "চর্মরোগ বিশেষজ্ঞ", "त्वचा रोग विशेषज्ञ", "डर्मेटोलॉजिस्ट"),
        "ENT" to listOf("ent specialist", "ent doctor", "otorhinolaryngologist", "ইএনটি", "নাক কান গলা", "ईएनटी", "नाक कान गला"),
        "Ophthalmology" to listOf("ophthalmologist", "eye specialist", "চক্ষু বিশেষজ্ঞ", "অফথালমোলজিস্ট", "नेत्र रोग विशेषज्ञ", "आंखों के डॉक्टर"),
        "Gynaecology" to listOf("gynaecologist", "gynecologist", "গাইনোকোলজিস্ট", "স্ত্রীরোগ বিশেষজ্ঞ", "स्त्री रोग विशेषज्ञ", "गायनेकोलॉजिस्ट"),
        "Orthopaedics" to listOf("orthopaedic", "orthopedic", "orthopaedician", "অর্থোপেডিক", "हड्डी रोग विशेषज्ञ", "ऑर्थोपेडिक"),
        "Endocrinology" to listOf("endocrinologist", "এন্ডোক্রিনোলজিস্ট", "एंडोक्राइनोलॉजिस्ट"),
        "Rheumatology" to listOf("rheumatologist", "রিউমাটোলজিস্ট", "रुमेटोलॉजिस्ट"),
        "Haematology" to listOf("haematologist", "hematologist", "হেমাটোলজিস্ট", "हेमेटोलॉजिस्ट"),
        "Psychiatry" to listOf("psychiatrist", "সাইকিয়াট্রিস্ট", "মনোরোগ বিশেষজ্ঞ", "मनोचिकित्सक"),
        "Oncology" to listOf("oncologist", "অনকোলজিস্ট", "ऑन्कोलॉजिस्ट"),
        "Paediatrics" to listOf("paediatrician", "pediatrician", "শিশু বিশেষজ্ঞ", "শিশুরোগ বিশেষজ্ঞ", "बाल रोग विशेषज्ञ"),
        "Dentistry" to listOf("dentist", "ডেন্টিস্ট", "দাঁতের ডাক্তার", "दंत चिकित्सक", "डेंटिस्ट"),
        "General Medicine" to listOf("general physician", "physician", "ফিজিশিয়ান", "জেনারেল ফিজিশিয়ান", "फिजिशियन", "सामान्य चिकित्सक"),
    )

    /**
     * The specialty the reply tells the person to see: the earliest-named specialist, a specific one ahead of a
     * general physician ("a physician or an infectious disease specialist" → Infectious Disease). Null: none named.
     */
    fun find(reply: String): String? {
        val low = reply.lowercase()
        val hits = NAMES.mapNotNull { (key, words) ->
            words.mapNotNull { w -> at(low, w.lowercase()) }.minOrNull()?.let { key to it }
        }
        return (hits.filter { it.first != "General Medicine" }.minByOrNull { it.second } ?: hits.minByOrNull { it.second })?.first
    }

    /** Index of [word] in [text] when it isn't the middle of a longer Latin word (so "ent" isn't found in "patient"). */
    private fun at(text: String, word: String): Int? {
        var i = text.indexOf(word)
        while (i >= 0) {
            val before = text.getOrNull(i - 1); val after = text.getOrNull(i + word.length)
            val latin = word.first().isLatin()
            if (!latin || ((before == null || !before.isLatin()) && (after == null || !after.isLatin()))) return i
            i = text.indexOf(word, i + 1)
        }
        return null
    }

    private fun Char.isLatin() = this in 'a'..'z'
}
