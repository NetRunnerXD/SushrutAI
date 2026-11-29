package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

class LanguagesTest {
    @Test fun `script decides the language`() {
        assertEquals("bn", Languages.detect("আমার মাথাব্যথা হচ্ছে", "en"))
        assertEquals("hi", Languages.detect("मुझे बुखार है", "en"))
        assertEquals("en", Languages.detect("I have a headache", "bn"))
        // Mixed: mostly Bengali with an English word
        assertEquals("bn", Languages.detect("আমার BP বেশি হয়েছে মনে হচ্ছে", "en"))
        // Nothing to go on keeps the current language
        assertEquals("bn", Languages.detect("১২৩ ?", "bn"))
    }

    @Test fun `locked keeps the chosen language, unlocked follows the message`() {
        assertEquals("bn", Languages.forTurn("I have a headache", "bn", locked = true))
        assertEquals("en", Languages.forTurn("I have a headache", "bn", locked = false))
        assertEquals("hi", Languages.forTurn("सिर में दर्द है", "en", locked = false))
    }

    @Test fun `voice language codes`() {
        assertEquals("bn-IN", Languages.bcp47("bn")); assertEquals("hi-IN", Languages.bcp47("hi")); assertEquals("en-IN", Languages.bcp47("en"))
    }
}
