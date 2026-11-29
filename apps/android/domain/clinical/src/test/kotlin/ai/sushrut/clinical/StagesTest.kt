package ai.sushrut.clinical

import org.junit.Assert.assertEquals
import org.junit.Test

class StagesTest {
    @Test
    fun `server values parse and unknown values fall back safely`() {
        assertEquals(ConsultationStage.EMERGENCY_ESCALATION, ConsultationStage.parse("EMERGENCY_ESCALATION"))
        assertEquals(ConsultationStage.SYMPTOM_COLLECTION, ConsultationStage.parse("SOMETHING_NEW"))
        assertEquals(ConversationCategory.CLARIFICATION_REQUIRED, ConversationCategory.parse(null))
    }

    @Test
    fun `vocabulary matches the backend`() {
        assertEquals(16, ConsultationStage.entries.size)
        assertEquals(17, ConversationCategory.entries.size)
    }
}
