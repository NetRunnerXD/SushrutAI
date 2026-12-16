// Port of EngineText.kt: engine-written phrases in English, Bengali and Hindi.
const pick = (lang: string, en: string, bn: string, hi: string) => (lang === 'bn' ? bn : lang === 'hi' ? hi : en);
const trimEndChars = (s: string, chars: string) => { let e = s.length; while (e > 0 && chars.includes(s[e - 1])) e--; return s.slice(0, e); };

const SYMPTOMS = new Map<string, string[]>([
  ['dizziness', ['dizziness', 'মাথা ঘোরা', 'चक्कर']],
  ['head heaviness', ['head heaviness', 'মাথা ভার', 'सिर भारी']],
  ['headache', ['headache', 'মাথাব্যথা', 'सिरदर्द']],
  ['loss of appetite', ['loss of appetite', 'খিদে না থাকা', 'भूख न लगना']],
  ['insomnia', ['trouble sleeping', 'ঘুম না হওয়া', 'नींद न आना']],
  ['difficulty urinating', ['difficulty urinating', 'প্রস্রাবে কষ্ট', 'पेशाब में दिक्कत']],
  ['foamy urine', ['foamy urine', 'প্রস্রাবে ফেনা', 'पेशाब में झाग']],
  ['frequent urination', ['frequent urination', 'বারবার প্রস্রাব', 'बार-बार पेशाब']],
  ['blood in urine', ['blood in urine', 'প্রস্রাবে রক্ত', 'पेशाब में खून']],
  ['swelling', ['swelling', 'ফোলা', 'सूजन']],
  ['weakness', ['weakness', 'দুর্বলতা', 'कमज़ोरी']],
  ['malaise', ['feeling unwell', 'অস্বস্তি', 'बेचैनी']],
  ['fever', ['fever', 'জ্বর', 'बुखार']],
  ['cough', ['cough', 'কাশি', 'खांसी']],
  ['chest pain', ['chest pain', 'বুকে ব্যথা', 'सीने में दर्द']],
  ['shortness of breath', ['shortness of breath', 'শ্বাসকষ্ট', 'सांस फूलना']],
  ['nausea', ['nausea', 'বমি বমি ভাব', 'जी मिचलाना']],
  ['vomiting', ['vomiting', 'বমি', 'उल्टी']],
  ['diarrhea', ['diarrhoea', 'পাতলা পায়খানা', 'दस्त']],
  ['abdominal pain', ['abdominal pain', 'পেটে ব্যথা', 'पेट दर्द']],
  ['vision darkening', ['vision going dark', 'চোখে অন্ধকার দেখা', 'आँखों के आगे अंधेरा']],
  ['fainting', ['fainting', 'অজ্ঞান হওয়া', 'बेहोशी']],
  ['rash', ['rash', 'র‍্যাশ / চুলকানি', 'चकत्ते']],
  ['body ache', ['body ache', 'গা ব্যথা', 'बदन दर्द']],
  ['chills', ['chills', 'কাঁপুনি', 'ठंड लगना']],
  ['acidity', ['acidity', 'অম্বল', 'एसिडिटी']],
  ['constipation', ['constipation', 'কোষ্ঠকাঠিন্য', 'कब्ज़']],
  ['palpitations', ['palpitations', 'বুক ধড়ফড়', 'धड़कन तेज़']],
  ['sore throat', ['sore throat', 'গলা ব্যথা', 'गले में खराश']],
  ['burning urination', ['burning urination', 'প্রস্রাবে জ্বালা', 'पेशाब में जलन']],
  ['difficulty swallowing', ['trouble swallowing', 'গিলতে কষ্ট', 'निगलने में दिक्कत']],
]);

export const EngineText = {
  symptom: (name: string, lang: string) => { const s = SYMPTOMS.get(name); return s ? pick(lang, s[0], s[1], s[2]) : name; },
  noted(labels: string[], lang: string) {
    const list = labels.join(', ');
    return pick(lang, `Thank you. I've noted: ${list}.`, `ধন্যবাদ। আমি লিখে রাখলাম: ${list}।`, `धन्यवाद। मैंने नोट किया: ${list}।`);
  },
  greeting: (lang: string) => pick(lang, "Hello, I'm SushrutAI.", 'নমস্কার, আমি সুশ্রুতAI।', 'नमस्ते, मैं सुश्रुतAI हूँ।'),
  closing: (lang: string) => pick(lang,
    'Take care. If anything gets worse, please see a doctor — and in an emergency call 108 or 112.',
    'ভালো থাকবেন। কিছু খারাপ হলে ডাক্তার দেখান — আর জরুরি অবস্থায় ১০৮ বা ১১২-এ ফোন করুন।',
    'अपना ध्यान रखें। तकलीफ़ बढ़े तो डॉक्टर को दिखाएँ — और आपात स्थिति में 108 या 112 पर कॉल करें।'),
  testsIntro: (tests: string[], lang: string) => pick(lang,
    `From what you've described, these tests may help your doctor: ${tests.join(', ')}.`,
    `আপনার কথা অনুযায়ী এই পরীক্ষাগুলো ডাক্তারকে সাহায্য করতে পারে: ${tests.join(', ')}।`,
    `आपकी बातों के अनुसार ये जाँचें डॉक्टर की मदद कर सकती हैं: ${tests.join(', ')}।`),
  noTestsYet: (lang: string) => pick(lang,
    'I need to know a little more about your symptoms before suggesting any tests.',
    'পরীক্ষার কথা বলার আগে আপনার উপসর্গ সম্পর্কে আরেকটু জানা দরকার।',
    'जाँच सुझाने से पहले मुझे आपके लक्षणों के बारे में थोड़ा और जानना होगा।'),
  needsAi: (lang: string) => pick(lang,
    "Explaining possible causes and treatment needs the AI engine, which isn't connected yet (Settings → AI engine). I can still check warning signs and tell you which doctor and tests fit.",
    'সম্ভাব্য কারণ ও চিকিৎসা বোঝাতে AI ইঞ্জিন লাগবে, সেটা এখনো যুক্ত হয়নি (সেটিংস → AI ইঞ্জিন)। তবে আমি বিপদের লক্ষণ দেখতে এবং কোন ডাক্তার ও পরীক্ষা উপযুক্ত তা বলতে পারি।',
    'संभावित कारण और इलाज समझाने के लिए AI इंजन चाहिए, जो अभी जुड़ा नहीं है (सेटिंग्स → AI इंजन)। फिर भी मैं ख़तरे के संकेत देख सकता हूँ और सही डॉक्टर व जाँच बता सकता हूँ।'),
  generalNeedsAi: (lang: string) => pick(lang,
    "I can't answer general health questions like this right now because the AI engine isn't available (no connection, AI turned off, or its usage limit reached). If you have a symptom, tell me about it and I can still check warning signs and suggest the right doctor.",
    'এই ধরনের সাধারণ স্বাস্থ্য প্রশ্নের উত্তর এখন দিতে পারছি না, কারণ AI ইঞ্জিন পাওয়া যাচ্ছে না (সংযোগ নেই, AI বন্ধ, বা ব্যবহারের সীমা শেষ)। কোনো উপসর্গ থাকলে বলুন — বিপদের লক্ষণ দেখে সঠিক ডাক্তার জানাতে পারব।',
    'ऐसे सामान्य स्वास्थ्य सवालों का जवाब अभी नहीं दे सकता, क्योंकि AI इंजन उपलब्ध नहीं है (कनेक्शन नहीं, AI बंद, या उपयोग सीमा खत्म)। कोई लक्षण हो तो बताइए — ख़तरे के संकेत देखकर सही डॉक्टर बता सकता हूँ।'),
  quickReplies(answerType: string, lang: string): string[] {
    switch (answerType) {
      case 'yes_no': return [pick(lang, 'Yes', 'হ্যাঁ', 'हाँ'), pick(lang, 'No', 'না', 'नहीं'), pick(lang, 'Not sure', 'ঠিক জানি না', 'पता नहीं')];
      case 'duration': return [pick(lang, 'Since today', 'আজ থেকে', 'आज से'), pick(lang, '2–3 days', '২–৩ দিন', '2–3 दिन'),
        pick(lang, 'About a week', 'প্রায় এক সপ্তাহ', 'लगभग एक हफ़्ता'), pick(lang, 'More than 2 weeks', '২ সপ্তাহের বেশি', '2 हफ़्ते से ज़्यादा')];
      case 'severity': return [pick(lang, 'Mild', 'হালকা', 'हल्का'), pick(lang, 'Moderate', 'মাঝারি', 'मध्यम'), pick(lang, 'Severe', 'খুব বেশি', 'बहुत ज़्यादा')];
      default: return [];
    }
  },
  summary(symptoms: string[], doctor: string | null, timingIn: string | null, tests: string[], emergency: boolean, lang: string): string {
    const parts: string[] = [];
    const timing = timingIn == null ? null : trimEndChars(timingIn, '.। ');
    const t = timing != null ? ` — ${timing}` : '';
    if (symptoms.length) parts.push(pick(lang, `You told me about: ${symptoms.join(', ')}.`, `আপনি জানিয়েছেন: ${symptoms.join(', ')}।`, `आपने बताया: ${symptoms.join(', ')}।`));
    if (emergency) parts.push(pick(lang, 'Warning signs came up — emergency care (108 / 112) was advised.',
      'বিপদের লক্ষণ ছিল — জরুরি চিকিৎসার (১০৮ / ১১২) পরামর্শ দেওয়া হয়েছে।', 'ख़तरे के संकेत मिले — आपातकालीन इलाज (108 / 112) की सलाह दी गई।'));
    if (doctor != null) parts.push(pick(lang, `Suggested doctor: ${doctor}${t}.`, `পরামর্শ: ${doctor}${t}।`, `सुझाया गया डॉक्टर: ${doctor}${t}।`));
    if (tests.length) parts.push(pick(lang, `Tests to discuss: ${tests.join(', ')}.`, `যে পরীক্ষাগুলো নিয়ে কথা বলবেন: ${tests.join(', ')}।`, `जिन जाँचों पर बात करें: ${tests.join(', ')}।`));
    return parts.join(' ');
  },
};
