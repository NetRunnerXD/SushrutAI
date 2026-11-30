package ai.sushrut.app

import ai.sushrut.conversation.Languages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language the app offers has every screen string, with the same placeholders, in its own script.
 * Refill with tools/translate_strings.py after adding English strings.
 */
class TranslationsTest {
    private val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

    private fun strings(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "$dir/strings.xml"))
        val nodes = doc.getElementsByTagName("string")
        // Product names (translatable="false") are the same in every language
        return (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { e -> e.getAttribute("name") to e.textContent }
    }

    private val placeholder = Regex("%(?:\\d+\\$)?[sdf]|%%")
    private val script = mapOf(
        "hi" to 0x0900..0x097F, "mr" to 0x0900..0x097F, "bn" to 0x0980..0x09FF, "as" to 0x0980..0x09FF,
        "pa" to 0x0A00..0x0A7F, "gu" to 0x0A80..0x0AFF, "or" to 0x0B00..0x0B7F, "ta" to 0x0B80..0x0BFF,
        "te" to 0x0C00..0x0C7F, "kn" to 0x0C80..0x0CFF, "ml" to 0x0D00..0x0D7F,
    )

    @Test fun `every app language has all strings with the same placeholders`() {
        val en = strings("values")
        for (code in Languages.SUPPORTED - "en") {
            val tr = strings("values-$code")
            assertEquals("$code is missing strings", emptySet<String>(), en.keys - tr.keys)
            for ((k, v) in en) {
                assertEquals("$code/$k placeholders", placeholder.findAll(v).map { it.value }.sorted().toList(),
                    placeholder.findAll(tr.getValue(k)).map { it.value }.sorted().toList())
            }
        }
    }

    @Test fun `no letters from another Indian script`() {
        for ((code, own) in script) {
            for ((k, v) in strings("values-$code")) {
                val stray = v.filter { it.code in 0x0900..0x0DFF && it.code !in own && it !in "।॥" }
                assertTrue("$code/$k has '$stray': $v", stray.isEmpty())
            }
        }
    }
}
