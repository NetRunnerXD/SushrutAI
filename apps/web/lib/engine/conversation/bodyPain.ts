// Port of BodyPain.kt: everyday pain wording rewritten to the phrases the clinical rules know.
const PARTS = new Map<string, string>([
  ['lower back', 'back pain'], ['back', 'back pain'], ['neck', 'neck pain'],
  ['knees', 'knee pain'], ['knee', 'knee pain'], ['joints', 'joint pain'], ['joint', 'joint pain'],
  ['shoulders', 'shoulder joint pain'], ['shoulder', 'shoulder joint pain'], ['hips', 'hip joint pain'], ['hip', 'hip joint pain'],
  ['ankles', 'ankle joint pain'], ['ankle', 'ankle joint pain'], ['wrists', 'wrist joint pain'], ['wrist', 'wrist joint pain'],
  ['elbows', 'elbow joint pain'], ['elbow', 'elbow joint pain'],
  ['legs', 'leg muscle pain'], ['leg', 'leg muscle pain'], ['calf', 'leg muscle pain'],
  ['arms', 'arm muscle pain'], ['arm', 'arm muscle pain'], ['muscles', 'muscle pain'],
]);
const PART = [...PARTS.keys()].join('|');
const WHO = '(?:my|the|both|his|her|their|our|left|right|both of my|\\s)*';
const PAIN = '(?:pain|pains|ache|aches|aching|soreness|discomfort)';
const PAIN_IN = new RegExp(`\\b${PAIN}\\s+(?:in|on|around|at)\\s+${WHO}\\b(${PART})\\b`, 'gi');
const PART_HURTS = new RegExp(`\\b(?:${WHO})\\b(${PART})\\s+(?:is\\s+|are\\s+|has\\s+been\\s+|have\\s+been\\s+|keeps\\s+)?` +
  '(?:hurts?|hurting|aches?|aching|paining|pains|sore|swollen and painful)\\b', 'gi');
const PART_ACHE = new RegExp(`\\b(${PART})\\s*(?:ache|aches|soreness)\\b`, 'gi');
const AREA_HURTS = new RegExp(`\\b(?:it|this)\\s+hurts\\s+(?:in|at)\\s+${WHO}\\b(${PART})\\b`, 'gi');
const NATIVE: Array<[RegExp, string]> = [
  [/হাঁটু(?:তে|র|গুলো|দুটো)?\s*(?:খুব\s*)?ব্যথা/gu, 'knee pain'],
  [/(?:গাঁট|গাঁটে|জয়েন্ট|জয়েন্টে)\s*(?:খুব\s*)?ব্যথা/gu, 'joint pain'],
  [/কাঁধ(?:ে)?\s*(?:খুব\s*)?ব্যথা/gu, 'shoulder joint pain'],
  [/পিঠ(?:ে)?\s*(?:খুব\s*)?ব্যথা/gu, 'back pain'],
  [/घुटन(?:े|ों)\s*(?:में\s*)?दर्द/gu, 'knee pain'],
  [/जोड़ों\s*(?:में\s*)?दर्द/gu, 'joint pain'],
  [/कंधे\s*(?:में\s*)?दर्द/gu, 'shoulder joint pain'],
  [/पीठ\s*(?:में\s*)?दर्द/gu, 'back pain'],
];
export const BodyPain = {
  normalise(text: string): string {
    let t = text;
    for (const re of [PAIN_IN, PART_HURTS, AREA_HURTS, PART_ACHE]) t = t.replace(re, (m, g1: string) => PARTS.get(g1.toLowerCase()) ?? m);
    for (const [re, canon] of NATIVE) t = t.replace(re, (m) => `${m} (${canon})`);
    return t;
  },
};
