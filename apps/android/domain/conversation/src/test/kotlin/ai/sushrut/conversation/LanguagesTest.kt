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

    @Test fun `all web languages except Urdu`() {
        assertEquals(listOf("en", "hi", "bn", "ta", "te", "mr", "gu", "kn", "ml", "or", "pa", "as"), Languages.SUPPORTED)
        assertEquals("ta", Languages.detect("எனக்கு தலைவலி இருக்கிறது", "en"))
        assertEquals("te", Languages.detect("నాకు జ్వరం ఉంది", "en"))
        assertEquals("pa", Languages.detect("ਮੈਨੂੰ ਬੁਖਾਰ ਹੈ", "en"))
        assertEquals("mr", Languages.detect("मला ताप आहे", "mr"))      // Devanagari stays Marathi when Marathi is chosen
        assertEquals("as", Languages.detect("মোৰ জ্বৰ হৈছে", "as"))    // Bengali script stays Assamese when Assamese is chosen
        assertEquals("ta-IN", Languages.bcp47("ta"))
    }

    @Test fun `text answers in other languages carry no English sentences from the phone`() {
        val now = java.time.LocalDateTime.of(2026, 11, 29, 13, 0)
        val p = ConsultationEngine.prepare(TurnInput("I have pain in my knee", "ta", emptyList(), EngineState(), ProfileFacts(), now))
        val tamil = "முழங்கால் வலி பொதுவானது. ஒரு எலும்பியல் நிபுணரை பார்க்கவும். இது விழுந்த பிறகு தொடங்கியதா?"
        val o = ConsultationEngine.compose(p, ModelAnswer(tamil, provider = "firebase"))
        // A follow-up turn keeps its last two sentences: the point and the question
        assertEquals("ஒரு எலும்பியல் நிபுணரை பார்க்கவும். இது விழுந்த பிறகு தொடங்கியதா?", o.reply)
        org.junit.Assert.assertNotNull("the question card is still shown", o.cards.question)
        org.junit.Assert.assertTrue(Prompts.language("ta").contains("Tamil"))
    }

    @Test fun `voice language codes`() {
        assertEquals("bn-IN", Languages.bcp47("bn")); assertEquals("hi-IN", Languages.bcp47("hi")); assertEquals("en-IN", Languages.bcp47("en"))
    }
}
