/** Words for the spoken record explanation (ListenExplain.tsx). Kept apart from lib/i18n.tsx; languages without a
 *  translation here use English. */
const en = {
  listen: "Listen",
  listenAria: "Hear this record explained aloud",
  title: "Explaining this record",
  connecting: "Starting…",
  speaking: "Speaking. Tap “Ask a question” to stop it and ask.",
  listening: "Listening. Ask anything about this record.",
  checking: "Checking your question…",
  ask: "Ask a question",
  stop: "Stop",
  flagged: "Outside the normal range",
  consent: "Listening sends this record's checked values and your voice to Google (Gemini Live), outside India. Sushrut does not keep the recording. Allow this?",
  notChecked: "Check this record's values against the paper first, then listen.",
  noConsent: "Gemini Live is off for this account. Turn it on in Settings to listen.",
  failed: "Gemini Live could not start. Try again in a minute.",
  micBlocked: "Allow the microphone to listen and ask questions.",
  ended: "The explanation ended.",
};
export type ListenStrings = typeof en;

const hi: ListenStrings = {
  listen: "सुनें",
  listenAria: "इस रिकॉर्ड की जानकारी बोलकर सुनें",
  title: "इस रिकॉर्ड की जानकारी",
  connecting: "शुरू हो रहा है…",
  speaking: "बोल रहा है। रोककर पूछने के लिए “सवाल पूछें” दबाएँ।",
  listening: "सुन रहा है। इस रिकॉर्ड के बारे में कुछ भी पूछें।",
  checking: "आपका सवाल जाँच रहा है…",
  ask: "सवाल पूछें",
  stop: "बंद करें",
  flagged: "सामान्य सीमा से बाहर",
  consent: "सुनने पर इस रिकॉर्ड की जाँची गई वैल्यू और आपकी आवाज़ भारत के बाहर Google (Gemini Live) को जाती है। Sushrut रिकॉर्डिंग नहीं रखता। अनुमति दें?",
  notChecked: "पहले इस रिकॉर्ड की वैल्यू कागज़ से मिलाएँ, फिर सुनें।",
  noConsent: "इस खाते के लिए Gemini Live बंद है। सुनने के लिए Settings में इसे चालू करें।",
  failed: "Gemini Live शुरू नहीं हो सका। एक मिनट बाद फिर कोशिश करें।",
  micBlocked: "सुनने और सवाल पूछने के लिए माइक्रोफ़ोन की अनुमति दें।",
  ended: "जानकारी खत्म हुई।",
};

const bn: ListenStrings = {
  listen: "শুনুন",
  listenAria: "এই রেকর্ডের ব্যাখ্যা শুনুন",
  title: "এই রেকর্ডের ব্যাখ্যা",
  connecting: "শুরু হচ্ছে…",
  speaking: "বলছে। থামিয়ে জিজ্ঞেস করতে “প্রশ্ন করুন” টিপুন।",
  listening: "শুনছে। এই রেকর্ড নিয়ে যা খুশি জিজ্ঞেস করুন।",
  checking: "আপনার প্রশ্ন দেখা হচ্ছে…",
  ask: "প্রশ্ন করুন",
  stop: "বন্ধ করুন",
  flagged: "স্বাভাবিক সীমার বাইরে",
  consent: "শুনলে এই রেকর্ডের যাচাই করা মান আর আপনার কণ্ঠ ভারতের বাইরে Google (Gemini Live)-এ যায়। Sushrut রেকর্ডিং রাখে না। অনুমতি দেবেন?",
  notChecked: "আগে এই রেকর্ডের মান কাগজের সঙ্গে মিলিয়ে নিন, তারপর শুনুন।",
  noConsent: "এই অ্যাকাউন্টে Gemini Live বন্ধ। শুনতে Settings-এ চালু করুন।",
  failed: "Gemini Live শুরু হয়নি। এক মিনিট পরে আবার চেষ্টা করুন।",
  micBlocked: "শুনতে ও প্রশ্ন করতে মাইক্রোফোনের অনুমতি দিন।",
  ended: "ব্যাখ্যা শেষ হয়েছে।",
};

const ALL: Record<string, ListenStrings> = { en, hi, bn };
export function listenStrings(lang: string): ListenStrings {
  return ALL[lang] ?? en;
}
