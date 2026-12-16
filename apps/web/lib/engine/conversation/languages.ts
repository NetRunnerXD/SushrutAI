// Port of Languages.kt.
export interface Lang { code: string; english: string; native: string }
export const ALL_LANGS: Lang[] = [
  { code: 'en', english: 'English', native: 'English' }, { code: 'hi', english: 'Hindi', native: 'हिन्दी' },
  { code: 'bn', english: 'Bengali', native: 'বাংলা' }, { code: 'ta', english: 'Tamil', native: 'தமிழ்' },
  { code: 'te', english: 'Telugu', native: 'తెలుగు' }, { code: 'mr', english: 'Marathi', native: 'मराठी' },
  { code: 'gu', english: 'Gujarati', native: 'ગુજરાતી' }, { code: 'kn', english: 'Kannada', native: 'ಕನ್ನಡ' },
  { code: 'ml', english: 'Malayalam', native: 'മലയാളം' }, { code: 'or', english: 'Odia', native: 'ଓଡ଼ିଆ' },
  { code: 'pa', english: 'Punjabi', native: 'ਪੰਜਾਬੀ' }, { code: 'as', english: 'Assamese', native: 'অসমীয়া' },
];
const BLOCKS: Array<[number, number, string]> = [
  [0x0980, 0x09ff, 'bn'], [0x0900, 0x097f, 'hi'], [0x0b80, 0x0bff, 'ta'], [0x0c00, 0x0c7f, 'te'], [0x0a80, 0x0aff, 'gu'],
  [0x0c80, 0x0cff, 'kn'], [0x0d00, 0x0d7f, 'ml'], [0x0b00, 0x0b7f, 'or'], [0x0a00, 0x0a7f, 'pa'],
];
export const Languages = {
  ALL: ALL_LANGS,
  SUPPORTED: ALL_LANGS.map((l) => l.code),
  name: (code: string) => ALL_LANGS.find((l) => l.code === code)?.english ?? 'English',
  native: (code: string) => ALL_LANGS.find((l) => l.code === code)?.native ?? 'English',
  bcp47: (code: string) => (ALL_LANGS.some((l) => l.code === code) ? `${code}-IN` : 'en-IN'),
  hasEngineText: (code: string) => code === 'en' || code === 'bn' || code === 'hi',
  detect(text: string, fallback: string): string {
    const counts = new Map<string, number>();
    for (const ch of text) {
      const cp = ch.codePointAt(0)!;
      let script: string | null = null;
      if (cp < 0x80) script = /[A-Za-z]/.test(ch) ? 'en' : null;
      else {
        const b = BLOCKS.find(([lo, hi]) => cp >= lo && cp <= hi);
        if (b) script = b[2] === 'bn' ? (fallback === 'as' ? 'as' : 'bn') : b[2] === 'hi' ? (fallback === 'mr' ? 'mr' : 'hi') : b[2];
      }
      if (script) counts.set(script, (counts.get(script) ?? 0) + 1);
    }
    let best: [string, number] | null = null;
    for (const e of counts) if (!best || e[1] > best[1]) best = e;
    return !best || best[1] < 3 ? fallback : best[0];
  },
  forTurn: (text: string, selected: string, locked: boolean) => (locked ? selected : Languages.detect(text, selected)),
};
