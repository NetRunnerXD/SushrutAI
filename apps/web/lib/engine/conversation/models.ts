// Port of Models.kt: the UI-facing consultation models (stored as JSON so History re-renders what was shown live).
export interface ClassificationDto {
  primaryCategory: string; secondaryCategories: string[]; stage: string; responseType: string; safetyLevel: string;
  relatedSymptoms: string[]; questionDimension: string | null; primaryLabel: string; stageLabel: string;
}
export interface ChatTurn { id: string; role: 'user' | 'assistant'; text: string; at: number; cards?: TurnCards | null; classification?: ClassificationDto | null }
export interface SymptomChip { name: string; label: string; detail?: string | null; severity?: string | null }
export interface QuestionCard { key: string | null; text: string; answerType: string; reason?: string | null; quickReplies: string[] }
export interface ConditionDto { name: string; nameEn: string; likelihood: string | null; trend: string; status: string; supporting: string[] }
export interface DoctorCard {
  title: string; doctorTitle: string; department: string; qualification: string; tier: string; tierLabel: string; urgency: string;
  timing: string; confidence: string; why: string; alternative: string | null; carry: string[]; warningSigns: string[]; glossary: Record<string, string>;
}
export interface TestDto { name: string; priority: string; why: string; interpretedBy: string; note: string | null }
export interface EmergencyCard { kind: string; messages: string[]; callNumbers: string[] }
export interface SourceDto { n: number; title: string; url: string | null }
export interface TurnCards {
  emergency: EmergencyCard | null; symptoms: SymptomChip[]; question: QuestionCard | null; conditions: ConditionDto[];
  doctor: DoctorCard | null; tests: TestDto[]; carePlan: string[]; selfCare: string[]; watchFor: string[]; prohibitedFood: string[];
  stagesVisited: string[]; activeStage: string | null;
  /** device | firebase | server — who wrote the reply text (cards always come from the device). */
  answeredBy: string;
  aiNote: string | null; sources: SourceDto[]; more: string | null;
}
export const turnCards = (p: Partial<TurnCards> = {}): TurnCards => ({
  emergency: null, symptoms: [], question: null, conditions: [], doctor: null, tests: [], carePlan: [], selfCare: [], watchFor: [],
  prohibitedFood: [], stagesVisited: [], activeStage: null, answeredBy: 'device', aiNote: null, sources: [], more: null, ...p,
});
export type ConsultationPhase = 'IDLE' | 'QUESTIONING' | 'CONCLUDED' | 'POST_CONCLUSION';
export interface EngineState {
  askedKeys: string[]; routingSaidDoctor: string | null; routingSaidTests: string[]; routingSaidUrgency: string | null;
  lastConditions: ConditionDto[]; phase: ConsultationPhase; questionsAsked: number; lastTopCondition: string | null;
  topConditionStreak: number; openingAsked: number; openingTopic: string | null;
}
export const engineState = (p: Partial<EngineState> = {}): EngineState => ({
  askedKeys: [], routingSaidDoctor: null, routingSaidTests: [], routingSaidUrgency: null, lastConditions: [], phase: 'IDLE',
  questionsAsked: 0, lastTopCondition: null, topConditionStreak: 0, openingAsked: 0, openingTopic: null, ...p,
});
export interface ProfileFacts {
  name: string | null; ageYears: number | null; sex: string | null; conditions: string[]; medications: string[]; allergies: string[]; smoking: string | null;
}
export const profileFacts = (p: Partial<ProfileFacts> = {}): ProfileFacts => ({
  name: null, ageYears: null, sex: null, conditions: [], medications: [], allergies: [], smoking: null, ...p,
});
export interface ProfileSuggestion { kind: string; value: string }
export interface ConsultationSummary {
  symptoms: SymptomChip[]; doctor: string | null; qualification: string | null; timing: string | null; tests: string[];
  emergency: boolean; questionsAnswered: number; text: string;
}
