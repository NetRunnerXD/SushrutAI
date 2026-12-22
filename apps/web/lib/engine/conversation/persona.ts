// Port of Persona.kt: who Sushrut AI says it is, greetings and sign-offs, disclaimers stripped, replies tidied.
const CLOSER_STRONG = [
  'thank you', 'thank u', 'thankyou', 'thanks', 'thanx', 'thnx', 'thnks', 'thx', 'ty', 'tysm', 'tq',
  'bye', 'byebye', 'bye bye', 'goodbye', 'good bye', 'see you', 'see ya', 'take care', 'good night', 'gn',
  "that's all", 'thats all', 'that is all', "that's it", 'thats it', 'that is it', 'nothing else', 'nothing more',
  'no more questions', 'no more', "i'm done", 'im done', 'i am done', 'all done',
  'dhonnobad', 'dhonyobad', 'dhanyabad', 'dhanyavad', 'dhanyawad', 'dhonnobaad', 'shukriya', 'sukriya', 'shukria',
  'alvida', 'tata', 'phir milenge', 'abar kotha hobe', 'ar kichu na', 'aar kichu na', 'ar kichu noy', 'bas itna hi',
  'bas itna', 'aur kuch nahi', 'or kuch nahi',
  'ধন্যবাদ', 'বিদায়', 'বিদায়', 'টাটা', 'বাই', 'আর কিছু না', 'আর কিছু নয়', 'আর কিছু নয়', 'আর কিছু জানার নেই',
  'ভালো থাকবেন', 'শুভ রাত্রি', 'আবার কথা হবে',
  'धन्यवाद', 'शुक्रिया', 'अलविदा', 'बाय', 'बस इतना ही', 'और कुछ नहीं', 'फिर मिलेंगे', 'शुभ रात्रि',
];
const CLOSER_FILLER = [
  'ok', 'okay', 'okk', 'okey', 'k', 'alright', 'all right', 'cool', 'great', 'perfect', 'fine', 'good', 'nice', 'sure',
  'got it', 'understood', 'noted', 'so much', 'very much', 'a lot', 'lot', 'again', 'for the help', 'for your help',
  'for helping', 'for the information', 'for the info', 'for everything', 'that helps', 'this helps', "that's helpful",
  'thats helpful', 'helpful', 'appreciate it', 'i appreciate it', 'appreciate', 'you', 'u', 'sir', 'madam', 'doctor', 'doc', 'dr', 'ji', 'bhai',
  'dada', 'didi', 'sushrut', 'ai', 'now', 'then', 'for now', 'really', 'much', 'and', 'so', 'yes', 'yeah', 'haan', 'ha',
  'achha', 'accha', 'acha', 'theek hai', 'thik hai', 'thik ache', 'thik achhe', 'bujhechi', 'samajh gaya', 'samajh gayi',
  "i'm", 'im', 'i am', 'feeling', 'better', 'now', 'much better', 'anek', 'onek', 'bahut', 'bohot', 'bahut bahut', 'apnake', 'tomake', 'aapka', 'apka', 'everything', 'all',
  'আচ্ছা', 'ঠিক আছে', 'বুঝেছি', 'অনেক', 'আপনাকে', 'তোমাকে', 'হ্যাঁ', 'ঠিক',
  'अच्छा', 'ठीक है', 'समझ गया', 'समझ गई', 'बहुत', 'बहुत बहुत', 'आपका', 'जी', 'हाँ', 'हां',
];
const GREETING_STRONG = [
  'hello', 'helo', 'hello there', 'hi', 'hii', 'hiii', 'hey', 'heya', 'hola', 'namaste', 'namaskar', 'nomoshkar',
  'nomoskar', 'namaskaram', 'vanakkam', 'sat sri akal', 'salaam', 'salam', 'assalamualaikum', 'good morning',
  'good afternoon', 'good evening', 'gm',
  'who are you', 'what are you', 'what is your name', "what's your name", 'whats your name', 'your name',
  'introduce yourself', 'tell me about yourself', 'what can you do', 'who is this',
  'tumi ke', 'apni ke', 'aap kaun ho', 'aap kaun hain', 'tum kaun ho', 'apnar naam ki', 'tomar naam ki',
  'হ্যালো', 'হাই', 'নমস্কার', 'নমস্তে', 'আপনি কে', 'তুমি কে', 'আপনার নাম কী', 'আপনার নাম কি', 'তোমার নাম কী',
  'তোমার নাম কি', 'সুপ্রভাত', 'শুভ সকাল',
  'नमस्ते', 'नमस्कार', 'हेलो', 'हैलो', 'हाय', 'आप कौन हैं', 'आप कौन हो', 'तुम कौन हो', 'आपका नाम क्या है', 'सुप्रभात',
];
const GREETING_FILLER = [
  'there', 'sushrut', 'ai', 'doctor', 'doc', 'dr', 'sir', 'madam', 'ji', 'bot', 'assistant', 'everyone', 'again',
  'how are you', 'how r u', 'how are u', 'kemon acho', 'kemon achen', 'kaise ho', 'kaise hain', 'and', 'so',
  'please', 'dada', 'didi', 'bhai', 'friend',
  'কেমন আছেন', 'কেমন আছো', 'জি', 'कैसे हैं', 'कैसे हो', 'जी',
];
const FAREWELL_ONLY = [
  'bye', 'byebye', 'bye bye', 'goodbye', 'good bye', 'see you', 'see ya', 'good night', 'gn',
  'alvida', 'tata', 'phir milenge', 'abar kotha hobe', 'বিদায়', 'টাটা', 'বাই', 'শুভ রাত্রি',
  'আবার কথা হবে', 'अलविदा', 'बाय', 'फिर मिलेंगे', 'शुभ रात्रि',
];
const CONTRAST = /\b(but|however|also|still|kintu|lekin|magar|par)\b|কিন্তু|তবে|लेकिन|मगर|पर /i;
const nfc = (s: string) => s.normalize('NFC');
const esc = (s: string) => s.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&');
const normalize = (text: string) =>
  nfc(text).toLowerCase().replace(/’/g, "'").replace(/[^\p{L}\p{M}\p{N}'\s]/gu, ' ').replace(/\s+/gu, ' ').trim();

function strip(s: string, phrases: string[]): [string, boolean] {
  let out = ` ${s} `;
  let hit = false;
  for (const p of phrases.map(nfc).sort((a, b) => b.length - a.length)) {
    const r = new RegExp(`(?<=\\s)${esc(p)}(?=\\s)`, 'gu');
    if (r.test(out)) { hit = true; r.lastIndex = 0; out = out.replace(r, ' '); }
  }
  return [out.replace(/\s+/gu, ' ').trim(), hit];
}

const DISCLAIMER_SRC = [
  "\\b(?:this|that|it|which)\\s+(?:is|isn't|'s|are|was)\\s+(?:only\\s+|just\\s+|general\\s+)*(?:health\\s+)?(?:information|info|guidance)?\\s*,?\\s*(?:and\\s+|but\\s+)?(?:not|n't)\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+|clinical\\s+|final\\s+|proper\\s+)?(?:diagnosis|medical advice)\\b",
  "\\b(?:this|that|it)\\s+isn't\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+)?diagnosis\\b",
  '\\bnot\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+|clinical\\s+|final\\s+|proper\\s+)?diagnosis\\b',
  "\\b(?:i\\s+)?(?:cannot|can't|am unable to|do not|don't)\\s+(?:provide|give|make|offer)\\s+(?:a\\s+|an\\s+)?(?:medical\\s+|formal\\s+|confirmed\\s+|definitive\\s+)?diagnosis\\b",
  "\\b(?:this|it|i)\\s+(?:does\\s+not|doesn't|do\\s+not|don't|cannot|can't|can\\s+not)\\s+(?:replace|substitute\\s+for|constitute|provide|give|make)\\s+(?:a\\s+)?(?:proper\\s+|medical\\s+|professional\\s+|formal\\s+)?(?:diagnosis|medical advice)\\b",
  '\\bnot\\s+(?:a\\s+)?(?:substitute|replacement)\\s+for\\s+(?:a\\s+)?(?:professional\\s+|medical\\s+)?(?:diagnosis|medical advice|a doctor)\\b',
  '\\b(?:this|that|it)\\s+(?:information|info|guidance)\\s+is\\s+not\\s+medical\\s+advice\\s+or\\s+(?:a\\s+)?diagnosis\\b',
  '\\bnot\\s+medical\\s+advice\\s+or\\s+(?:a\\s+)?diagnosis\\b',
  "\\b(?:this|is|'s)?\\s*not\\s+medical\\s+advice\\b",
  '\\bonly\\s+a\\s+(?:doctor|physician|specialist)\\s+can\\s+(?:diagnose|confirm|tell)\\b[^.?!]*',
  "\\bi(?:'m|\\s+am)\\s+not\\s+a\\s+(?:real\\s+)?doctor\\b",
  '\\b(?:for|to\\s+get)\\s+(?:a\\s+)?(?:proper|confirmed|accurate|definitive|exact|correct)\\s+diagnosis\\b',
  '(?:নিশ্চিত\\s*)?রোগ\\s*-?\\s*নির্ণ(?:\\u09DF|\\u09AF\\u09BC)\\s*(?:ন(?:\\u09DF|\\u09AF\\u09BC)|না)',
  '(?:पक्का\\s*)?निदान\\s*(?:नहीं|नही)',
];
const DISCLAIMER = DISCLAIMER_SRC.map((s) => new RegExp(s, 'i'));
const DISCLAIMER_G = DISCLAIMER_SRC.map((s) => new RegExp(s, 'gi'));
const LEFTOVER = /^(?:but|and|however|although|though|so|তবে|কিন্তু|এটা|এটি|लेकिन|पर|यह|this|it|that|is|only|just|general|health|information|info|guidance|স্বাস্থ্য|তথ্য|শুধু|स्वास्थ्य|जानकारी|केवल|है|সাধারণ|এ|,|;|—|-|–|\s)*$/i;

const SENTENCES = /(?<=[.!?।？])\s+/u;
const FILLER = new RegExp("^(?:i(?:'m| am) (?:so |really |very )?sorry|i understand|i hear you|i see\\b|thank(?:s|\\s+you)|" +
  "that(?:'s| is) (?:good|reassuring|helpful|great|understandable|important)|it(?:'s| is) (?:good|reassuring|understandable|helpful)|" +
  'good to (?:know|hear)|okay\\b|ok\\b|alright\\b|got it|noted\\b|ধন্যবাদ|বুঝতে পারছি|দুঃখিত|শুনে খারাপ|धन्यवाद|समझ सकत|माफ़|अच्छा है)', 'i');
const LEAD = /^(?:okay|ok|alright|so|well|got it|i see|thanks|thank you)\s*[,.!—–-]\s*/i;
const EMPTY = new RegExp('\\b(?:(?:that|this|it|which|knowing that|[a-z]+ (?:weakness|pain|symptoms?|onset|answer|information)) (?:is )?help(?:s|ful)|helps? (?:to )?(?:narrow|focus|clarify|us|me|understand|guide|build)|' +
  '(?:the )?absence of|potential causes|(?:can )?(?:significantly |really )?(?:impact|affect)s? your (?:energy|sleep|daily|quality|life|routine|mood)|' +
  '(?:thank you|thanks) for (?:sharing|telling|letting)|(?:important|useful|helpful|valuable) (?:context|information|detail)|hearing that|' +
  "good that you|glad (?:that )?you|that(?:'s| is) (?:important|significant|notable)|i understand (?:that|how)|that must be|sorry to hear|narrow(?:s|ing)? (?:things|it|this) down|careful (?:attention|observation|monitoring)|" +
  '(?:good|useful|important|helpful) to know|worth noting|noted|reassuring|clearer picture|(?:requires?|needs?) (?:some )?attention|' +
  'rul(?:e|es|ing) (?:that|those|these|it|them)? ?out|ruled out|careful (?:evaluation|assessment|check(?:ing)?)|' +
  '(?:prompt|close|proper|medical|further) (?:attention|evaluation|assessment)|(?:needs?|requires?) (?:to be )?(?:evaluated|assessed|checked))\\b|জানা ভালো|জেনে ভালো|জানা দরকারি|जानना अच्छा|जानकर अच्छा|मदद मिल', 'i');
const SUBSTANCE = /\b(?:doctor|today|hospital|emergency|sign of|could|may|might|because|likely|suggests?|means?|point(?:s)? to|test|infection|dengue|malaria|typhoid)\b|\d|ডাক্তার|আজই|डॉक्टर|आज ही/i;
const GENERIC_CLOSE = /^(?:please )?(?:see|consult|visit|seek care from|contact) (?:a|your) (?:healthcare (?:professional|provider)|doctor|medical professional)/i;
const MEANING = /\b(?:can|indicat\w*|linked|caus\w*|common(?:ly)?|usually|often|sign)\b|হতে পারে|হয়|हो सकता|होता/i;

const ONES = ['zero', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten', 'eleven',
  'twelve', 'thirteen', 'fourteen', 'fifteen', 'sixteen', 'seventeen', 'eighteen', 'nineteen'];
const TENS = ['', '', 'twenty', 'thirty', 'forty', 'fifty', 'sixty', 'seventy', 'eighty', 'ninety'];
const NUM_WORD = `(?:${[...ONES, ...TENS.slice(2)].join('|')})`;
const SPOKEN_NUMBER = new RegExp(`\\b((?:one hundred(?:\\s+and)?(?:\\s+${NUM_WORD}(?:[\\s-]${NUM_WORD})?)?|${NUM_WORD}(?:[\\s-]${NUM_WORD})?)(?:\\s+point\\s+${NUM_WORD})?)\\s+degrees?(?:\\s+(fahrenheit|celsius))?`, 'gi');
const DIGIT_DEGREES = /\b(\d{2,3}(?:\.\d)?)\s*(?:°|degrees?)(?!\s*[FC]\b)(?:\s+(?:fahrenheit|celsius))?/gi;

function words(n: string): number | null {
  let total = 0;
  for (const w of n.toLowerCase().split(/[\s-]+/).filter((x) => x && x !== 'and')) {
    if (w === 'hundred') { total = Math.max(total, 1) * 100; continue; }
    const o = ONES.indexOf(w); if (o >= 0) { total += o; continue; }
    const t = TENS.indexOf(w); if (t >= 0) { total += t * 10; continue; }
    return null;
  }
  return total;
}
const cap = (s: string) => (s ? s[0].toUpperCase() + s.slice(1) : s);
const isQ = (s: string) => s.endsWith('?') || s.endsWith('？');
const trimEndChars = (s: string, chars: string) => { let e = s.length; while (e > 0 && chars.includes(s[e - 1])) e--; return s.slice(0, e); };

const INTRO: Record<string, string> = {
  en: "Hello! I'm Sushrut AI, your personal health assistant. I can help you understand symptoms, medicines, and when to see a doctor. What's bothering you today?",
  bn: 'নমস্কার! আমি Sushrut AI, আপনার ব্যক্তিগত স্বাস্থ্য সহায়ক। উপসর্গ, ওষুধ, আর কখন ডাক্তার দেখানো দরকার — এসব বুঝতে আমি আপনাকে সাহায্য করতে পারি। আজ আপনার কী সমস্যা হচ্ছে?',
  hi: 'नमस्ते! मैं Sushrut AI हूँ, आपका निजी स्वास्थ्य सहायक। लक्षण, दवाइयाँ, और डॉक्टर को कब दिखाना है — यह समझने में मैं आपकी मदद कर सकती हूँ। आज आपको क्या परेशानी है?',
  ta: 'வணக்கம்! நான் Sushrut AI, உங்கள் தனிப்பட்ட உடல்நல உதவியாளர். அறிகுறிகள், மருந்துகள், எப்போது மருத்துவரைப் பார்க்க வேண்டும் என்பதைப் புரிந்துகொள்ள நான் உதவ முடியும். இன்று உங்களுக்கு என்ன தொந்தரவு?',
  te: 'నమస్కారం! నేను Sushrut AI, మీ వ్యక్తిగత ఆరోగ్య సహాయకురాలిని. లక్షణాలు, మందులు, డాక్టర్‌ను ఎప్పుడు కలవాలి అనేవి అర్థం చేసుకోవడంలో నేను సహాయం చేయగలను. ఈరోజు మిమ్మల్ని ఏమి ఇబ్బంది పెడుతోంది?',
  mr: 'नमस्कार! मी Sushrut AI, तुमचा वैयक्तिक आरोग्य सहाय्यक. लक्षणे, औषधे आणि डॉक्टरांना कधी दाखवायचे हे समजून घेण्यासाठी मी मदत करू शकते. आज तुम्हाला काय त्रास होत आहे?',
  gu: 'નમસ્તે! હું Sushrut AI છું, તમારો વ્યક્તિગત આરોગ્ય સહાયક. લક્ષણો, દવાઓ અને ડૉક્ટરને ક્યારે બતાવવું તે સમજવામાં હું તમારી મદદ કરી શકું છું. આજે તમને શું તકલીફ છે?',
  kn: 'ನಮಸ್ಕಾರ! ನಾನು Sushrut AI, ನಿಮ್ಮ ವೈಯಕ್ತಿಕ ಆರೋಗ್ಯ ಸಹಾಯಕ. ಲಕ್ಷಣಗಳು, ಔಷಧಿಗಳು ಮತ್ತು ವೈದ್ಯರನ್ನು ಯಾವಾಗ ಕಾಣಬೇಕು ಎಂಬುದನ್ನು ಅರ್ಥಮಾಡಿಕೊಳ್ಳಲು ನಾನು ಸಹಾಯ ಮಾಡಬಲ್ಲೆ. ಇಂದು ನಿಮಗೆ ಏನು ತೊಂದರೆಯಾಗುತ್ತಿದೆ?',
  ml: 'നമസ്കാരം! ഞാൻ Sushrut AI, നിങ്ങളുടെ വ്യക്തിഗത ആരോഗ്യ സഹായി. ലക്ഷണങ്ങൾ, മരുന്നുകൾ, എപ്പോൾ ഡോക്ടറെ കാണണം എന്നിവ മനസ്സിലാക്കാൻ ഞാൻ സഹായിക്കാം. ഇന്ന് നിങ്ങളെ അലട്ടുന്നത് എന്താണ്?',
  or: 'ନମସ୍କାର! ମୁଁ Sushrut AI, ଆପଣଙ୍କ ବ୍ୟକ୍ତିଗତ ସ୍ୱାସ୍ଥ୍ୟ ସହାୟକ। ଲକ୍ଷଣ, ଔଷଧ ଏବଂ କେବେ ଡାକ୍ତର ଦେଖାଇବା ଦରକାର, ତାହା ବୁଝିବାରେ ମୁଁ ଆପଣଙ୍କୁ ସାହାଯ୍ୟ କରିପାରିବି। ଆଜି ଆପଣଙ୍କୁ କଣ ଅସୁବିଧା ହେଉଛି?',
  pa: 'ਸਤ ਸ੍ਰੀ ਅਕਾਲ! ਮੈਂ Sushrut AI ਹਾਂ, ਤੁਹਾਡਾ ਨਿੱਜੀ ਸਿਹਤ ਸਹਾਇਕ। ਲੱਛਣ, ਦਵਾਈਆਂ, ਅਤੇ ਡਾਕਟਰ ਨੂੰ ਕਦੋਂ ਦਿਖਾਉਣਾ ਹੈ — ਇਹ ਸਮਝਣ ਵਿੱਚ ਮੈਂ ਤੁਹਾਡੀ ਮਦਦ ਕਰ ਸਕਦੀ ਹਾਂ। ਅੱਜ ਤੁਹਾਨੂੰ ਕੀ ਤਕਲੀਫ਼ ਹੈ?',
  as: 'নমস্কাৰ! মই Sushrut AI, আপোনাৰ ব্যক্তিগত স্বাস্থ্য সহায়ক। লক্ষণ, ঔষধ, আৰু কেতিয়া চিকিৎসকক দেখুৱাব লাগে — এইবোৰ বুজাত মই আপোনাক সহায় কৰিব পাৰোঁ। আজি আপোনাৰ কি অসুবিধা হৈছে?',
  ur: 'السلام علیکم! میں Sushrut AI ہوں، آپ کی ذاتی صحت معاون۔ علامات، دوائیں، اور ڈاکٹر کو کب دکھانا ہے — یہ سمجھنے میں میں آپ کی مدد کر سکتی ہوں۔ آج آپ کو کیا تکلیف ہے؟',
};
const CLOSING: Record<string, string> = {
  en: "You're welcome. Take care, and come back anytime.",
  bn: 'আপনাকেও ধন্যবাদ। ভালো থাকবেন, আর যখন খুশি আবার আসবেন।',
  hi: 'आपका स्वागत है। अपना ख़याल रखिए, और जब चाहें फिर आइए।',
  ta: 'மகிழ்ச்சி. உடலைக் கவனித்துக்கொள்ளுங்கள்; எப்போது வேண்டுமானாலும் மீண்டும் வாருங்கள்.',
  te: 'మీకు స్వాగతం. జాగ్రత్తగా ఉండండి, ఎప్పుడైనా మళ్లీ రండి.',
  mr: 'तुमचे स्वागत आहे. काळजी घ्या, आणि कधीही पुन्हा या.',
  gu: 'તમારું સ્વાગત છે. ધ્યાન રાખજો, અને ગમે ત્યારે ફરી આવજો.',
  kn: 'ಸ್ವಾಗತ. ಆರೋಗ್ಯ ಕಾಪಾಡಿಕೊಳ್ಳಿ, ಯಾವಾಗ ಬೇಕಾದರೂ ಮತ್ತೆ ಬನ್ನಿ.',
  ml: 'സ്വാഗതം. ശ്രദ്ധിക്കുക, എപ്പോൾ വേണമെങ്കിലും വീണ്ടും വരൂ.',
  or: 'ସ୍ୱାଗତ। ନିଜର ଯତ୍ନ ନିଅନ୍ତୁ, ଯେତେବେଳେ ଇଚ୍ଛା ପୁଣି ଆସନ୍ତୁ।',
  pa: 'ਤੁਹਾਡਾ ਸਵਾਗਤ ਹੈ। ਆਪਣਾ ਖ਼ਿਆਲ ਰੱਖੋ, ਅਤੇ ਕਦੇ ਵੀ ਮੁੜ ਆਓ।',
  as: 'আপোনাকো ধন্যবাদ। ভালে থাকিব, আৰু যিকোনো সময়তে পুনৰ আহিব।',
};
const IDENTITY = "IDENTITY: You are Sushrut AI (say it 'Sushrut A-I'), the person's personal health assistant, named after " +
  'Sushruta, the ancient Indian physician. You help people understand symptoms, medicines and when to see a doctor.';

export const Persona = {
  isExplicitFarewell(text: string): boolean {
    if (!text.trim() || text.includes('?') || text.length > 80 || CONTRAST.test(text)) return false;
    const [rest, hit] = strip(normalize(text), FAREWELL_ONLY);
    if (!hit) return false;
    return strip(rest, [...CLOSER_FILLER, ...CLOSER_STRONG])[0] === '';
  },
  isCloser(text: string): boolean {
    if (!text.trim() || text.includes('?') || text.length > 80 || CONTRAST.test(text)) return false;
    const norm = normalize(text);
    if (norm.startsWith('no ') || norm === 'no') return false;
    const [rest, hit] = strip(norm, CLOSER_STRONG);
    if (!hit) return false;
    return strip(rest, CLOSER_FILLER)[0] === '';
  },
  isGreeting(text: string): boolean {
    if (!text.trim() || text.length > 60) return false;
    const [rest, hit] = strip(normalize(text), GREETING_STRONG);
    if (!hit) return false;
    return strip(rest, GREETING_FILLER)[0] === '';
  },
  stripDisclaimers(text: string): string {
    if (!DISCLAIMER.some((r) => r.test(text))) return text;
    return text.split('\n').map((para) => para.split(/(?<=[.!?।])\s+/u).map((sentence) => {
      if (!DISCLAIMER.some((r) => r.test(sentence))) return sentence;
      let s = sentence;
      for (const r of DISCLAIMER_G) s = s.replace(r, ' ');
      const core = s.replace(/[.!?।]+\s*$/u, '').trim();
      if (!core || LEFTOVER.test(core) || core.split(/\s+/u).length < 3) return null;
      const end = sentence.trimEnd().match(/[.!?।]\s*$/u)?.[0].trim() ?? '.';
      return trimEndChars(core.replace(/\s*[—–-]\s*$|\s*[,;:]\s*$/u, '')
        .replace(/\s*[,;]?\s*[—–-]?\s*(?:but|and|however|তবে|কিন্তু|लेकिन)\s*$/iu, '')
        .replace(/\s{2,}/gu, ' ').replace(/\s+([,.;])/gu, '$1').trim(), ',;—–- ') + end;
    }).filter((x): x is string => x != null).join(' ')).join('\n').replace(/\n{3,}/g, '\n\n').trim();
  },
  spoken(text: string): string {
    const t = Persona.stripDisclaimers(Persona.digits(Persona.plain(text.trim())));
    const parts = t.split(/(?<=[.!।])\s+/u);
    const kept = parts.filter((s, i) => {
      const te = s.trimEnd();
      const done = i < parts.length - 1 || te.endsWith('.') || te.endsWith('!') || te.endsWith('।');
      return !done || s.includes('?') || s.includes('？') || !(FILLER.test(s) || (EMPTY.test(s) && !SUBSTANCE.test(s)));
    });
    return cap((kept.length ? kept : parts).join(' ').trim());
  },
  plain: (text: string) => text
    .replace(/\*\*(.+?)\*\*/g, '$1').replace(/(?<![\w*])\*(\S(?:.*?\S)?)\*(?![\w*])/g, '$1')
    .replace(/__(.+?)__/g, '$1').replace(/`([^`]+)`/g, '$1')
    .replace(/^\s*(?:#{1,6}\s+|[-*•]\s+|\d+[.)]\s+)/gm, '').replace(/\*/g, ''),
  guided(reply: string, question: string | null): string {
    const clean = Persona.spoken(reply);
    if (!question || !question.trim()) return clean;
    const sentences = clean.split(SENTENCES).map((s) => s.trim()).filter((s) => s && !s.includes('?') && !s.includes('？'));
    const last = sentences[sentences.length - 1];
    const lead = last && (SUBSTANCE.test(last) || MEANING.test(last)) && !EMPTY.test(last) ? last : null;
    return [lead, question.trim()].filter(Boolean).join(' ');
  },
  tidy(text: string, questioning: boolean, doctor: string | null = null): string {
    const t = Persona.digits(text.trim());
    let kept = t.split(SENTENCES).map((s) => s.trim()).filter(Boolean)
      .filter((s) => isQ(s) || !FILLER.test(s))
      .filter((s) => !doctor || !doctor.trim() || !GENERIC_CLOSE.test(s) || !t.toLowerCase().includes(doctor.toLowerCase()));
    if (!kept.length) return t;
    kept = kept.map((s, i) => (i === 0 ? cap(s.replace(LEAD, '')) : s));
    if (questioning) {
      kept = kept.filter((s) => isQ(s) || !EMPTY.test(s) || SUBSTANCE.test(s));
      let qi = -1; kept.forEach((s, i) => { if (isQ(s)) qi = i; });
      kept = qi >= 0 ? kept.slice(Math.max(0, qi - 1), qi + 1) : kept.slice(-2);
    }
    return kept.join(' ');
  },
  digits(text: string): string {
    const t = text.replace(SPOKEN_NUMBER, (m: string, g1: string, g2: string | undefined) => {
      const parts = g1.split(/\s+point\s+/i);
      const whole = words(parts[0]); if (whole == null) return m;
      let frac: number | null = null;
      if (parts[1] != null) { frac = words(parts[1]); if (frac == null) return m; }
      const u = (g2 ?? '').toLowerCase();
      const unit = u === 'fahrenheit' ? ' °F' : u === 'celsius' ? ' °C' : '°';
      return `${whole}${frac != null ? `.${frac}` : ''}${unit}`;
    });
    return t.replace(DIGIT_DEGREES, (m: string, g1: string) => {
      const v = Number(g1); if (Number.isNaN(v)) return m;
      return v >= 93 && v <= 110 ? `${g1} °F` : v >= 34 && v <= 43 ? `${g1} °C` : m;
    });
  },
  intro: (lang: string) => INTRO[lang] ?? INTRO.en,
  greetingReply: (lang: string) => INTRO[lang] ?? INTRO.en,
  closingReply: (lang: string) => CLOSING[lang] ?? CLOSING.en,
  IDENTITY,
  RULES: `${IDENTITY}\n` +
    'GREETINGS: when the person only greets you or asks who you are (hello, hi, namaste, নমস্কার, नमस्ते, who are you), ' +
    'reply warmly with exactly this (in the conversation\'s language): "Hello! I\'m Sushrut AI, your personal health ' +
    'assistant. I can help you understand symptoms, medicines, and when to see a doctor. What\'s bothering you today?" No symptom questions, conditions, doctors, tests or cards for a pure greeting.\n' +
    "NO DISCLAIMERS: never say 'this is not a diagnosis', 'not a medical diagnosis', 'this is not medical advice', " +
    "'I can't replace a doctor', 'রোগ নির্ণয় নয়', 'निदान नहीं' or any similar disclaimer. (Emergency advice to call " +
    '108 / 112 is not a disclaimer: always give it when needed.)\n' +
    'CLOSING: when the person ends the conversation (thank you, thanks, ok bye, that\'s all, nothing else, dhonnobad, ' +
    'ধন্যবাদ, shukriya, धन्यवाद, alvida), reply with ONE short warm sign-off such as "You\'re welcome. Take care, and come ' +
    'back anytime." Ask NO question, give no new advice, and do not continue the consultation.',
};
