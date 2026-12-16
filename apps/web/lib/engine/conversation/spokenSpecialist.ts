// Port of SpokenSpecialist.kt: the specialty a spoken conclusion named, so the doctor card matches what was heard.
const NAMES: Array<[string, string[]]> = [
  ['Infectious Disease', ['infectious disease', 'infection specialist', 'ইনফেকশাস ডিজিজ', 'ইনফেকশন বিশেষজ্ঞ', 'সংক্রামক রোগ', 'संक्रामक रोग', 'इन्फेक्शियस डिजीज']],
  ['Neurosurgery', ['neurosurgeon', 'নিউরোসার্জন', 'न्यूरोसर्जन']],
  ['Neurology', ['neurologist', 'নিউরোলজিস্ট', 'স্নায়ুরোগ বিশেষজ্ঞ', 'न्यूरोलॉजिस्ट', 'न्यूरोलोजिस्ट']],
  ['Cardiology', ['cardiologist', 'heart specialist', 'কার্ডিওলজিস্ট', 'হৃদরোগ বিশেষজ্ঞ', 'कार्डियोलॉजिस्ट', 'हृदय रोग विशेषज्ञ']],
  ['Gastroenterology', ['gastroenterologist', 'গ্যাস্ট্রোএন্টারোলজিস্ট', 'গ্যাস্ট্রোএন্টেরোলজিস্ট', 'गैस्ट्रोएंटेरोलॉजिस्ट']],
  ['Hepatology', ['hepatologist', 'liver specialist', 'হেপাটোলজিস্ট', 'हेपेटोलॉजिस्ट']],
  ['Nephrology', ['nephrologist', 'kidney specialist', 'নেফ্রোলজিস্ট', 'नेफ्रोलॉजिस्ट']],
  ['Urology', ['urologist', 'ইউরোলজিস্ট', 'यूरोलॉजिस्ट']],
  ['Pulmonology', ['pulmonologist', 'chest specialist', 'lung specialist', 'পালমোনোলজিস্ট', 'বক্ষরোগ বিশেষজ্ঞ', 'पल्मोनोलॉजिस्ट']],
  ['Dermatology', ['dermatologist', 'skin specialist', 'ডার্মাটোলজিস্ট', 'চর্মরোগ বিশেষজ্ঞ', 'त्वचा रोग विशेषज्ञ', 'डर्मेटोलॉजिस्ट']],
  ['ENT', ['ent specialist', 'ent doctor', 'otorhinolaryngologist', 'ইএনটি', 'নাক কান গলা', 'ईएनटी', 'नाक कान गला']],
  ['Ophthalmology', ['ophthalmologist', 'eye specialist', 'চক্ষু বিশেষজ্ঞ', 'অফথালমোলজিস্ট', 'नेत्र रोग विशेषज्ञ', 'आंखों के डॉक्टर']],
  ['Gynaecology', ['gynaecologist', 'gynecologist', 'গাইনোকোলজিস্ট', 'স্ত্রীরোগ বিশেষজ্ঞ', 'स्त्री रोग विशेषज्ञ', 'गायनेकोलॉजिस्ट']],
  ['Orthopaedics', ['orthopaedic', 'orthopedic', 'orthopaedician', 'অর্থোপেডিক', 'हड्डी रोग विशेषज्ञ', 'ऑर्थोपेडिक']],
  ['Endocrinology', ['endocrinologist', 'এন্ডোক্রিনোলজিস্ট', 'एंडोक्राइनोलॉजिस्ट']],
  ['Rheumatology', ['rheumatologist', 'রিউমাটোলজিস্ট', 'रुमेटोलॉजिस्ट']],
  ['Haematology', ['haematologist', 'hematologist', 'হেমাটোলজিস্ট', 'हेमेटोलॉजिस्ट']],
  ['Psychiatry', ['psychiatrist', 'সাইকিয়াট্রিস্ট', 'মনোরোগ বিশেষজ্ঞ', 'मनोचिकित्सक']],
  ['Oncology', ['oncologist', 'অনকোলজিস্ট', 'ऑन्कोलॉजिस्ट']],
  ['Paediatrics', ['paediatrician', 'pediatrician', 'শিশু বিশেষজ্ঞ', 'শিশুরোগ বিশেষজ্ঞ', 'बाल रोग विशेषज्ञ']],
  ['Dentistry', ['dentist', 'ডেন্টিস্ট', 'দাঁতের ডাক্তার', 'दंत चिकित्सक', 'डेंटिस्ट']],
  ['General Medicine', ['general physician', 'physician', 'ফিজিশিয়ান', 'জেনারেল ফিজিশিয়ান', 'फिजिशियन', 'सामान्य चिकित्सक']],
];
const isLatin = (c: string | undefined) => c != null && c >= 'a' && c <= 'z';
function at(text: string, word: string): number | null {
  let i = text.indexOf(word);
  while (i >= 0) {
    if (!isLatin(word[0]) || (!isLatin(text[i - 1]) && !isLatin(text[i + word.length]))) return i;
    i = text.indexOf(word, i + 1);
  }
  return null;
}
export const SpokenSpecialist = {
  find(reply: string): string | null {
    const low = reply.toLowerCase();
    const hits: Array<[string, number]> = [];
    for (const [key, words] of NAMES) {
      const idx = words.map((w) => at(low, w.toLowerCase())).filter((x): x is number => x != null);
      if (idx.length) hits.push([key, Math.min(...idx)]);
    }
    const minBy = (l: Array<[string, number]>) => l.reduce<[string, number] | null>((b, h) => (b == null || h[1] < b[1] ? h : b), null);
    return (minBy(hits.filter((h) => h[0] !== 'General Medicine')) ?? minBy(hits))?.[0] ?? null;
  },
};
