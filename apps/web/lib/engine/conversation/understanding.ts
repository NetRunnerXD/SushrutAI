// Port of Understanding.kt: guided mode step 1, the model restates what the person said; checked here, never trusted blindly.
import { SymptomExtractor } from '../clinical/extract.ts';
import { LocalDateTime } from '../clinical/kt.ts';
import { BodyPain } from './bodyPain.ts';

export interface UnderstandingResult { restated: string; age: number | null }
const ALARMING = new Set(['chest pain', 'shortness of breath', 'fainting', 'palpitations', 'vision darkening',
  'difficulty swallowing', 'vomiting', 'rash', 'fever', 'abdominal pain', 'headache', 'blood in urine']);

export const Understanding = {
  prompt(text: string, lastQuestion: string | null): string {
    const l: string[] = [
      'You rewrite what a patient just said into plain clinical English for a rules engine. You never diagnose, advise or add anything they did not say.',
      'RULES:',
      '- Short sentences in English, whatever language they spoke.',
      `- Name each complaint with one of these exact phrases when it fits: ${SymptomExtractor.knownNames().join(', ')}. Otherwise use plain common words such as 'difficulty urinating', 'foamy urine', 'leg pain', 'swelling in the feet'.`,
      "- Keep where it is and what it is like ('pain in the left knee', 'burning pain').",
      "- A duration is the final one they meant, as a number and unit: 'for 3 weeks'. If they corrected themselves keep only the correction. 'A few weeks' becomes 'for about 3 weeks'.",
      "- An age is written only as 'Age N years old.' and is never a duration.",
      "- Denials stay denials: 'No chest pain.'",
      "- If they answered the question below, write the answer as a full sentence that names what was asked ('Yes, swelling in the feet.', 'No fever.', 'Eating makes the stomach pain worse.').",
      "- Measurements keep their units ('Temperature 102 F').",
      '- A question they ask stays a question, at the end.',
      'Return JSON: {"restated": string, "age": integer or null}.',
    ];
    if (lastQuestion && lastQuestion.trim()) l.push(`QUESTION THEY WERE ANSWERING: ${lastQuestion}`);
    return l.join('\n') + '\nPATIENT SAID: ' + text.trim();
  },

  parse(raw: string | null | undefined, original: string, lastQuestion: string | null, now: LocalDateTime = LocalDateTime.now(),
    reported: Set<string> = new Set()): UnderstandingResult | null {
    if (raw == null) return null;
    let o: any;
    try {
      let s = raw.trim();
      if (s.startsWith('```json')) s = s.slice(7);
      if (s.endsWith('```')) s = s.slice(0, -3);
      o = JSON.parse(s.trim());
    } catch { return null; }
    if (!o || typeof o !== 'object' || Array.isArray(o)) return null;
    const restated = (o.restated == null ? '' : String(o.restated)).trim().replace(/\s+/gu, ' ');
    if (!restated || restated.length > Math.max(400, original.length * 3)) return null;
    const names = (t: string) => SymptomExtractor.extract(t, now).symptoms.map((s) => s.name);
    const said = new Set([...names(BodyPain.normalise(original)), ...(lastQuestion ? names(lastQuestion) : [])]);
    const restEx = SymptomExtractor.extract(restated, now);
    if (restEx.symptoms.map((s) => s.name).filter((n) => !said.has(n)).some((n) => ALARMING.has(n))) return null;
    const deniedNow = new Set(restEx.negatedSymptoms.map((s) => s.name));
    const origEx = SymptomExtractor.extract(BodyPain.normalise(original), now);
    const askedAbout = lastQuestion ? (() => { const e = SymptomExtractor.extract(lastQuestion, now); return [...e.symptoms, ...e.negatedSymptoms].map((s) => s.name); })() : [];
    for (const n of deniedNow) {
      if ((origEx.symptoms.some((s) => s.name === n) && !origEx.negatedSymptoms.some((s) => s.name === n)) ||
        (reported.has(n) && !askedAbout.includes(n))) return null;
    }
    const age = typeof o.age === 'number' && Number.isInteger(o.age) && o.age >= 0 && o.age <= 120 ? o.age : null;
    return { restated, age };
  },
};
