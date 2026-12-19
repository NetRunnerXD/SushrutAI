// Port of QuestionTopics.kt and Differential.kt.
import * as CD from './data/conversationData.ts';
import { rx, Rx } from './rx.ts';
import { capitalize } from './kt.ts';
import type { Routing, Investigation } from './routing.ts';
import * as RoutingData from './data/routingData.ts';
import { QuestionLoop } from './conversation.ts';

const ri = (s: string) => rx(s, true);

const TOPICS: Array<[string, Rx]> = [
  ['rash', ri('\\brash|red spots|\\bspots\\b|র‍্যাশ|র্যাশ|লাল দাগ|দানা|दाने|धब्बे|चकत्ते')],
  ['bleeding', ri('bleed|\\bgums?\\b|nose ?bleed|মাড়ি|নাক থেকে রক্ত|রক্তপাত|রক্ত পড়|मसूड़|नाक से खून|खून आ')],
  ['stiff neck', ri('stiff neck|neck stiff|ঘাড় শক্ত|গলা শক্ত|गर्दन में अकड़|गर्दन अकड़')],
  ['sudden severe headache', ri('severe headache|worst headache|sudden(?:ly)?|thunderclap|খুব মাথাব্যথা|হঠাৎ|तेज़ सिरदर्द|तेज सिरदर्द|अचानक')],
  ['vision change', ri('vision|blurr|double|দেখতে|ঝাপসা|দুটো দেখ|धुंधला|दो-दो|दिखाई')],
  ['one-sided weakness or numbness', ri('numb|one side|slurred|face droop|অবশ|এক পাশ|সুন্ন|सुन्न|एक तरफ|लड़खड़')],
  ['confusion or drowsiness', ri('confus|drowsy|unusually sleepy|বিভ্রান্ত|ঘোর|झपकी|भ्रम|बेहोशी जैसा')],
  ['fainting', ri('faint|passed out|pass out|black(?:ed)? out|অজ্ঞান|বেহুঁশ|बेहोश')],
  ['chest pain', ri('chest pain|chest tight|বুকে ব্যথা|বুক ব্যথা|सीने में दर्द|छाती में दर्द')],
  ['breathlessness', ri('breath|শ্বাস|সাঁস|सांस|साँस')],
  ['weight loss', ri('weight|ওজন|वज़न|वजन')],
  ['vomiting blood', ri('vomit(?:ed|ing)? blood|blood in (?:your |the )?vomit|রক্তবমি|রক্ত বমি|खून की उल्टी|उल्टी में खून')],
  ['black or bloody stool', ri('black stool|blood in (?:your |the )?stool|কালো পায়খানা|মলে রক্ত|काला मल|मल में खून')],
  ['worsening', ri('getting worse|worsening|steadily worse|\\bworse\\b|বাড়ছে|খারাপ হচ্ছে|बढ़ रहा|बढ़ती|बिगड़')],
  ['high fever', ri('high fever|very high|খুব জ্বর|তেজ জ্বর|तेज़ बुखार|तेज बुखार')],
  ['measured temperature', ri('thermometer|থার্মোমিটার|थर्मामीटर')],
  ['severe abdominal pain', ri('severe (?:abdominal|stomach|belly) pain|পেটে প্রচণ্ড ব্যথা|पेट में तेज़ दर्द')],
  ['dehydration', ri('urine|passing less|dry mouth|প্রস্রাব|पेशाब')],
  ['seizure', ri('seizure|fit\\b|convuls|খিঁচুনি|दौरा|झटके')],
];
const PER_SYMPTOM = new Set(['worsening']);
const SENTENCE = ri('[.;!?।]+|\\s+(?:but|though|although|however|তবে|কিন্তু|लेकिन|पर)\\s+');
const LIST = ri('[,]+|\\s+(?:and|or|আর|বা|और|या)\\s+');
const AFFIRM = ri("\\b(?:i (?:do |did )?(?:have|get|feel|felt|had|notice)|there is|there was|it does|it did)\\b|আছে|हो रहा|होता");
const NEG = ri("\\b(?:no|not|never|nothing|none|nope|neither|nor|without|dont|didnt|doesnt|havent|hasnt|isnt|wasnt|cant|wont|arent)\\b|n't\\b|নেই|নাই|হয়নি|হয় নি|করিনি|না(?![\\u0980-\\u09FF])|নি(?![\\u0980-\\u09FF])|नहीं|नही|ना(?![\\u0900-\\u097F])|\\bnahi");
const YES = ri('^\\s*(?:yes|yeah|yep|yup|i do|i have|it is|it did|it has|true|হ্যাঁ|হাঁ|হুম|হ্যা|हाँ|हां|जी हाँ|हा(?![\\u0900-\\u097F]))');

const LABEL_BN = new Map(Object.entries({ 'rash': 'শরীরে লাল দাগ', 'bleeding': 'রক্তপাত', 'stiff neck': 'ঘাড় শক্ত হওয়া',
  'sudden severe headache': 'হঠাৎ তীব্র মাথাব্যথা', 'vision change': 'চোখে দেখার সমস্যা',
  'one-sided weakness or numbness': 'এক পাশে দুর্বলতা বা অবশ ভাব', 'confusion or drowsiness': 'বিভ্রান্তি বা ঝিমুনি',
  'fainting': 'অজ্ঞান হওয়া', 'chest pain': 'বুকে ব্যথা', 'breathlessness': 'শ্বাসকষ্ট', 'weight loss': 'ওজন কমে যাওয়া',
  'vomiting blood': 'রক্তবমি', 'black or bloody stool': 'কালো বা রক্তমাখা পায়খানা', 'worsening': 'ক্রমশ বেড়ে চলা',
  'high fever': 'খুব বেশি জ্বর', 'severe abdominal pain': 'পেটে তীব্র ব্যথা', 'dehydration': 'জলশূন্যতা', 'seizure': 'খিঁচুনি' }));
const LABEL_HI = new Map(Object.entries({ 'rash': 'शरीर पर दाने', 'bleeding': 'खून आना', 'stiff neck': 'गर्दन में अकड़न',
  'sudden severe headache': 'अचानक तेज़ सिरदर्द', 'vision change': 'देखने में दिक्कत',
  'one-sided weakness or numbness': 'एक तरफ कमज़ोरी या सुन्नपन', 'confusion or drowsiness': 'भ्रम या सुस्ती',
  'fainting': 'बेहोशी', 'chest pain': 'सीने में दर्द', 'breathlessness': 'सांस फूलना', 'weight loss': 'वज़न घटना',
  'vomiting blood': 'खून की उल्टी', 'black or bloody stool': 'काला या खूनी मल', 'worsening': 'लगातार बिगड़ना',
  'high fever': 'बहुत तेज़ बुखार', 'severe abdominal pain': 'पेट में तेज़ दर्द', 'dehydration': 'पानी की कमी', 'seizure': 'दौरा' }));
const LABEL_EN = new Map(Object.entries({ 'worsening': 'getting steadily worse', 'high fever': 'a fever this high' }));

export const QuestionTopics = {
  TOPICS,
  of(text: string): Set<string> { return new Set(TOPICS.filter(([, r]) => r.containsMatchIn(text)).map(([t]) => t)); },
  covered(question: string, asked: Set<string>): boolean {
    const t = QuestionTopics.of(question);
    if (!t.size) return false;
    if (t.size === 1 && PER_SYMPTOM.has([...t][0])) return false;
    return [...t].every((x) => asked.has(x));
  },
  confirmed(question: string, answer: string): Set<string> {
    const asked = QuestionTopics.of(question);
    if (!asked.size) return new Set();
    const out = new Set<string>();
    for (const sentence of SENTENCE.ksplit(answer)) {
      let denying = false;
      for (const c of LIST.ksplit(sentence).map((x) => x.trim()).filter((x) => x.length > 0)) {
        const neg = NEG.containsMatchIn(c);
        if (neg) denying = true; else if (YES.containsMatchIn(c) || AFFIRM.containsMatchIn(c)) denying = false;
        const named = [...QuestionTopics.of(c)].filter((t) => asked.has(t));
        if (named.length) { if (!neg && !denying) named.forEach((n) => out.add(n)); continue; }
        if (asked.size === 1 && YES.containsMatchIn(c) && !neg) asked.forEach((a) => out.add(a));
      }
    }
    return out;
  },
  label(topic: string, lang: string): string {
    const m = lang === 'bn' ? LABEL_BN : lang === 'hi' ? LABEL_HI : LABEL_EN;
    return m.get(topic) ?? topic;
  },
  warningLine(topics: string[], lang: string): string {
    const list = topics.map((t) => QuestionTopics.label(t, lang)).join(', ');
    if (lang === 'bn') return `${list} একটি সতর্কতার লক্ষণ, তাই আজই একজন ডাক্তার দেখান।`;
    if (lang === 'hi') return `${list} एक चेतावनी का संकेत है, इसलिए आज ही डॉक्टर को दिखाएँ।`;
    return `${capitalize(list)} is a warning sign, so please see a doctor today.`;
  },
};

// ---------------------------------------------------------------- Differential.kt
export interface PossibleCondition {
  name: string;
  nameEn: string;
  likelihood: string | null;
  urgency: string | null;
  supporting: string[];
  against: string[];
}
export function possibleCondition(p: Partial<PossibleCondition> & { name: string }): PossibleCondition {
  return { nameEn: p.name, likelihood: 'moderate', urgency: null, supporting: [], against: [], ...p };
}
export interface DifferentialItem { condition: PossibleCondition; trend: string; status: string }
export interface WorkingDifferential {
  conditions: DifferentialItem[];
  updatedThisTurn: boolean;
  changed: boolean;
  stage: string | null;
  note: string;
}
export const DIFF_NOTE = 'Possibilities that match your symptoms so far. A doctor confirms after examination.';
export interface RoutingSaid { doctor: string; tests: string[]; urgency: string | null }

const WSR = rx('\\s+');
const PAREN = rx('\\s*\\([^()]*\\)');
const dkey = (c: PossibleCondition) => (c.nameEn || c.name).trim().toLowerCase();
function canon(k: string): string {
  let s = k;
  for (const q of CD.QUALIFIERS) s = s.split(q).join('');
  return WSR.ksplit(s.split('(').join(' ').split(')').join(' ')).filter((x) => x.length > 0).join(' ');
}
function dmatch(k: string, keys: Iterable<string>): string | null {
  const ck = canon(k);
  for (const o of keys) {
    const co = canon(o);
    if (ck === co || (ck.length > 4 && co.includes(ck)) || (co.length > 4 && ck.includes(co))) return o;
  }
  return null;
}
const shortName = (name: string) => PAREN.replace(name, '').trim();
const URGENCY_RANK = new Map([['routine', 0], ['soon', 1], ['priority', 2], ['urgent', 3], ['emergency', 4]]);

export const Differential = {
  previousDifferential(assistantTurns: Array<[WorkingDifferential | null, PossibleCondition[]]>): PossibleCondition[] {
    for (const [wd, conds] of [...assistantTurns].reverse()) {
      if (wd && wd.conditions.length) return wd.conditions.filter((c) => c.status !== 'less_likely').map((c) => c.condition);
      const named = conds.filter((c) => dkey(c).length > 0);
      if (named.length) return named;
    }
    return [];
  },

  build(current: PossibleCondition[], previous: PossibleCondition[], stage: string | null = null, maxItems = 5): WorkingDifferential | null {
    const cur = current.filter((c) => dkey(c).length > 0);
    const prev = previous.filter((c) => dkey(c).length > 0);
    if (!prev.length && !cur.length) return null;
    const prevRank = new Map<string, number>();
    prev.forEach((c, i) => { if (!prevRank.has(dkey(c))) prevRank.set(dkey(c), i); });
    const out: DifferentialItem[] = [];
    const seen = new Set<string>();
    const source = cur.length ? cur : prev;
    source.forEach((c, i) => {
      const k = dkey(c);
      if (dmatch(k, seen) != null) return;
      seen.add(k);
      const pk = dmatch(k, prevRank.keys());
      if (pk != null) seen.add(pk);
      const trend = !cur.length ? 'same' : pk == null ? 'new' : i < prevRank.get(pk)! ? 'up' : i > prevRank.get(pk)! ? 'down' : 'same';
      out.push({ condition: { ...c, likelihood: c.likelihood || 'moderate', supporting: c.supporting.slice(0, 4), against: c.against.slice(0, 3) },
        trend, status: 'active' });
    });
    if (cur.length) for (const c of prev) {
      if (dmatch(dkey(c), seen) == null && out.length < maxItems + 2) { seen.add(dkey(c)); out.push({ condition: c, trend: 'down', status: 'less_likely' }); }
    }
    const active = out.filter((x) => x.status === 'active').slice(0, maxItems);
    const less = out.filter((x) => x.status === 'less_likely').slice(0, 2);
    const changed = active.some((x) => ['new', 'up', 'down'].includes(x.trend)) || less.length > 0;
    return { conditions: [...active, ...less], updatedThisTurn: cur.length > 0, changed, stage, note: DIFF_NOTE };
  },

  differentialLine(wd: WorkingDifferential | null, lang: string, reply: string): string | null {
    if (!wd || !wd.changed) return null;
    const active = wd.conditions.filter((x) => x.status === 'active').slice(0, 2);
    if (!active.length) return null;
    const low = reply.toLowerCase();
    const lead = active[0].condition;
    if ([lead.name, lead.nameEn].some((n) => n.length > 0 && low.includes(n.toLowerCase().slice(0, 10)))) return null;
    const names = active.map((x) => x.condition.name || x.condition.nameEn);
    const joined = names.length === 1 ? names[0]
      : lang === 'bn' ? `${names[0]} বা ${names[1]}` : lang === 'hi' ? `${names[0]} या ${names[1]}` : `${names[0]} or ${names[1]}`;
    if (lang === 'bn') return `এখন পর্যন্ত যা বলেছেন, তাতে সবচেয়ে কাছাকাছি মিল ${joined}-এর সাথে। ডাক্তার পরীক্ষা করে নিশ্চিত করবেন।`;
    if (lang === 'hi') return `अब तक की बातों से यह सबसे ज़्यादा ${joined} से मेल खाता है। डॉक्टर जांच करके पक्का करेंगे।`;
    return `From what you've told me so far, this most closely matches ${joined}. A doctor can confirm it after an examination.`;
  },

  routingLine(routing: Routing | null, investigations: Investigation[], lang: string, reply: string,
    previouslySaid: RoutingSaid | null): [string | null, RoutingSaid | null] {
    if (!routing || routing.qualificationTier === 'emergency') return [null, null];
    const doctor = routing.doctorTitle.trim();
    if (!doctor) return [null, null];
    const qual = shortName(routing.recommendedQualification);
    const tests = routing.everyday ? [] : investigations.filter((i) => ['Routine', 'Urgent'].includes(i.priority) && i.name.length > 0).map((i) => shortName(i.name)).slice(0, 3);
    const said: RoutingSaid = { doctor, tests, urgency: routing.urgency };
    if (!Differential.changed(previouslySaid, said)) return [null, previouslySaid];
    const nameDoctor = !reply.toLowerCase().includes(shortName(doctor).split(' ')[0].toLowerCase());
    if (routing.everyday) return [nameDoctor ? RoutingData.EVERYDAY_LINE.get(lang) ?? RoutingData.EVERYDAY_LINE.get('en')! : null, said];
    const urgent = routing.urgency === 'priority';
    const parts: string[] = [];
    if (lang === 'bn') {
      const w = urgent ? 'আগামী ২৪–৪৮ ঘণ্টার মধ্যে' : 'এক সপ্তাহের মধ্যে';
      if (nameDoctor) parts.push(`${w} একজন ${doctor} (${qual}) দেখান।`);
      if (tests.length) parts.push(`যে পরীক্ষাগুলো সাহায্য করতে পারে: ${tests.join(', ')}।`);
    } else if (lang === 'hi') {
      const w = urgent ? 'अगले 24–48 घंटों में' : 'एक हफ़्ते के अंदर';
      if (nameDoctor) parts.push(`${w} किसी ${doctor} (${qual}) को दिखाएँ।`);
      if (tests.length) parts.push(`ये जाँचें मदद कर सकती हैं: ${tests.join(', ')}।`);
    } else {
      const w = urgent ? 'within the next 24–48 hours' : 'within the next week';
      if (nameDoctor) parts.push(routing.confidence === 'best_guess'
        ? `The most suitable doctor is a ${doctor} (${qual}) — please see one ${w}.` : `Please see a ${doctor} (${qual}) ${w}.`);
      if (tests.length) parts.push(`Tests that may help: ${tests.join(', ')}.`);
    }
    const line = parts.join(' ').trim();
    return [line || null, said];
  },

  routingSaidFor(routing: Routing | null, investigations: Investigation[]): RoutingSaid | null {
    if (!routing || routing.qualificationTier === 'emergency') return null;
    const doctor = routing.doctorTitle.trim();
    if (!doctor) return null;
    const tests = routing.everyday ? [] : investigations.filter((i) => ['Routine', 'Urgent'].includes(i.priority) && i.name.length > 0).map((i) => shortName(i.name)).slice(0, 3);
    return { doctor, tests, urgency: routing.urgency };
  },

  changed(before: RoutingSaid | null, now: RoutingSaid | null): boolean {
    if (!now) return false;
    if (!before) return true;
    if (before.doctor !== now.doctor) return true;
    const bs = new Set(before.tests); const ns = new Set(now.tests);
    const sameSet = bs.size === ns.size && [...bs].every((t) => ns.has(t));
    if (!sameSet && !now.tests.every((t) => bs.has(t))) return true;
    const b = URGENCY_RANK.get(before.urgency ?? '') ?? 0; const n = URGENCY_RANK.get(now.urgency ?? '') ?? 0;
    return before.urgency != null && n > b;
  },

  weaveIntoReply(reply: string, line: string | null): string {
    if (!line) return reply;
    const text = reply.trimEnd();
    const base = QuestionLoop.dropTrailingQuestions(text);
    const tail = text.startsWith(base) ? text.substring(base.length).trim() : '';
    return `${base}\n\n${line}` + (tail ? ` ${tail}` : '');
  },
};
