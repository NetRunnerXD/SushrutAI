// Port of Opening.kt: the start of a consultation before any symptom is named.
export type OpeningStep = 'TOPIC' | 'RETRY' | 'PAIN_WHERE' | 'DESCRIBE' | 'REST';
export const TOPIC_SWEEP = 'sweep';
export const TOPIC_SLEEP_MOOD = 'sleep_mood';
export const TOPIC_DESCRIBED = 'described';

const VAGUE_SRC =
  "\\bnot\\s+(?:been\\s+)?feeling\\s+(?:well|good|great|ok|okay|myself|right|normal)|" +
  "\\b(?:don'?t|do\\s+not)\\s+feel\\s+(?:well|good|right|ok|okay|normal|myself)|" +
  '\\bfeel(?:ing|s)?\\s+(?:unwell|off|sick|bad|awful|terrible|weird|strange|funny|ill|not\\s+right|not\\s+good)|' +
  "\\bunwell\\b|\\bnot\\s+well\\b|\\bisn'?t\\s+(?:feeling\\s+)?well|\\bi'?m\\s+(?:sick|ill)\\b|\\bi\\s+am\\s+(?:sick|ill)\\b|" +
  "\\bsomething(?:'s|\\s+is)?\\s+(?:wrong|off|not\\s+right)\\s+with\\s+(?:me|my\\s+(?:body|health)|him|her|them)|" +
  '\\b(?:my\\s+)?body\\s+(?:feels|is\\s+feeling|is)\\s+(?:strange|weird|off|heavy|not\\s+right)|' +
  '\\bunder\\s+the\\s+weather|\\bhealth\\s+(?:is\\s+)?(?:not\\s+good|bad)|\\bneed\\s+(?:some\\s+)?(?:medical\\s+)?help\\b|' +
  '\\btab(?:i|ee)y(?:a|e)t\\s+(?:th(?:ee|i)k\\s+nahi|kharab|bigad)|\\b(?:accha|achha|theek|thik)\\s+nahi\\s+lag|' +
  '\\bshorir\\s+(?:bhalo\\s+(?:nei|lagche\\s+na)|kharap)|\\bbhalo\\s+lagche\\s+na|' +
  'तबीयत\\s*(?:ठीक\\s*नहीं|ख़?राब|बिगड़)|(?:ठीक|अच्छा)\\s*नहीं\\s*लग\\s*रहा|कुछ\\s*गड़बड़|' +
  'শরীর(?:টা)?\\s*(?:ভালো\\s*(?:নেই|লাগছে\\s*না)|খারাপ)|' +
  'শরীর(?:টা)?\\s*(?:যেন\\s*)?(?:কেমন\\s*)?(?:যেন\\s*)?(?:একটা|একরকম)?\\s*(?:লাগছে|করছে)|শরীর(?:টা)?\\s*ম্যাজম্যাজ|ভালো\\s*লাগছে\\s*না|অসুস্থ\\s*(?:লাগছে|বোধ)';
const VAGUE = new RegExp(VAGUE_SRC, 'i');
const VAGUE_G = new RegExp(VAGUE_SRC, 'gi');
const STILL_VAGUE = new RegExp(
  "\\b(?:not\\s+sure|don'?t\\s+know|no\\s+idea|everything|all\\s+over|just\\s+(?:feel|feeling|unwell|weak|bad|off)|" +
  "in\\s+general|generally|whole\\s+body|can'?t\\s+(?:say|explain|describe))\\b|" +
  'पता\\s*नहीं|मालूम\\s*नहीं|सब\\s*कुछ|पूरे\\s*शरीर|ঠিক\\s*জানি\\s*না|জানি\\s*না|সব\\s*কিছু|পুরো\\s*শরীর', 'i');
const NOTHING = new RegExp(
  "^(?:\\s*(?:no|nope|nah|na|nothing|thanks?|really|not\\s+really|i'?m\\s+(?:fine|ok|okay|good)|" +
  'না|নাহ|কিছু\\s*না|কিছু\\s*নেই|ঠিক\\s*আছি|नहीं|कुछ\\s*नहीं|ठीक\\s*हूँ|ठीक\\s*हूं)[\\s.!,]*)+$', 'i');
const PAIN_CHIP = /^\s*(?:pain|ব্যথা|दर्द)\s*[.!]?\s*$/i;
const OTHER_CHIP = /^\s*(?:something\s+else|অন্য\s*কিছু|कुछ\s*और)\s*[.!]?\s*$/i;
const SLEEP_MOOD = new RegExp(
  "\\bsleep\\s+or\\s+mood\\b|\\b(?:can'?t|cannot|unable\\s+to|trouble|difficulty)\\s+(?:to\\s+)?sleep|\\binsomnia\\b|" +
  '\\bfeel(?:ing)?\\s+(?:low|down|sad|anxious|worried|stressed)|\\blow\\s+mood\\b|\\banxi(?:ety|ous)\\b|\\bstress(?:ed)?\\b|\\bdepress|' +
  'ঘুম\\s*বা\\s*মন|ঘুম\\s*হচ্ছে\\s*না|মন\\s*খারাপ|দুশ্চিন্তা|নींद|नींद\\s*या\\s*मन|नींद\\s*नहीं|उदास|तनाव|चिंता', 'i');
const FILLER = new Set(['since', 'today', 'yesterday', 'morning', 'night', 'evening', 'days', 'week', 'weeks', 'from',
  'really', 'very', 'much', 'little', 'just', 'doctor', 'please', 'help', 'what', 'should', 'think', 'feel',
  'feeling', 'mother', 'father', 'wife', 'husband', 'daughter', 'child', 'baby', 'grandmother', 'grandfather',
  'আমার', 'থেকে', 'मेरी', 'मेरा', 'लगता']);
const pick = (lang: string, en: string, bn: string, hi: string) => (lang === 'bn' ? bn : lang === 'hi' ? hi : en);

export const Opening = {
  isVague(text: string): boolean {
    if (!VAGUE.test(text)) return false;
    const rest = text.replace(VAGUE_G, ' ');
    const content = [...rest.matchAll(/[\p{L}\p{M}']+/gu)].map((m) => m[0].toLowerCase()).filter((w) => w.length >= 4 && !FILLER.has(w)).length;
    return content <= 2;
  },
  isStillVague: (text: string) => STILL_VAGUE.test(text) || VAGUE.test(text),
  isNothing: (text: string) => NOTHING.test(text.trim()),
  isPainChip: (text: string) => PAIN_CHIP.test(text),
  isOtherChip: (text: string) => OTHER_CHIP.test(text),
  isSleepMood: (text: string) => SLEEP_MOOD.test(text),

  reply(step: OpeningStep, lang: string, thirdParty: boolean): [string, string | null] {
    switch (step) {
      case 'TOPIC': return thirdParty
        ? [pick(lang, "I'm sorry to hear they're not well.", 'শুনে খারাপ লাগল যে উনি ভালো নেই।', 'यह सुनकर दुख हुआ कि उनकी तबीयत ठीक नहीं है।'),
          pick(lang, 'What seems to be troubling them most right now?', 'এখন ওনাকে সবচেয়ে বেশি কী কষ্ট দিচ্ছে?', 'अभी उन्हें सबसे ज़्यादा क्या परेशानी हो रही है?')]
        : [pick(lang, "I'm sorry you're not feeling well.", 'শুনে খারাপ লাগল যে আপনি ভালো নেই।', 'यह सुनकर दुख हुआ कि आपकी तबीयत ठीक नहीं है।'),
          pick(lang, "What's troubling you most right now?", 'এখন আপনাকে সবচেয়ে বেশি কী কষ্ট দিচ্ছে?', 'अभी आपको सबसे ज़्यादा क्या परेशानी हो रही है?')];
      case 'RETRY': return [pick(lang, "That's okay.", 'ঠিক আছে।', 'कोई बात नहीं।'),
        pick(lang, 'Is anything bothering you, even something small — like a pain, a fever, or poor sleep?',
          'ছোটখাটো কিছু হলেও কি কোনো অসুবিধা হচ্ছে — যেমন ব্যথা, জ্বর বা ঘুমের সমস্যা?',
          'क्या कोई छोटी-सी भी परेशानी है — जैसे दर्द, बुखार या नींद की दिक्कत?')];
      case 'PAIN_WHERE': return [pick(lang, 'Okay.', 'ঠিক আছে।', 'ठीक है।'), pick(lang, 'Where is the pain?', 'ব্যথাটা কোথায়?', 'दर्द कहाँ है?')];
      case 'DESCRIBE': return [pick(lang, 'Of course.', 'অবশ্যই।', 'ज़रूर।'),
        pick(lang, "Tell me in your own words what's bothering you.", 'নিজের ভাষায় বলুন, কী অসুবিধা হচ্ছে।', 'अपने शब्दों में बताइए कि क्या परेशानी है।')];
      case 'REST': return [pick(lang, "Alright, I'm glad nothing is bothering you right now. If anything comes up, just tell me.",
        'ঠিক আছে, এখন কোনো অসুবিধা নেই শুনে ভালো লাগল। কিছু হলে আমাকে জানাবেন।',
        'ठीक है, अच्छा लगा कि अभी कोई परेशानी नहीं है। कुछ भी हो तो मुझे बताइए।'), null];
    }
  },
  topicChips: (lang: string) => [
    pick(lang, 'Fever', 'জ্বর', 'बुखार'), pick(lang, 'Pain', 'ব্যথা', 'दर्द'), pick(lang, 'Cough or cold', 'কাশি বা সর্দি', 'खांसी या ज़ुकाम'),
    pick(lang, 'Stomach pain', 'পেট ব্যথা', 'पेट दर्द'), pick(lang, 'Dizziness', 'মাথা ঘোরা', 'चक्कर'), pick(lang, 'Tiredness', 'ক্লান্তি', 'थकान'),
    pick(lang, 'Sleep or mood', 'ঘুম বা মন', 'नींद या मन'), pick(lang, 'Something else', 'অন্য কিছু', 'कुछ और'),
  ],
  painChips: (lang: string) => [
    pick(lang, 'Headache', 'মাথা ব্যথা', 'सिरदर्द'), pick(lang, 'Stomach pain', 'পেট ব্যথা', 'पेट दर्द'), pick(lang, 'Back pain', 'কোমর ব্যথা', 'कमर दर्द'),
    pick(lang, 'Joint pain', 'গাঁটে ব্যথা', 'जोड़ों में दर्द'), pick(lang, 'Chest pain', 'বুকে ব্যথা', 'सीने में दर्द'), pick(lang, 'Body pain', 'গা ব্যথা', 'बदन दर्द'),
  ],
  chips: (step: OpeningStep, lang: string) =>
    step === 'TOPIC' || step === 'RETRY' ? Opening.topicChips(lang) : step === 'PAIN_WHERE' ? Opening.painChips(lang) : [],
};
