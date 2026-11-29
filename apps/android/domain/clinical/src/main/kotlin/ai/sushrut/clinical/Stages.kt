package ai.sushrut.clinical

/**
 * Consultation stages and conversation categories — the same controlled vocabulary as the backend
 * (`services/api/app/conversation/classification.py`), so both AI routes render identical cards.
 * Phase 2 ports the classifier, router, investigations, question loop and safety rules into this module.
 */
enum class ConsultationStage {
    GREETING_AND_ONBOARDING, CHIEF_COMPLAINT_IDENTIFICATION, SYMPTOM_COLLECTION, SYMPTOM_CHARACTERIZATION,
    MEDICAL_HISTORY_COLLECTION, INITIAL_SYMPTOM_ANALYSIS, INITIAL_CLINICAL_ASSESSMENT, TARGETED_FOLLOW_UP,
    DIFFERENTIAL_ASSESSMENT, INVESTIGATION_PLANNING, GUIDANCE_AND_RECOMMENDATIONS, ASSESSMENT_REVIEW,
    CONSULTATION_SUMMARY, FOLLOW_UP_AND_MONITORING, EMERGENCY_ESCALATION, CONSULTATION_COMPLETED;

    companion object {
        /** Unknown values from the server never crash the app; they fall back to symptom collection. */
        fun parse(value: String?): ConsultationStage =
            entries.firstOrNull { it.name == value } ?: SYMPTOM_COLLECTION
    }
}

enum class ConversationCategory {
    PATIENT_HISTORY, SYMPTOM_REPORTING, SYMPTOM_ANALYSIS, CLINICAL_QUESTIONING, INITIAL_ASSESSMENT,
    POSSIBLE_CONDITIONS, FURTHER_QUESTIONING, MEDICAL_GUIDANCE, TESTS_INVESTIGATIONS, TREATMENT_MEDICATION,
    EMERGENCY_ASSESSMENT, PATIENT_EDUCATION, CONSULTATION_SUMMARY, CORRECTION, CONVERSATION,
    GENERAL_HEALTH_QUERY, CLARIFICATION_REQUIRED;

    companion object {
        fun parse(value: String?): ConversationCategory =
            entries.firstOrNull { it.name == value } ?: CLARIFICATION_REQUIRED
    }
}
