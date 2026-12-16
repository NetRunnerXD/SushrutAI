// Port of Interview.kt: clinical/subject_context.py + clinical/interview.py (AdaptiveClinicalInterviewEngine).
import { rx, Rx, escapeRx } from './rx.ts';
import { distinct } from './kt.ts';
import { asIntOrNull, type Extraction } from './extract.ts';
import type { SafetyAssessment } from './safety.ts';
import { QuestionTopics } from './topics.ts';

export interface Subject { isThirdParty: boolean; relation: string | null; isFamily: boolean; age: number | null; gender: string | null }
const noSubject = (): Subject => ({ isThirdParty: false, relation: null, isFamily: false, age: null, gender: null });

type Rel = [Rx, string | null, string];
const rels = (l: Array<[string, string | null, string]>): Rel[] => l.map(([p, g, r]) => [rx(p, true), g, r]);
const FAMILY = rels([
  ['\\b(?:mother|mom|mummy|maa|ammi|মা|माँ|मम्मी)\\b', 'female', 'mother'],
  ['\\b(?:father|dad|daddy|papa|baba|abbu|বাবা|पापा|पिता)\\b', 'male', 'father'],
  ['\\b(?:son|ছেলে|बेटा)\\b', 'male', 'son'],
  ['\\b(?:daughter|মেয়ে|बेटी)\\b', 'female', 'daughter'],
  ['\\b(?:wife|স্ত্রী|বউ|पत्नी|बीवी)\\b', 'female', 'wife'],
  ['\\b(?:husband|স্বামী|বর|पति)\\b', 'male', 'husband'],
  ['\\b(?:spouse|partner)\\b', null, 'spouse'],
  ['\\b(?:brother|ভাই|দাদা|भाई)\\b', 'male', 'brother'],
  ['\\b(?:sister|বোন|দিদি|बहन)\\b', 'female', 'sister'],
  ['\\b(?:grandmother|grandma|nani|dadi|ঠাকুমা|দিদা|दादी|नानी)\\b', 'female', 'grandmother'],
  ['\\b(?:grandfather|grandpa|nana|dada|দাদু|ঠাকুরদা|दादा|नाना)\\b', 'male', 'grandfather'],
  ['\\b(?:baby|infant|toddler|kid|child|বাচ্চা|শিশু|बच्चा|बच्चे)\\b', null, 'child'],
  ['\\b(?:relative|uncle|aunt|cousin|nephew|niece|আত্মীয়|रिश्तेदार)\\b', null, 'relative'],
]);
const NON_FAMILY = rels([
  ['\\b(?:friend|buddy|roommate|বন্ধু|दोस्त)\\b', null, 'friend'],
  ['\\b(?:colleague|coworker|सहकर्मी)\\b', null, 'colleague'],
  ['\\b(?:neighbor|neighbour|প্রতিবেশী|पड़ोसी)\\b', null, 'neighbor'],
]);
const CUE = rx('\\b(?:my|our|for\\s+my|for\\s+a|his|her|their|আমার|मेरा|मेरी|मेरे)\\s+' +
  '(?:mother|mom|mummy|maa|ma|ammi|father|dad|daddy|papa|baba|abbu|son|daughter|wife|husband|spouse|partner|' +
  'brother|sister|grandmother|grandma|nani|dadi|grandfather|grandpa|nana|dada|baby|infant|toddler|kid|child|' +
  'relative|uncle|aunt|cousin|nephew|niece|friend|buddy|roommate|colleague|coworker|neighbor|neighbour|' +
  'মা|বাবা|ছেলে|মেয়ে|স্ত্রী|স্বামী|ভাই|বোন|বন্ধু|বাচ্চা|माँ|पापा|बेटा|बेटी|पत्नी|पति|भाई|बहन|दोस्त|बच्चा)\\b', true);
const AGE = rx('\\b(\\d{1,3})\\s*(?:-?\\s*(?:year|years|yr|yrs|y/o|yo)\\b|\\s*বছর|\\s*साल)|' +
  '\\b(?:age|aged|উমর|বয়স|उम्र)\\s*(?:is|of|:)?\\s*(\\d{1,3})\\b', true);
const FEMALE = rx('\\b(?:female|woman|girl|lady|she|her|মহিলা|মেয়ে|নারী|महिला|लड़की|औरत|स्त्री)\\b');
const MALE = rx('\\b(?:male|man|boy|gentleman|he|him|পুরুষ|ছেলে|पुरुष|लड़का|आदमी)\\b');
const OTHER = rx('\\b(?:non-?binary|other|transgender|অন্যান্য|अन्य)\\b');
const inAge = (n: number | null) => (n != null && n >= 1 && n <= 120 ? n : null);
const isDigitCh = (c: string) => /\p{Nd}/u.test(c);

export const SubjectContext = {
  parseAge(text: string): number | null {
    const m = AGE.find(text);
    if (m) { const v = inAge(asIntOrNull(m.group(1) ?? m.group(2))); if (v != null) return v; }
    const s = text.trim();
    return s.length > 0 && [...s].every(isDigitCh) ? inAge(asIntOrNull(s)) : null;
  },
  parseGender(text: string): string | null {
    const low = text.toLowerCase();
    if (FEMALE.containsMatchIn(low)) return 'female';
    if (MALE.containsMatchIn(low)) return 'male';
    if (OTHER.containsMatchIn(low)) return 'other';
    return null;
  },
  detect(text: string): Subject {
    const t = text.trim();
    if (!t || !CUE.containsMatchIn(t)) return noSubject();
    let best: [number, Rel, boolean] | null = null;
    for (const [list, fam] of [[FAMILY, true], [NON_FAMILY, false]] as Array<[Rel[], boolean]>)
      for (const rel of list) for (const m of rel[0].findAll(t)) if (best == null || m.end() > best[0]) best = [m.end(), rel, fam];
    if (!best) return noSubject();
    const [, rel, fam] = best;
    return { isThirdParty: true, relation: rel[2], isFamily: fam, age: SubjectContext.parseAge(t), gender: SubjectContext.parseGender(t) ?? rel[1] };
  },
};

export interface InterviewMemory {
  answeredTexts: string[]; askedTexts: string[]; activeSymptomNames: string[]; activeSymptomTriggers: string[];
  activeSymptomsHaveDuration: boolean; activeSymptomsHaveSeverity: boolean; knownMedications: string[]; knownConditions: string[];
  hasUnidentifiedMeds: boolean; hasDiscrepancies: boolean; profileAge: boolean; profileSex: boolean; profileName: boolean;
  profileSmoking: boolean; ageYears: number | null; sex: string | null;
}
export const interviewMemory = (p: Partial<InterviewMemory> = {}): InterviewMemory => ({
  answeredTexts: [], askedTexts: [], activeSymptomNames: [], activeSymptomTriggers: [], activeSymptomsHaveDuration: false,
  activeSymptomsHaveSeverity: false, knownMedications: [], knownConditions: [], hasUnidentifiedMeds: false, hasDiscrepancies: false,
  profileAge: false, profileSex: false, profileName: false, profileSmoking: false, ageYears: null, sex: null, ...p,
});

export interface InterviewGap {
  key: string; dimension: string; priority: number; reason: string; en: string; bn: string; hi: string;
  leadEn: string; leadBn: string; leadHi: string;
}
const gap = (key: string, dimension: string, priority: number, reason: string, en: string, bn: string, hi: string,
  leadEn = '', leadBn = '', leadHi = ''): InterviewGap => ({ key, dimension, priority, reason, en, bn, hi, leadEn, leadBn, leadHi });
export const gapText = (g: InterviewGap, lang: string) =>
  (lang === 'bn' ? `${g.leadBn}${g.bn}` : lang === 'hi' ? `${g.leadHi}${g.hi}` : `${g.leadEn}${g.en}`).trim();

export interface FollowUpQuestion { key: string; dimension: string; priority: number; question: string; reason: string; answerType: string }
export interface InterviewResult {
  outcome: string; // SUFFICIENT_INFORMATION | ADDITIONAL_INFORMATION_REQUIRED | URGENT_ESCALATION | PATIENT_DECLINED | PATIENT_REQUESTED_PAUSE
  question: FollowUpQuestion | null; continuationKey: string | null; continuationQuestion: string | null; candidatesRemaining: number;
}
const result = (outcome: string, p: Partial<InterviewResult> = {}): InterviewResult =>
  ({ outcome, question: null, continuationKey: null, continuationQuestion: null, candidatesRemaining: 0, ...p });

const DECLINE = rx("\\b(?:no more questions|don'?t ask|stop asking|skip this|prefer not to answer|enough questions|just tell me now)\\b|" +
  'আর প্রশ্ন করবেন না|প্রশ্ন চাই না|থাক এখন|বলুন কী করবো', true);
const PAUSE = rx('\\b(?:pause|wait a bit|talk later|hold on|take a break|রুকো|পরে বলবো|একটু থামুন)\\b', true);
const WS = /\s+/u;
const cache = new Map<string, Rx>();
const wordCache = new Map<string, RegExp>();
function has(pattern: string, text: string): boolean {
  let r = cache.get(pattern);
  if (!r) { r = rx(pattern); cache.set(pattern, r); }
  return r.containsMatchIn(text);
}

const CARE_LOOP: string[][] = [
  ['care_loop_meds',
    'Are you currently taking any regular medicines or home remedies for this, so I can check if anything might interact?',
    'আপনি কি এখন এর জন্য কোনো নিয়মিত ওষুধ বা ঘরোয়া টোটকা নিচ্ছেন, যাতে আমি দেখে নিতে পারি কোনো সমস্যা হবে কিনা?',
    'क्या आप अभी इसके लिए कोई नियमित दवा या घरेलू उपाय ले रहे हैं, ताकि मैं देख सकूँ कि कोई परेशानी तो नहीं होगी?'],
  ['care_loop_diet',
    'Would you like practical suggestions on what foods or drinks can help you recover comfortably right now?',
    'এখন তাড়াতাড়ি সুস্থ হতে কী ধরনের খাবার বা পানীয় খাওয়া ভালো এবং কী এড়িয়ে চলা উচিত, তা কি বলব?',
    'अभी जल्दी आराम के लिए क्या खाना-पीना बेहतर रहेगा और किन चीज़ों से परहेज़ करना चाहिए, क्या मैं बताऊँ?'],
  ['care_loop_redflags',
    'Would you like me to walk through the key warning signs to watch for over the next day or two?',
    'আগামী এক-দুই দিনে কোন কোন লক্ষণ দেখলে দ্রুত ডাক্তারের কাছে যাওয়া উচিত, তা কি সংক্ষেপে বলে দেব?',
    'अगले एक-दो दिनों में किन चेतावनी संकेतों पर तुरंत डॉक्टर को दिखाना चाहिए, क्या मैं संक्षेप में बताऊँ?'],
  ['care_loop_anything_else',
    "Is there any other symptom, medicine, or concern on your mind that we haven't covered yet?",
    'আপনার মনে কি আরও কোনো লক্ষণ, ওষুধ বা প্রশ্ন আছে যা আমরা এখনো আলোচনা করিনি?',
    'क्या आपके मन में कोई और लक्षण, दवा या सवाल है जिस पर हमने अभी तक बात नहीं की?'],
];

const COMPLAINT_LABELS = new Map<string, string[]>([
  ['dizziness', ['dizziness', 'মাথা ঘোরা', 'चक्कर']],
  ['head heaviness', ['head heaviness', 'মাথা ভার', 'सिर में भारीपन']],
  ['headache', ['headache', 'মাথাব্যথা', 'सिरदर्द']],
  ['weakness', ['weakness', 'দুর্বলতা', 'कमज़ोरी']],
  ['fever', ['fever', 'জ্বর', 'बुखार']],
  ['cough', ['cough', 'কাশি', 'खांसी']],
  ['chest pain', ['chest pain', 'বুকে ব্যথা', 'सीने में दर्द']],
  ['shortness of breath', ['shortness of breath', 'শ্বাসকষ্ট', 'सांस फूलने']],
  ['nausea', ['nausea', 'বমি বমি ভাব', 'जी मिचलाने']],
  ['vomiting', ['vomiting', 'বমি', 'उल्टी']],
  ['diarrhea', ['diarrhoea', 'পাতলা পায়খানা', 'दस्त']],
  ['abdominal pain', ['stomach pain', 'পেটে ব্যথা', 'पेट दर्द']],
  ['vision darkening', ['vision going dark', 'চোখে অন্ধকার দেখা', 'आँखों के आगे अंधेरा छाने']],
  ['fainting', ['fainting', 'অজ্ঞান হওয়া', 'बेहोशी']],
  ['rash', ['rash', 'র‍্যাশ বা চুলকানি', 'चकत्ते']],
  ['body ache', ['body ache', 'গা ব্যথা', 'बदन दर्द']],
  ['chills', ['chills', 'কাঁপুনি', 'कंपकंपी']],
  ['acidity', ['acidity', 'অম্বল', 'एसिडिटी']],
  ['constipation', ['constipation', 'কোষ্ঠকাঠিন্য', 'कब्ज़']],
  ['palpitations', ['palpitations', 'বুক ধড়ফড়', 'तेज़ धड़कन']],
  ['sore throat', ['sore throat', 'গলা ব্যথা', 'गले में खराश']],
  ['burning urination', ['burning when passing urine', 'প্রস্রাবে জ্বালা', 'पेशाब में जलन']],
  ['difficulty swallowing', ['trouble swallowing', 'গিলতে কষ্ট', 'निगलने में दिक्कत']],
  ['loss of appetite', ['loss of appetite', 'খিদে না থাকা', 'भूख न लगने']],
  ['insomnia', ['trouble sleeping', 'ঘুম না হওয়া', 'नींद न आने']],
]);

export interface NextQuestionOptions {
  memory?: InterviewMemory; alreadyAsked?: Set<string>; lang?: string; isSymptomTurn?: boolean;
  allowEmergencyInterrupt?: boolean; budget?: number | null; openingTopic?: string | null;
}

export const InterviewEngine = {
  complaintLabel(pos: string[], lang: string): string | null {
    if (pos.length < 1 || pos.length > 2 || pos.some((p) => !COMPLAINT_LABELS.has(p))) return null;
    const i = lang === 'bn' ? 1 : lang === 'hi' ? 2 : 0;
    return pos.map((p) => COMPLAINT_LABELS.get(p)![i]).join(lang === 'bn' ? ' আর ' : lang === 'hi' ? ' और ' : ' and ');
  },

  detectPatientControl(text: string): string | null {
    const t = text.trim();
    if (!t) return null;
    if (DECLINE.containsMatchIn(t)) return 'PATIENT_DECLINED';
    if (PAUSE.containsMatchIn(t) && t.split(WS).filter((w) => w.length > 0).length <= 8) return 'PATIENT_REQUESTED_PAUSE';
    return null;
  },

  answerType(q: string, dimension: string): string {
    if (dimension === 'duration' && has('(?i)how long|how many days|since when|कब से|कितने दिन|কত দিন', q)) return 'duration';
    if (dimension === 'severity' && has('(?i)mild|moderate|severe|how bad|कितना|कैसा|কতটা', q)) return 'severity';
    if (has('(?i)\\b(?:what|which|how\\s+(?:much|many|high|often))\\b|कितना|कितने|कौन|কত|কোন', q)) return 'free_text';
    if (has('(?i)^(?:are|is|do|does|did|have|has|was|were|will|would|could|can|with\\b|when it starts|since |क्या|আপনার কি|এর সাথে কি)', q.trim())) return 'yes_no';
    return 'free_text';
  },

  nextQuestion(userText: string, extraction: Extraction, safety: SafetyAssessment, opts: NextQuestionOptions = {}): InterviewResult {
    const memory = opts.memory ?? interviewMemory();
    const alreadyAsked = opts.alreadyAsked ?? new Set<string>();
    const lang = opts.lang ?? 'en';
    const isSymptomTurn = opts.isSymptomTurn ?? false;
    const budget = opts.budget ?? null;
    const openingTopic = opts.openingTopic ?? null;
    if ((opts.allowEmergencyInterrupt ?? true) && (safety.escalateNow || safety.interruptQuestioning)) return result('URGENT_ESCALATION');
    const ctl = InterviewEngine.detectPatientControl(userText);
    if (ctl) return result(ctl);

    const answered = [userText, extraction.normalizedText, ...memory.answeredTexts].join(' ').toLowerCase();
    const neg = new Set([...extraction.negatedSymptoms.map((s) => s.name.toLowerCase()), ...safety.negativeFindings.map((s) => s.toLowerCase())]);
    const posList = distinct([...extraction.symptoms.map((s) => s.name.toLowerCase()), ...memory.activeSymptomNames.map((s) => s.toLowerCase())]);
    const pos = new Set(posList);
    const triggers = distinct([...extraction.symptoms.flatMap((s) => s.triggers), ...memory.activeSymptomTriggers].map((s) => s.toLowerCase()));
    const full = [answered, posList.join(' '), triggers.join(' ')].join(' ').toLowerCase();
    const c: InterviewGap[] = [];
    const anyIn = (...w: string[]) => w.some((word) => {
      if ([...word].every((ch) => ch.charCodeAt(0) < 128)) {
        let r = wordCache.get(word);
        if (!r) { r = new RegExp('(?<![a-z])' + word.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&') + (word.length <= 3 ? '(?![a-z])' : ''), 'u'); wordCache.set(word, r); }
        return r.test(full);
      }
      return full.includes(word);
    });
    const hasNoMeds = memory.knownMedications.length === 0 && extraction.medications.length === 0;

    const isDizz = anyIn('dizz', 'vertigo', 'spinning', 'room spin', 'head heaviness', 'faint', 'lightheaded', 'light headed',
      'light-headed', 'মাথা ঘোর', 'चक्कर');
    const isWeak = pos.has('weakness') || anyIn('weakness');
    const isPositional = anyIn('turn head', 'turning my head', 'turning head', 'rolling over', 'pillow', 'পাশ ফিরলে', 'মাথা ঘোর');
    const isOrtho = anyIn('stand up', 'standing', 'when i stand', 'might faint', 'feel faint', 'দাঁড়ালে', 'অজ্ঞান');
    if (isDizz || isWeak) {
      const cardiacFit = (isDizz && !isPositional) ||
        anyIn('faint', 'blackout', 'black out', 'exert', 'stairs', 'walking', 'palpitation', 'heart racing', 'অজ্ঞান', 'बेहोश');
      if (cardiacFit && !neg.has('chest pain') && !neg.has('shortness of breath') && !anyIn('chest', 'breath', 'palpitation'))
        c.push(gap('rf_chest_breath', 'associated', 1, 'Screen for chest pain, palpitations, or breathing trouble alongside dizziness/weakness',
          'Are you feeling any chest pain, fast heartbeat, or shortness of breath along with this?',
          'এর সাথে কি বুকে ব্যথা, বুক ধড়ফড় বা শ্বাসকষ্ট হচ্ছে?',
          'क्या इसके साथ सीने में दर्द, दिल तेज़ धड़कने या सांस फूलने की दिक्कत हो रही है?'));
      if (isPositional) {
        if (!has('ear|ringing|hearing|tinnitus|কান|শুনতে', answered))
          c.push(gap('bppv_ear_hearing', 'associated', 2, 'Turning-head vertigo calls for inner-ear symptom differentiation',
            'do you notice any ear pain, fullness, ringing, or muffled hearing in either ear?',
            'আপনার কি কানে ব্যথা, ভোঁ-ভোঁ শব্দ বা কম শোনার মতো সমস্যা হচ্ছে?',
            'क्या आपको किसी कान में दर्द, सीटियाँ बजने या कम सुनाई देने जैसा लग रहा है?',
            'Since spinning starts when you turn your head, ', 'মাথা ঘোরালে যেহেতু ঘুরছে মনে হয়, '));
        if (!has('second|minute|stop|still|সেকেন্ড|মিনিট', answered))
          c.push(gap('bppv_spin_duration', 'duration', 2, 'Assess brief (<1 min) positional episodes vs sustained vertigo',
            'When it starts spinning as you turn your head, does the spinning settle within a minute if you keep your head still?',
            'মাথা স্থির রাখলে কি কয়েক সেকেন্ড থেকে এক মিনিটের মধ্যে এই ঘোরা কমে যায়?',
            'सिर को एक जगह स्थिर रखने पर क्या यह चक्कर कुछ सेकंड या एक मिनट में रुक जाता है?'));
        if (!has('nausea|vomit|বমি', answered))
          c.push(gap('bppv_nausea', 'associated', 3, 'Check nausea/vomiting impact with positional vertigo',
            'Do you feel nauseous or feel like vomiting when the spinning happens?',
            'মাথা ঘোরার সময় কি বমি ভাব বা বমি হচ্ছে?',
            'चक्कर आने पर क्या जी मिचलाने या उल्टी जैसा लगता है?'));
      } else if (isOrtho || isWeak) {
        if ((isOrtho || isDizz) && !neg.has('fainting') && !has('faint|blackout|অজ্ঞান|চোখের সামনে অন্ধকার', answered))
          c.push(gap('rf_fainting', 'associated', 1, 'Postural symptoms warrant checking presyncope, vision darkening, or fainting',
            'does your vision go dark or have you felt like you might faint?',
            'দাঁড়ালে কি চোখের সামনে অন্ধকার হয়ে আসে বা মনে হয় অজ্ঞান হয়ে যাবেন?',
            'खड़े होने पर क्या आँखों के सामने अंधेरा छा जाता है या बेहोशी जैसा लगता है?',
            'You mentioned feeling unsteady when standing up — ', 'দাঁড়ালে যেহেতু অসুবিধা হচ্ছে — '));
        if ((isOrtho || isDizz) && hasNoMeds && !has('no medic|কোনো ওষুধ না', answered))
          c.push(gap('ortho_bp_sugar_meds', 'meds', 2, 'BP or diabetes tablets can trigger postural dizziness; ask gently',
            'Are you taking any blood pressure, sugar, or other regular medicines right now?',
            'আপনি কি রক্তচাপ, ডায়াবেটিস বা অন্য কোনো নিয়মিত ওষুধ খাচ্ছেন?',
            'क्या आप अभी ब्लड प्रेशर, शुगर या कोई नियमित दवा ले रहे हैं?'));
        if (!extraction.hydration && !has('water|drink|eat|জল|পানি|খাচ্ছি', answered))
          c.push(gap('ortho_hydration', 'lifestyle', 3, 'Assess hydration, missed meals, or heavy sweating',
            'Have you been able to drink enough water and eat regularly over the last few days?',
            'গত কয়েক দিনে আপনি কি ঠিকমতো জল এবং খাবার খেতে পারছেন?',
            'पिछले कुछ दिनों में क्या आप ठीक से खाना खा रहे हैं और पर्याप्त पानी पी पा रहे हैं?'));
        if (!has('blood|black stool|period|bleed|রক্ত|মাসিক', answered))
          c.push(gap('ortho_bloodloss_anaemia', 'associated', 3, 'Explore insidious blood loss / anaemia cues in persistent weakness + dizziness',
            'Have you noticed unusual pale skin, black stools, or any blood loss recently?',
            'ইদানীং কি শরীর খুব ফ্যাকাসে লাগছে বা শরীর থেকে কোনো রক্তক্ষরণ হচ্ছে?',
            'क्या हाल में त्वचा का पीलापन, काला मल या कहीं से खून आने की दिक्कत हुई है?'));
      }
    }
    if (pos.has('fever')) {
      if (alreadyAsked.has('rf_headache_neuro')) {
        if (!has('rash|bleed|gum|spots|লাল দাগ|রক্ত', answered))
          c.push(gap('rf_fever_dengue_signs', 'associated', 1, 'Check warning signs for severe dengue',
            'With the fever, any skin rash, red spots, or bleeding from the gums or nose?',
            'জ্বরের সাথে কি শরীরে লাল দাগ, র‍্যাশ, বা মাড়ি বা নাক থেকে রক্ত পড়ছে?',
            'बुखार के साथ क्या शरीर पर लाल दाने या धब्बे हैं, या मसूड़ों या नाक से खून आ रहा है?'));
      } else if (!has('stiff neck|rash|bleed|gum|spots|লাল দাগ|ঘাড়', answered))
        c.push(gap('rf_fever_meningitis_dengue', 'associated', 1, 'Check warning signs for severe dengue or meningitis',
          'With the fever, do you have any severe headache, stiff neck, skin rash, or bleeding gums?',
          'জ্বরের সাথে কি খুব মাথাব্যথা, ঘাড় শক্ত লাগা, শরীরে লাল দাগ বা মাড়ি থেকে রক্তপাত হচ্ছে?',
          'बुखार के साथ क्या तेज़ सिरदर्द, गर्दन में अकड़न, शरीर पर लाल दाने या मसूड़ों से खून आ रहा है?'));
      if (!has('thermometer|10\\d|9\\d|\\d{2}\\.\\d|মেপেছি', answered))
        c.push(gap('fever_measured_temp', 'investigations', 2, 'Clarify whether temperature was measured with a thermometer',
          'Have you measured your temperature with a thermometer, and if so what reading did it show?',
          'আপনি কি থার্মোমিটার দিয়ে জ্বর মেপে দেখেছেন, কত উঠেছিল?',
          'क्या आपने थर्मामीटर से बुखार नापा है, और तापमान कितना था?'));
    }
    const isResp = ['cough', 'shortness of breath', 'sore throat'].some((s) => pos.has(s)) ||
      anyIn('cough', 'phlegm', 'wheez', 'sputum', 'kashi', 'khansi', 'কাশি', 'खांसी');
    if (isResp) {
      if (!has('blood|sputum|phlegm|dry|wet|mucus|কফ|রক্ত|बलगम', answered))
        c.push(gap('resp_sputum_blood', 'character', 1, 'Differentiate dry vs productive cough and screen for blood-streaked sputum',
          'Is the cough dry or bringing up phlegm, and have you seen any blood in your sputum?',
          'কাশি কি শুকনো নাকি কফ উঠছে, এবং কফের সাথে কি কখনো রক্ত দেখা গেছে?',
          'क्या खांसी सूखी है या बलगम आ रहा है, और क्या बलगम में कभी खून दिखा है?'));
      if (!has('wheez|whistl|night|dust|allergy|শ্বাস|হাঁপানি|सीटी', answered))
        c.push(gap('resp_wheeze_triggers', 'aggravating', 2, 'Screen for asthma/bronchitis patterns (wheezing, night waking, dust trigger)',
          'Do you hear any whistling or wheezing when breathing, or does it worsen at night or with dust?',
          'শ্বাস নেওয়ার সময় কি শোঁ শোঁ শব্দ হয়, বা রাতে বা ধুলোয় কাশি বাড়ে?',
          'क्या सांस लेते समय सीटी जैसी आवाज़ आती है, या रात में या धूल से खांसी बढ़ती है?'));
    }
    const isHeadache = ['headache', 'head heaviness'].some((s) => pos.has(s)) ||
      anyIn('headache', 'migraine', 'sir dard', 'matha betha', 'মাথাব্যথা', 'সর্দি', 'सिरदर्द');
    if (isHeadache) {
      if (pos.has('fever')) {
        if (!has('sudden|thunderclap|blur|double vision|হঠাৎ|ঝাপসা|अचानक|धुंधला', answered))
          c.push(gap('rf_headache_neuro', 'associated', 1, 'Screen for headache red flags the fever screen leaves out (sudden severe onset, vision changes)',
            'Did this headache start suddenly and very severely, or come with blurred or double vision?',
            'এই মাথাব্যথা কি হঠাৎ খুব তীব্রভাবে শুরু হয়েছে, বা চোখে ঝাপসা বা দুটো করে দেখছেন?',
            'क्या यह सिरदर्द अचानक बहुत तेज़ शुरू हुआ, या साथ में धुंधला या दो-दो दिखाई दे रहा है?'));
      } else if (!has('stiff neck|fever|blur|double vision|light|vomit|ঘাড়|আলো|চোখ|रोशनी', answered))
        c.push(gap('rf_headache_neuro', 'associated', 1, 'Screen for red flags in headache (sudden severe onset, neck stiffness, vision changes, fever)',
          'Did this headache come on suddenly like a thunderclap, or with fever, neck stiffness, or blurred vision?',
          'এই মাথাব্যথা কি হঠাৎ খুব তীব্রভাবে শুরু হয়েছে, বা সাথে জ্বর, ঘাড় শক্ত লাগা বা চোখে ঝাপসা দেখা আছে?',
          'क्या यह सिरदर्द अचानक बहुत तेज़ शुरू हुआ, या इसके साथ बुखार, गर्दन में अकड़न या धुंधला दिखना है?'));
      if (!has('one side|temple|throb|band|forehead|একপাশ|एक तरफ', answered))
        c.push(gap('headache_location_character', 'location', 2, 'Differentiate unilateral throbbing migraine vs bilateral tension/sinus headache',
          'Is the pain on one side of the head and throbbing, or like pressure across your forehead or both sides?',
          'ব্যথা কি মাথার একপাশে দপদপ করছে, নাকি কপাল জুড়ে বা দুই পাশে চাপ ধরার মতো লাগছে?',
          'क्या दर्द सिर के एक तरफ़ धड़कता हुआ है, या पूरे माथे और दोनों तरफ़ दबाव जैसा लगता है?'));
    }
    const isCardiac = ['chest pain', 'palpitations', 'palpitation'].some((s) => pos.has(s)) ||
      anyIn('chest discomfort', 'chest tightness', 'chest pressure', 'palpitation', 'heart racing', 'swollen ankles',
        'leg swelling', 'বুক ধড়ফড়', 'বুকে ব্যথা', 'सीने में दर्द', 'धड़कन');
    if (isCardiac) {
      if (!has('walk|stairs|exert|exercise|rest|lying|sitting|হাঁট|সিঁড়ি|বিশ্রাম|चलने|सीढ़ी|आराम', answered))
        c.push(gap('cardiac_exertion_vs_rest', 'aggravating', 1, 'Exertional vs rest symptoms separate stable heart-related causes from urgent ones and from non-cardiac causes',
          'Does this come on when you walk, climb stairs or exert yourself, or does it also happen while you are resting?',
          'এটা কি হাঁটলে, সিঁড়ি ভাঙলে বা পরিশ্রম করলে হয়, নাকি বিশ্রামের সময়ও হয়?',
          'क्या यह चलने, सीढ़ियाँ चढ़ने या मेहनत करने पर होता है, या आराम करते समय भी होता है?'));
      if (memory.knownConditions.length === 0 && !has('diabet|sugar|bp|pressure|hypertens|heart|stent|cholesterol|no (?:diabetes|bp)|ডায়াবেটিস|প্রেসার|हृदय|शुगर', answered))
        c.push(gap('cardiac_risk_history', 'pmh', 2, 'Diabetes, high BP, smoking and previous heart disease change cardiac risk and the right specialist',
          'Do you have diabetes, high blood pressure, high cholesterol, or any previous heart problem?',
          'আপনার কি ডায়াবেটিস, উচ্চ রক্তচাপ, কোলেস্টেরল বা আগে কোনো হার্টের সমস্যা আছে?',
          'क्या आपको शुगर, हाई बीपी, कोलेस्ट्रॉल या पहले कभी दिल की कोई समस्या रही है?'));
    }
    if (anyIn('numb', 'tingl', 'weakness in', 'weak arm', 'weak leg', 'tremor', 'seizure', 'fits', 'convuls', 'ঝিঁঝিঁ', 'অবশ', 'झुनझुनी', 'सुन्न', 'दौरा')) {
      if (!has('one side|both side|left|right|both hands|both feet|একপাশ|দুই পাশ|বাঁ|ডান|एक तरफ|दोनों', answered))
        c.push(gap('neuro_side', 'location', 1, 'One-sided symptoms raise concern for stroke/TIA; symmetrical hand-foot symptoms suggest a nerve (neuropathy) cause',
          'Is this affecting one side of your body, or both sides equally — for example both feet or both hands?',
          'এটা কি শরীরের এক পাশে হচ্ছে, নাকি দুই পাশেই সমানভাবে — যেমন দুই পায়ে বা দুই হাতে?',
          'क्या यह शरीर के एक तरफ़ हो रहा है, या दोनों तरफ़ बराबर — जैसे दोनों पैरों या दोनों हाथों में?'));
      if (!has('sudden|suddenly|gradual|slowly|হঠাৎ|ধীরে|अचानक|धीरे', answered))
        c.push(gap('neuro_onset', 'onset', 1, 'Sudden onset of neurological symptoms needs emergency care; gradual onset is evaluated by a Neurologist',
          'When did it first begin, and did it start suddenly within minutes or come on slowly over days or weeks?',
          'এটা প্রথম কবে শুরু হয়েছিল, আর কয়েক মিনিটের মধ্যে হঠাৎ শুরু হয়েছিল নাকি দিন বা সপ্তাহ ধরে ধীরে ধীরে?',
          'यह पहली बार कब शुरू हुआ, और क्या यह कुछ मिनटों में अचानक हुआ या दिनों-हफ़्तों में धीरे-धीरे?'));
    }
    const isDysphagia = pos.has('difficulty swallowing');
    if (isDysphagia) {
      if (!has('weight|blood|worse|ওজন|রক্ত|वज़न|वजन|खून', answered))
        c.push(gap('rf_dysphagia_alarm', 'associated', 1, 'Trouble swallowing with weight loss, bleeding or steady worsening needs a prompt specialist check',
          'Along with the trouble swallowing, have you lost weight without trying, vomited blood, or is it getting steadily worse?',
          'গিলতে কষ্টের সাথে কি না চাইতেই ওজন কমে যাচ্ছে, বমির সাথে রক্ত এসেছে, বা দিন দিন বাড়ছে?',
          'निगलने में दिक्कत के साथ क्या बिना कोशिश के वज़न घट रहा है, उल्टी में खून आया है, या यह दिन-ब-दिन बढ़ रही है?'));
      if (!has('solid|liquid|both|water|শক্ত|তরল|দুটোই|ठोस|पानी|दोनों', answered))
        c.push(gap('dysphagia_solids_liquids', 'character', 2, 'Solids-only vs solids-and-liquids, and throat vs chest, separate a narrowing from a muscle or nerve cause',
          'Is it harder to swallow solid food, liquids, or both, and do you feel it sticking in your throat or lower down in your chest?',
          'শক্ত খাবার, তরল, নাকি দুটোই গিলতে কষ্ট হয়, আর খাবারটা কি গলায় আটকায় নাকি বুকের নিচের দিকে?',
          'ठोस खाना, पानी जैसी चीज़ें या दोनों निगलने में दिक्कत होती है, और खाना गले में अटकता है या सीने में नीचे की तरफ़?'));
      if (!has('hurt|pain|cough|chok|ব্যথা|কাশি|বিষম|दर्द|खांसी', answered))
        c.push(gap('dysphagia_pain_choke', 'associated', 3, 'Pain on swallowing suggests infection or inflammation; coughing or choking while eating suggests food going the wrong way',
          'Does it hurt when you swallow, or do you cough or choke while eating or drinking?',
          'গেলার সময় কি ব্যথা হয়, বা খাওয়া বা জল খাওয়ার সময় কাশি বা বিষম লাগে?',
          'क्या निगलते समय दर्द होता है, या खाते-पीते समय खांसी आती है या गला अटकता है?'));
    }
    const giSyms = new Set(['abdominal pain', 'nausea', 'vomiting', 'diarrhea', 'acidity', 'constipation'].filter((s) => pos.has(s)));
    const giCue = anyIn('stomach', 'belly', 'abdom', 'acidity', 'heartburn', 'bloat', 'stool', 'pet', 'পেট', 'অম্বল', 'पेट');
    const isGi = giSyms.size > 0 || (giCue && !isDysphagia);
    const bellyPain = giSyms.has('abdominal pain') || giSyms.has('acidity') || (giSyms.size === 0 && isGi);
    if (isGi) {
      if (!has('blood|black stool|keep water|unable to drink|রক্ত|কালো পায়খানা|खून', answered))
        c.push(gap('rf_gi_dehydration_bleed', 'associated', 1, 'Screen for GI bleeding or severe dehydration (unable to keep fluids down)',
          'Have you seen any blood in vomit or black stools, or are you unable to keep water down?',
          'বমি বা পায়খানার সাথে কি রক্ত বা কালো পায়খানা হয়েছে, বা জল খেলেও কি উঠে যাচ্ছে?',
          'क्या उल्टी में खून या काला मल आया है, या पानी पीने पर भी उल्टी हो रही है?'));
      if (bellyPain && !has('upper|lower|right|left|after eat|empty stomach|meal|খাওয়ার পর|খালি পেটে|खाने के', answered))
        c.push(gap('gi_location_meals', 'aggravating', 2, 'Narrow GI etiology by abdominal location and relationship to meals',
          'Where exactly is the discomfort (upper or lower belly), and does eating make it better or worse?',
          'পেটের ঠিক কোন অংশে ব্যথা বা অস্বস্তি হচ্ছে, এবং খাওয়ার পর কি এটি বাড়ে না কমে?',
          'पेट के किस हिस्से में दर्द या तकलीफ़ है (ऊपर या नीचे), और खाना खाने से यह बढ़ती है या कम होती है?'));
      const vom = giSyms.has('vomiting'); const loose = giSyms.has('diarrhea');
      if ((vom || loose) && !has('times|once|twice|\\bbar\\b|বার|बार', answered)) {
        const t = vom && loose ? [
          'How many times have you vomited or had loose motions since this started, and are you passing urine as usual?',
          'শুরু হওয়ার পর থেকে কতবার বমি বা পাতলা পায়খানা হয়েছে, আর প্রস্রাব কি স্বাভাবিকভাবে হচ্ছে?',
          'शुरू होने के बाद से कितनी बार उल्टी या दस्त हुए हैं, और क्या पेशाब ठीक से हो रहा है?']
          : vom ? [
            'How many times have you vomited since this started, and are you passing urine as usual?',
            'শুরু হওয়ার পর থেকে কতবার বমি হয়েছে, আর প্রস্রাব কি স্বাভাবিকভাবে হচ্ছে?',
            'शुरू होने के बाद से कितनी बार उल्टी हुई है, और क्या पेशाब ठीक से हो रहा है?']
            : [
              'How many loose motions have there been since this started, and are you passing urine as usual?',
              'শুরু হওয়ার পর থেকে কতবার পাতলা পায়খানা হয়েছে, আর প্রস্রাব কি স্বাভাবিকভাবে হচ্ছে?',
              'शुरू होने के बाद से कितनी बार दस्त हुए हैं, और क्या पेशाब ठीक से हो रहा है?'];
        c.push(gap('gi_frequency_fluids', 'frequency', 2, 'How often, and whether urine is passed as usual, shows how much fluid is being lost', t[0], t[1], t[2]));
      }
      if (giSyms.size === 1 && giSyms.has('nausea') && !bellyPain && !has('come and go|all the time|after eat|meal|আসে|সবসময়|খাওয়ার পর|हर समय|खाने के', answered))
        c.push(gap('gi_nausea_pattern', 'frequency', 2, 'Constant vs on-and-off nausea, and its link to meals, narrows the cause',
          'Does the nausea come and go or stay all the time, and is it worse after eating?',
          'বমি বমি ভাব কি আসে-যায় নাকি সবসময় থাকে, আর খাওয়ার পর কি বাড়ে?',
          'जी मिचलाना आता-जाता है या हर समय रहता है, और क्या खाने के बाद बढ़ता है?'));
    }
    if (pos.has('rash') || anyIn('rash', 'itch', 'hives', 'চুলকানি', 'ফুসকুড়ি', 'खुजली')) {
      if (!has('new medicine|soap|food|spread|fever|বিস্তার|নতুন ওষুধ|दवा', answered))
        c.push(gap('skin_trigger_spread', 'aggravating', 2, 'Clarify rash triggers (new medicine/product/food) and spread or fever',
          'Did the rash start after any new medicine, food, or soap, and is it spreading quickly or with fever?',
          'এই র‍্যাশ বা চুলকানি কি কোনো নতুন ওষুধ, খাবার বা সাবানের পর শুরু হয়েছে, এবং সাথে জ্বর আছে কি?',
          'क्या ये चकत्ते किसी नई दवा, खाने या साबुन के बाद शुरू हुए, और क्या साथ में बुखार भी है?'));
    }
    if (pos.has('body ache') || anyIn('back pain', 'neck pain', 'knee pain', 'joint pain', 'কোমর', 'হাঁটু', 'कमर')) {
      if (!has('fall|injury|lift|numb|tingl|leg|swell|পড়ে|ঝিঁঝিঁ|ফোলা|सुन्न', answered))
        c.push(gap('msk_trauma_radiation', 'aggravating', 2, 'Check injury/trauma history, swelling, or nerve radiation (numbness/tingling)',
          'Did this start after a fall or heavy lifting, and do you feel any swelling, numbness, or tingling going down an arm or leg?',
          'এটি কি পড়ে গিয়ে বা ভারী কিছু তোলার পর শুরু হয়েছে, এবং ফোলা বা হাত-পায়ে ঝিঁঝিঁ বা অবশ ভাব আছে কি?',
          'क्या यह चोट लगने या भारी सामान उठाने के बाद शुरू हुआ, और क्या सूजन या हाथ-पैर में झुनझुनी या सुन्नपन है?'));
    }

    if (openingTopic === 'sweep' && !posList.some((p) => p !== 'malaise')) {
      if (!has('fever|temperature|hot|shiver|chill|জ্বর|গা গরম|कंपकंपी|बुखार', answered))
        c.push(gap('sweep_fever', 'associated', 1, 'No symptom named yet: check for fever first',
          'Have you had a fever, or felt hot or shivery?',
          'আপনার কি জ্বর হয়েছে, বা গা গরম লাগছে বা কাঁপুনি হচ্ছে?',
          'क्या आपको बुखार हुआ है, या शरीर गरम लग रहा है या कंपकंपी हो रही है?'));
      if (!has('pain|ache|hurt|ব্যথা|दर्द', answered))
        c.push(gap('sweep_pain', 'location', 1, 'No symptom named yet: check for pain anywhere',
          'Do you have any pain or discomfort anywhere — for example your head, stomach, back or joints?',
          'কোথাও কি ব্যথা বা অস্বস্তি আছে — যেমন মাথা, পেট, কোমর বা গাঁটে?',
          'क्या कहीं दर्द या बेचैनी है — जैसे सिर, पेट, कमर या जोड़ों में?'));
      c.push(gap('sweep_appetite_sleep', 'associated', 2, 'No symptom named yet: appetite, sleep and energy',
        'How have your appetite, sleep and energy been over the last few days?',
        'গত কয়েক দিনে আপনার খিদে, ঘুম আর শক্তি কেমন আছে?',
        'पिछले कुछ दिनों में आपकी भूख, नींद और ताक़त कैसी रही है?'));
      c.push(gap('sweep_mood', 'associated', 3, 'No symptom named yet: stress or low mood can feel like being unwell',
        'Have you been feeling stressed, worried or low recently?',
        'ইদানীং কি আপনি চাপ, দুশ্চিন্তা বা মন খারাপ অনুভব করছেন?',
        'क्या हाल में आप तनाव, चिंता या उदासी महसूस कर रहे हैं?'));
    }
    if (openingTopic === 'sleep_mood')
      c.push(gap('sleep_mood_detail', 'character', 1, 'Sleep or mood: which it is shapes the rest of the questions',
        'Is it mostly trouble sleeping, feeling low, or feeling worried or stressed — and how is it affecting your day?',
        'সমস্যাটা মূলত ঘুম না হওয়া, মন খারাপ, নাকি দুশ্চিন্তা বা চাপ — আর এতে দিনের কাজে কতটা প্রভাব পড়ছে?',
        'दिक्कत ज़्यादातर नींद न आने की है, उदासी की, या चिंता और तनाव की — और इससे आपके दिन पर कितना असर पड़ रहा है?'));

    const hasSignal = posList.length > 0 || memory.hasDiscrepancies || isSymptomTurn;
    const lblEn = InterviewEngine.complaintLabel(posList, 'en');
    const lblBn = InterviewEngine.complaintLabel(posList, 'bn');
    const lblHi = InterviewEngine.complaintLabel(posList, 'hi');
    const hasDur = extraction.symptoms.some((s) => s.temporal.durationText != null || !s.temporal.isTemporalUncertain) || memory.activeSymptomsHaveDuration;
    if (hasSignal && !hasDur)
      c.push(gap('onset_duration', 'duration', 2, 'Onset / duration of current complaint is not yet clear',
        lblEn != null ? `Roughly when did the ${lblEn} first start, and was it sudden or gradual?`
          : 'Roughly when did this problem first start, and was it sudden or gradual?',
        lblBn != null ? `${lblBn} মোটামুটি কবে থেকে শুরু হয়েছে — হঠাৎ শুরু হয়েছে নাকি ধীরে ধীরে?`
          : 'এই সমস্যাটি মোটামুটি কবে থেকে শুরু হয়েছে — হঠাৎ শুরু হয়েছে নাকি ধীরে ধীরে?',
        lblHi != null ? `${lblHi} की शिकायत लगभग कब से है, और यह अचानक शुरू हुई या धीरे-धीरे?`
          : 'यह समस्या लगभग कब से शुरू हुई, और अचानक हुई या धीरे-धीरे?'));
    const hasSev = extraction.symptoms.some((s) => s.severity !== 'unknown' || !!s.functionalImpact) || memory.activeSymptomsHaveSeverity;
    if (hasSignal && !hasSev)
      c.push(gap('severity_impact', 'severity', 3, 'Assess symptom severity & functional impairment',
        lblEn != null ? `How much ${lblEn.includes(' and ') ? 'are' : 'is'} the ${lblEn} getting in the way of daily work, eating or sleep right now?`
          : 'How much does this bother your normal daily work or walking right now?',
        lblBn != null ? `${lblBn} এখন রোজকার কাজকর্ম, খাওয়া বা ঘুমে কতটা অসুবিধা করছে?`
          : 'এটি এখন আপনার রোজকার কাজকর্ম বা হাঁটাচলায় কতটা অসুবিধা করছে?',
        lblHi != null ? `अभी ${lblHi} की शिकायत से रोज़मर्रा के काम, खाने या नींद में कितनी रुकावट आ रही है?`
          : 'अभी यह तकलीफ़ आपके रोज़मर्रा के काम या चलने-फिरने में कितनी रुकावट डाल रही है?'));
    if (memory.hasUnidentifiedMeds || extraction.medications.some((m) => m.unidentified))
      c.push(gap('clarify_unidentified_med', 'meds', 2, 'Patient mentioned an unidentified medicine',
        "For the tablet whose name wasn't clear, could you upload a photo of the strip or tell me what colour/label is printed on it? Never guess — a pharmacist or health worker can check it too.",
        'যে ওষুধটির নাম বোঝা যায়নি, তার পাতার ছবি দিতে পারেন বা কোনো ওষুধের দোকানে দেখিয়ে নামটা জেনে নিতে পারেন?',
        'जिस दवा का नाम साफ़ नहीं था, क्या आप उसके पत्ते की फोटो भेज सकते हैं या फार्मासिस्ट से नाम देखवा सकते हैं?'));
    if (memory.hasDiscrepancies)
      c.push(gap('clarify_discrepancy', 'onset', 2, 'Reconcile timeline contradiction without overwriting earlier record',
        'Earlier you gave a slightly different timeline for how long this has been going on — which timeline matches best?',
        'আগে সময় নিয়ে একটু আলাদা কথা বলেছিলেন — এই সমস্যাটি ঠিক কত দিন ধরে হচ্ছে?',
        'पहले आपने इसके शुरू होने का थोड़ा अलग समय बताया था — यह तकलीफ़ असल में कब से है?'));
    if (hasSignal && memory.knownConditions.length === 0 && !has('diabetes|sugar|bp|hypertension|asthma|thyroid|no chronic|ডায়াবেটিস|প্রেসার', answered))
      c.push(gap('pmh_chronic_conditions', 'pmh', 4, 'Ask about long-term conditions (diabetes, high BP, thyroid, anaemia)',
        'Do you have any ongoing health conditions like high blood pressure, sugar (diabetes), or thyroid problems?',
        'আপনার কি আগে থেকেই উচ্চ রক্তচাপ, ডায়াবেটিস বা থাইরয়েডের মতো কোনো সমস্যা আছে?',
        'क्या आपको पहले से ब्लड प्रेशर, शुगर या थायरॉइड जैसी कोई बीमारी है?'));
    if (hasSignal && !has('worked? before|happened before|past episode|আগে কখনো|আগে হয়েছিল', answered))
      c.push(gap('previous_episodes', 'prev_episodes', 4, 'Check whether patient experienced similar episodes previously',
        lblEn != null ? `Have you had ${lblEn} like this before, or is this the first time?`
          : 'Have you ever had a similar spell like this in the past, or is this the first time?',
        lblBn != null ? `আপনার কি আগে কখনো এমন ${lblBn} হয়েছে, নাকি এই প্রথমবার হলো?`
          : 'আপনার কি আগে কখনো এমন হয়েছে, নাকি এই প্রথমবার হলো?',
        lblHi != null ? `क्या पहले भी कभी ${lblHi} की ऐसी शिकायत हुई है, या यह पहली बार है?`
          : 'क्या आपको पहले भी कभी ऐसी दिक्कत हुई है, या यह पहली बार है?'));

    let subj = SubjectContext.detect(userText);
    if (!subj.isThirdParty) subj = SubjectContext.detect(answered);
    const whoAge = subj.isThirdParty ? subj.age : memory.ageYears;
    const whoFemale = subj.isThirdParty ? subj.gender === 'female' : ['f', 'female', 'woman'].includes(memory.sex?.trim().toLowerCase() ?? '');
    if (subj.isThirdParty) {
      const rel = subj.relation ?? 'family member';
      if (subj.age == null && !alreadyAsked.has('subject_gap_age'))
        c.unshift(gap('subject_gap_age', 'subject_gap', 1, `Age of ${rel} is essential for safe triage, dosing, and risk assessment`,
          `To give accurate guidance for your ${rel}, how old are they?`,
          `আপনার ${rel}-এর জন্য সঠিক পরামর্শ দিতে, ওনার বয়স কত জানতে পারি?`,
          `आपके ${rel} के लिए सही सलाह देने के लिए, उनकी उम्र कितनी है?`));
      if (subj.gender == null && !alreadyAsked.has('subject_gap_gender'))
        c.splice(c.length > 0 && c[0].key === 'subject_gap_age' ? 1 : 0, 0,
          gap('subject_gap_gender', 'subject_gap', 2, `Gender of ${rel} helps narrow relevant conditions`,
            `Could you share your ${rel}'s gender?`,
            `আপনার ${rel}-এর লিঙ্গ (পুরুষ/মহিলা) জানাবেন?`,
            `क्या आप अपने ${rel} का जेंडर (पुरुष/महिला) बता सकते हैं?`));
      if (!alreadyAsked.has('subject_gap_context') &&
        !has('\\b(?:diabetes|bp|hypertension|asthma|thyroid|heart|kidney|medicine|medication|allergy|no condition|none|nothing)\\b', answered))
        c.push(gap('subject_gap_context', 'subject_gap', 2, `Existing conditions or regular medicines of ${rel} shape safe recommendations`,
          `Does your ${rel} have any existing health conditions (like diabetes, BP, asthma) or take regular medicines?`,
          `আপনার ${rel}-এর কি আগে থেকে কোনো অসুখ (যেমন ডায়াবেটিস, প্রেসার, হাঁপানি) আছে বা নিয়মিত কোনো ওষুধ খান?`,
          `क्या आपके ${rel} को पहले से कोई बीमारी (जैसे शुगर, बीपी, अस्थमा) है या कोई नियमित दवा चलती है?`));
    } else {
      if (!memory.profileAge && !alreadyAsked.has('profile_gap_age'))
        c.push(gap('profile_gap_age', 'profile_gap', 2, 'Age helps tailor risk assessment, specialist routing, and safe guidance',
          'To tailor this better for you, may I ask your age?',
          'আপনার জন্য আরও সঠিক পরামর্শ দিতে, আপনার বয়স কত জানতে পারি?',
          'आपके लिए सही सलाह देने के लिए, क्या मैं आपकी उम्र जान सकता हूँ?'));
      if (!memory.profileSex && !alreadyAsked.has('profile_gap_gender'))
        c.push(gap('profile_gap_gender', 'profile_gap', 2, 'Gender helps personalize clinical risk and screening guidance',
          'To personalize your health profile, what is your gender?',
          'আপনার প্রোফাইল অনুযায়ী সঠিক পরামর্শ দিতে, আপনার লিঙ্গ (পুরুষ/মহিলা) জানাবেন?',
          'आपकी प्रोफ़ाइल के अनुसार सही सलाह देने के लिए, आपका जेंडर (पुरुष/महिला) क्या है?'));
      if (!memory.profileName && !alreadyAsked.has('profile_gap_name') && alreadyAsked.size >= 2)
        c.push(gap('profile_gap_name', 'profile_gap', 4, 'Full name helps keep the consultation record and doctor summary accurate',
          'So I can prepare a clear summary for your doctor, may I know your full name?',
          'আপনার ডাক্তারের জন্য একটি পরিষ্কার সারাংশ তৈরি করতে, আপনার পুরো নাম জানতে পারি?',
          'आपके डॉक्टर के लिए एक साफ़ सारांश बनाने के लिए, क्या मैं आपका पूरा नाम जान सकता हूँ?'));
      if (hasSignal && hasNoMeds && !c.some((g) => g.key === 'ortho_bp_sugar_meds') &&
        !alreadyAsked.has('intake_current_meds') && !has('no medic|not taking|কোনো ওষুধ|कोई दवा नहीं|tablet|medicine|দবা|दवा', answered))
        c.push(gap('intake_current_meds', 'meds', 3, 'Current medicines affect safe advice, interactions and which tests are needed',
          'Are you currently taking any medicines regularly, including BP, sugar, or painkiller tablets?',
          'আপনি কি এখন নিয়মিত কোনো ওষুধ খান — যেমন প্রেসার, সুগার বা ব্যথার ওষুধ?',
          'क्या आप अभी नियमित रूप से कोई दवा लेते हैं — जैसे बीपी, शुगर या दर्द की गोली?'));
      if (isResp && !memory.profileSmoking && !alreadyAsked.has('profile_gap_smoking') && !(whoAge != null && whoAge < 15))
        c.push(gap('profile_gap_smoking', 'profile_gap', 3, 'Smoking or tobacco history helps evaluate cough and breathing symptoms',
          'Do you currently smoke or use tobacco, or have you in the past?',
          'আপনি কি বর্তমানে ধূমপান বা তামাক ব্যবহার করেন, বা আগে করতেন?',
          'क्या आप अभी धूम्रपान या तंबाकू का सेवन करते हैं, या पहले करते थे?'));
    }

    if (whoFemale && whoAge != null && whoAge >= 12 && whoAge <= 50 &&
      (giSyms.has('abdominal pain') || giSyms.has('vomiting') || giSyms.has('nausea')) &&
      !has('pregnan|period|গর্ভ|মাসিক|गर्भ|पीरियड|माहवारी', answered)) {
      const rel = subj.isThirdParty ? subj.relation ?? '' : '';
      c.push(gap('pregnancy_possible', 'pmh', 2, 'Possible pregnancy changes the likely causes of belly pain or vomiting and which medicines are safe',
        rel ? `Is there any chance your ${rel} could be pregnant, or is their period late?`
          : 'Is there any chance you could be pregnant, or is your period late?',
        rel ? `আপনার ${rel} কি গর্ভবতী হতে পারেন, বা মাসিক কি দেরিতে হয়েছে?`
          : 'আপনি কি গর্ভবতী হতে পারেন, বা মাসিক কি দেরিতে হয়েছে?',
        rel ? `क्या आपके ${rel} के गर्भवती होने की कोई संभावना है, या पीरियड देर से आया है?`
          : 'क्या आपके गर्भवती होने की कोई संभावना है, या पीरियड देर से आया है?'));
    }

    const budgeted = budget != null && budget <= 5 ? c.filter((g) => g.priority < 4) : c;
    const askedTopics = new Set(memory.askedTexts.flatMap((t) => [...QuestionTopics.of(t)]));
    const remaining = budgeted.filter((g) => !alreadyAsked.has(g.key) && !QuestionTopics.covered(g.en, askedTopics))
      .map((g, i) => [g, i] as const).sort((a, b) => a[0].priority - b[0].priority || a[1] - b[1]).map(([g]) => g);
    if (remaining.length === 0) {
      const next = CARE_LOOP.find((it) => !alreadyAsked.has(it[0]));
      return result('SUFFICIENT_INFORMATION', {
        continuationKey: next?.[0] ?? null,
        continuationQuestion: next ? (lang === 'bn' ? next[2] : lang === 'hi' ? next[3] : next[1]) : null,
      });
    }
    const pick = remaining[0];
    const q = gapText(pick, lang);
    return result('ADDITIONAL_INFORMATION_REQUIRED', {
      question: { key: pick.key, dimension: pick.dimension, priority: pick.priority, question: q, reason: pick.reason, answerType: InterviewEngine.answerType(q, pick.dimension) },
      candidatesRemaining: remaining.length - 1,
    });
  },
};
