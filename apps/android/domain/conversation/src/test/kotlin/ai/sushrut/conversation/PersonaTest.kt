package ai.sushrut.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class PersonaTest {
    private val now = LocalDateTime.of(2026, 11, 30, 12, 0)

    @Test fun closersInEnglishBengaliHinglish() {
        listOf("Thank you", "thanks!", "Thanks a lot doctor", "thank you so much", "ok thanks", "ok bye", "Bye", "that's all",
            "Thats all, thank you", "nothing else", "thx", "ধন্যবাদ", "অনেক ধন্যবাদ", "আচ্ছা ধন্যবাদ", "আর কিছু না", "dhonnobad",
            "onek dhonnobad", "shukriya", "bahut bahut dhanyavad", "धन्यवाद", "ठीक है, शुक्रिया", "ok thank you, I'm feeling better now",
            "Thank you Sushrut AI 🙏", "okay got it thanks", "good night")
            .forEach { assertTrue("closer: $it", Persona.isCloser(it)) }
    }

    @Test fun notClosers() {
        listOf("", "ok", "yes", "thank you, but my headache is still there", "thanks, what should I eat?", "no more pain since yesterday",
            "I have fever for 3 days", "ধন্যবাদ, কিন্তু মাথা ব্যথা কমেনি", "thik ache", "bye the way my knee hurts")
            .forEach { assertFalse("not a closer: $it", Persona.isCloser(it)) }
    }

    @Test fun greetings() {
        listOf("hello", "Hi!", "hey there", "Namaste", "namaskar doctor", "হ্যালো", "নমস্কার", "नमस्ते जी", "who are you?",
            "Who are you", "what is your name", "আপনি কে?", "tumi ke", "hello, how are you?", "Good morning")
            .forEach { assertTrue("greeting: $it", Persona.isGreeting(it)) }
        listOf("hi I have a headache", "hello my stomach hurts", "who is a cardiologist", "ok", "thank you", "headache")
            .forEach { assertFalse("not a greeting: $it", Persona.isGreeting(it)) }
    }

    @Test fun disclaimerSentencesAreRemoved() {
        assertEquals("Rest and drink fluids.", Persona.stripDisclaimers("Rest and drink fluids. This is not a diagnosis."))
        assertEquals("It could be a migraine.", Persona.stripDisclaimers("It could be a migraine — this is not a medical diagnosis."))
        assertEquals("See a doctor soon.", Persona.stripDisclaimers("This is health information, not a diagnosis. See a doctor soon."))
        assertEquals("From what you told me, it matches a viral fever.",
            Persona.stripDisclaimers("From what you told me, it matches a viral fever, but this is not a confirmed diagnosis."))
        assertEquals("বিশ্রাম নিন।", Persona.stripDisclaimers("বিশ্রাম নিন। এটা রোগ নির্ণয় নয়।"))
        assertEquals("आराम करें।", Persona.stripDisclaimers("आराम करें। यह निदान नहीं है।"))
        assertEquals("Please rest.", Persona.stripDisclaimers("Please rest. This is not medical advice."))
        val plain = "A doctor can confirm the diagnosis after an examination."
        assertEquals(plain, Persona.stripDisclaimers(plain))
        assertEquals("Rest.", Prompts.guard("Rest. This is not a diagnosis.").first)
    }

    @Test fun introAndRepliesInEveryLanguage() {
        Languages.SUPPORTED.forEach { lang ->
            assertTrue(Persona.intro(lang).contains("AI"))
            assertFalse(Persona.closingReply(lang).contains('?'))
            assertTrue(Persona.greetingReply(lang).isNotBlank())
        }
        assertEquals("Hello! I'm Sushrut AI, your personal health assistant. I can help you understand symptoms, medicines, " +
            "and when to see a doctor. What's bothering you today?", Persona.intro("en"))
        Languages.SUPPORTED.forEach { lang ->
            assertEquals(Persona.intro(lang), Persona.greetingReply(lang))
            assertTrue(lang, Persona.intro(lang).contains("Sushrut AI"))
        }
        assertTrue(Prompts.system("en", true).contains("NO DISCLAIMERS"))
    }

    private fun turn(text: String, lang: String = "en", history: List<ChatTurn> = emptyList(), state: EngineState = EngineState()) =
        ConsultationEngine.prepare(TurnInput(text, lang, history, state, now = now))

    @Test fun greetingGetsIdentityAndNoCards() {
        val p = turn("hello")
        assertTrue(p.greetingTurn); assertFalse(p.wantsAi)
        val o = ConsultationEngine.compose(p, null)
        assertEquals(Persona.greetingReply("en"), o.reply)
        assertNull(o.cards.question); assertNull(o.cards.doctor)
        assertTrue(o.cards.symptoms.isEmpty() && o.cards.tests.isEmpty())
        val bn = ConsultationEngine.compose(turn("নমস্কার", "bn"), null)
        assertEquals(Persona.greetingReply("bn"), bn.reply)
    }

    @Test fun thankYouEndsWithoutAQuestionOrCards() {
        val first = ConsultationEngine.turn(TurnInput("I have had a headache for 2 days", "en", emptyList(), EngineState(), now = now))
        val hist = listOf(ChatTurn("u", "user", "I have had a headache for 2 days", 0, classification = first.patientClassification),
            ChatTurn("a", "assistant", first.reply, 1, first.cards, first.assistantClassification))
        listOf("thank you", "ok bye", "ধন্যবাদ", "dhonnobad").forEach { said ->
            val p = turn(said, "en", hist, first.state)
            assertTrue(said, p.closerTurn); assertFalse(p.wantsAi)
            val o = ConsultationEngine.compose(p, null)
            assertEquals(Persona.closingReply("en"), o.reply)
            assertFalse(o.reply.contains('?'))
            assertNull(o.cards.question); assertNull(o.cards.doctor)
            assertTrue(o.cards.symptoms.isEmpty() && o.cards.tests.isEmpty())
            assertTrue(ConsultationEngine.early(p, first.cards).symptoms.isEmpty())
        }
    }

    @Test fun emergencyIsNeverSmallTalk() {
        val p = turn("thank you, but I have severe chest pain and can't breathe")
        assertFalse(p.smallTalk)
        assertTrue(p.emergency)
    }
}
