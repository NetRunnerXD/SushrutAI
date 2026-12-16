// Port of ConsultationEngineTest.kt, PersonaTest.kt and OpeningTest.kt. Run: node --test --no-warnings conversation.test.ts
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { LocalDateTime } from '../clinical/kt.ts';
import { diagnoseDepthOf } from '../clinical/diagnosticFlow.ts';
import { ConsultationEngine, type TurnOutput } from './consultationEngine.ts';
import { Persona } from './persona.ts';
import { Prompts, modelAnswer } from './ai.ts';
import { Languages } from './languages.ts';
import { engineState, profileFacts, type ChatTurn, type ConditionDto, type EngineState, type ProfileFacts } from './models.ts';

const cond = (name: string, likelihood: string | null = null, supporting: string[] = []): ConditionDto =>
  ({ name, nameEn: name, likelihood, trend: 'same', status: 'active', supporting });

function play(lang: string, msgs: string[], o: { profile?: ProfileFacts; now?: LocalDateTime; depth?: unknown } = {}): TurnOutput[] {
  const hist: ChatTurn[] = []; let state = engineState();
  const now = o.now ?? new LocalDateTime(2026, 11, 28, 12, 0);
  return msgs.map((m, i) => {
    const out = ConsultationEngine.turn({ text: m, lang, history: [...hist], state, profile: o.profile, now, depth: o.depth ?? null });
    hist.push({ id: `u${i}`, role: 'user', text: m, at: i * 2, classification: out.patientClassification });
    hist.push({ id: `a${i}`, role: 'assistant', text: out.reply, at: i * 2 + 1, cards: out.cards, classification: out.assistantClassification });
    state = out.state;
    return out;
  });
}
const now = new LocalDateTime(2026, 11, 28, 12, 0);
const prep = (text: string, lang = 'en', history: ChatTurn[] = [], state: EngineState = engineState()) =>
  ConsultationEngine.prepare({ text, lang, history, state, now });

// ---- ConsultationEngineTest
test('every non-closing reply ends with exactly one question', () => {
  for (const o of play('en', ['hello', 'I have been feeling dizzy for 3 days', 'mostly when I stand up', 'no, no chest pain'])) {
    assert.ok(o.reply.trimEnd().endsWith('?'), o.reply);
    assert.equal((o.reply.split('\n').pop()!.match(/\?/g) ?? []).length, 1, o.reply);
  }
});
test('symptom turn enters questioning with no action cards', () => {
  const o = play('en', ['I have been feeling dizzy for 3 days']).at(-1)!;
  assert.equal(o.state.phase, 'QUESTIONING');
  assert.equal(o.cards.doctor, null);
  assert.ok(!o.cards.conditions.length && !o.cards.tests.length && !o.cards.prohibitedFood.length && !o.cards.symptoms.length);
  assert.ok(o.cards.question);
  assert.equal(o.patientClassification.primaryCategory, 'SYMPTOM_REPORTING');
});
test('questions are not repeated across turns', () => {
  const keys = play('en', ['I have fever for 2 days', 'yes', 'no', 'not sure', 'maybe']).map((o) => o.cards.question?.key).filter(Boolean);
  assert.deepEqual(keys, [...new Set(keys)]);
});
test('emergency turn shows the emergency card', () => {
  const o = play('en', ["I have crushing chest pain going to my left arm and I'm sweating"]).at(-1)!;
  assert.ok(o.emergency); assert.ok(o.cards.emergency!.callNumbers.includes('108')); assert.ok(o.cards.question);
});
test('bengali consultation replies in bengali', () => {
  const o = play('bn', ['আমার কয়েকদিন ধরে মাথা ঘুরছে।']).at(-1)!;
  assert.ok(/[ঀ-৿]/.test(o.reply) && !o.reply.includes('ধন্যবাদ'), o.reply);
  assert.ok(o.cards.question);
});
test('age answer becomes a profile suggestion', () => {
  const outs = play('en', ['I have a headache since yesterday', 'yes', 'no', '45'], { profile: profileFacts({ sex: 'female' }) });
  const i = outs.map((o) => o.cards.question?.key).indexOf('profile_gap_age');
  if (i >= 0 && i + 1 < outs.length) assert.ok(outs[i + 1].suggestions.some((s) => s.kind === 'age' && s.value === '45'));
});
test('staged consultation concludes with cards and prohibited food, then post-conclusion and retrigger', () => {
  const hist: ChatTurn[] = []; let state = engineState();
  const model = modelAnswer({ reply: 'Based on your answers, this matches bronchitis.',
    conditions: [cond('Bronchitis', 'high', ['cough', 'wheezing']), cond('Asthma', 'low')],
    selfCare: ['Warm steam inhalation', 'Stay hydrated'], watchFor: ['Shortness of breath at rest'],
    prohibitedFood: ['Very cold drinks', 'Deep-fried oily foods'], provider: 'firebase', readyToConclude: true });
  const push = (i: number, m: string, o: TurnOutput) => {
    hist.push({ id: `u${i}`, role: 'user', text: m, at: 0, classification: o.patientClassification });
    hist.push({ id: `a${i}`, role: 'assistant', text: o.reply, at: 0, cards: o.cards, classification: o.assistantClassification });
    state = o.state;
  };
  ['cough for 3 weeks with wheezing at night', 'dry cough', 'moderate, disturbs sleep', 'worse in cold air'].forEach((m, i) => {
    const o = ConsultationEngine.compose(prep(m, 'en', [...hist], state), { ...model, reply: 'Thanks. Any more details?' });
    assert.equal(o.state.phase, 'QUESTIONING', `turn ${i + 1}`);
    assert.equal(o.cards.doctor, null); assert.ok(!o.cards.conditions.length && !o.cards.prohibitedFood.length); assert.ok(o.cards.question);
    push(i, m, o);
  });
  let concluded: TurnOutput | null = null;
  for (let i = 4; i < 14; i++) {
    const o = ConsultationEngine.compose(prep('no other symptoms', 'en', [...hist], state), model);
    push(i, 'no other symptoms', o);
    if (o.state.phase === 'CONCLUDED') { concluded = o; break; }
  }
  assert.ok(concluded, 'concluded within adaptive window');
  assert.ok(concluded.cards.doctor && concluded.cards.conditions.length && concluded.cards.tests.length);
  assert.deepEqual(concluded.cards.prohibitedFood, ['Very cold drinks', 'Deep-fried oily foods']);
  assert.equal(concluded.cards.question, null);
  const follow = ConsultationEngine.compose(prep('Can I drink warm water?', 'en', [...hist], state), modelAnswer({ reply: 'Yes, warm water is soothing.', provider: 'firebase' }));
  assert.equal(follow.state.phase, 'POST_CONCLUSION'); assert.equal(follow.cards.question, null); assert.equal(follow.cards.doctor, null);
  const re = ConsultationEngine.compose(prep('Now I suddenly have severe stomach pain and vomiting', 'en', [...hist], follow.state),
    modelAnswer({ reply: "I'm sorry to hear that. When did the stomach pain start?", provider: 'firebase' }));
  assert.equal(re.state.phase, 'QUESTIONING'); assert.equal(re.state.questionsAsked, 1); assert.ok(re.cards.question);
});
test('summary lists symptoms, doctor and tests', () => {
  const outs = play('en', ['cough for 3 weeks with wheezing at night', ...Array(14).fill('no')]);
  const hist: ChatTurn[] = [];
  outs.forEach((o, i) => { hist.push({ id: `u${i}`, role: 'user', text: 'x', at: 0 }); hist.push({ id: `a${i}`, role: 'assistant', text: o.reply, at: 0, cards: o.cards }); });
  const s = ConsultationEngine.summarize(hist, 'en');
  assert.equal(s.symptoms[0].name, 'cough'); assert.ok(s.doctor); assert.ok(!s.text.includes('diagnosis'));
});
test('no thanks during questioning does not end the conversation', () => {
  const o = play('en', ['I have a headache for 2 days', 'No, thanks']).at(-1)!;
  assert.equal(o.state.phase, 'QUESTIONING'); assert.ok(o.cards.question);
});
test('thirst and frequent urination triggers questioning', () => {
  const p = prep('I have been unusually thirsty and urinating frequently for the past few weeks, is something wrong with me?');
  assert.equal(p.phaseForTurn, 'QUESTIONING');
  const o = ConsultationEngine.compose(p, modelAnswer({ reply: "Let's check a few details. Do you feel burning when you urinate?", provider: 'firebase' }));
  assert.equal(o.state.phase, 'QUESTIONING'); assert.ok(o.cards.question);
});
test('uti with negated back pain routes to urologist', () => {
  const hist: ChatTurn[] = [{ id: 'u0', role: 'user', text: 'I am urinating frequently', at: 0 }, { id: 'a0', role: 'assistant', text: 'Any back pain?', at: 1 },
    { id: 'u1', role: 'user', text: 'No back pain', at: 2 }];
  const o = ConsultationEngine.compose(prep('Just mild burning', 'en', hist, engineState({ phase: 'QUESTIONING', questionsAsked: 13 })),
    modelAnswer({ reply: 'Your symptoms fit a urinary tract infection.', conditions: [cond('Urinary Tract Infection (UTI)', 'high')],
      prohibitedFood: ['Caffeine', 'Spicy foods'], readyToConclude: true, specialist: 'Urologist', provider: 'firebase' }));
  assert.equal(o.state.phase, 'CONCLUDED'); assert.equal(o.cards.doctor?.doctorTitle, 'Urologist');
});
test('unusual phrasing triggers questioning; conclusion maps specialties', () => {
  const p = prep("I've been experiencing blurred vision and eye strain for the past few days");
  assert.equal(p.phaseForTurn, 'QUESTIONING');
  assert.ok(ConsultationEngine.compose(p, modelAnswer({ reply: 'When did the blurred vision start?', provider: 'firebase' })).cards.question);
  const o2 = ConsultationEngine.compose(prep('irregular cycles', 'en', [], engineState({ phase: 'QUESTIONING', questionsAsked: 13 })),
    modelAnswer({ reply: 'This matches PCOS.', conditions: [cond('Polycystic Ovary Syndrome (PCOS)', 'high')], specialist: 'Gynaecologist', readyToConclude: true, provider: 'firebase' }));
  assert.equal(o2.state.phase, 'CONCLUDED'); assert.equal(o2.cards.doctor?.doctorTitle, 'Gynaecologist');
});

// ---- PersonaTest
test('closers', () => {
  for (const s of ['Thank you', 'thanks!', 'Thanks a lot doctor', 'thank you so much', 'ok thanks', 'ok bye', 'Bye', "that's all",
    'Thats all, thank you', 'nothing else', 'thx', 'ধন্যবাদ', 'অনেক ধন্যবাদ', 'আচ্ছা ধন্যবাদ', 'আর কিছু না', 'dhonnobad',
    'onek dhonnobad', 'shukriya', 'bahut bahut dhanyavad', 'धन्यवाद', 'ठीक है, शुक्रिया', "ok thank you, I'm feeling better now",
    'Thank you Sushrut AI 🙏', 'okay got it thanks', 'good night']) assert.ok(Persona.isCloser(s), `closer: ${s}`);
  for (const s of ['', 'ok', 'yes', 'thank you, but my headache is still there', 'thanks, what should I eat?', 'no more pain since yesterday',
    'I have fever for 3 days', 'ধন্যবাদ, কিন্তু মাথা ব্যথা কমেনি', 'thik ache', 'bye the way my knee hurts']) assert.ok(!Persona.isCloser(s), `not closer: ${s}`);
});
test('greetings', () => {
  for (const s of ['hello', 'Hi!', 'hey there', 'Namaste', 'namaskar doctor', 'হ্যালো', 'নমস্কার', 'नमस्ते जी', 'who are you?',
    'Who are you', 'what is your name', 'আপনি কে?', 'tumi ke', 'hello, how are you?', 'Good morning']) assert.ok(Persona.isGreeting(s), `greeting: ${s}`);
  for (const s of ['hi I have a headache', 'hello my stomach hurts', 'who is a cardiologist', 'ok', 'thank you', 'headache']) assert.ok(!Persona.isGreeting(s), `not greeting: ${s}`);
});
test('disclaimers removed', () => {
  assert.equal(Persona.stripDisclaimers('Rest and drink fluids. This is not a diagnosis.'), 'Rest and drink fluids.');
  assert.equal(Persona.stripDisclaimers('It could be a migraine — this is not a medical diagnosis.'), 'It could be a migraine.');
  assert.equal(Persona.stripDisclaimers('This is health information, not a diagnosis. See a doctor soon.'), 'See a doctor soon.');
  assert.equal(Persona.stripDisclaimers('From what you told me, it matches a viral fever, but this is not a confirmed diagnosis.'), 'From what you told me, it matches a viral fever.');
  assert.equal(Persona.stripDisclaimers('বিশ্রাম নিন। এটা রোগ নির্ণয় নয়।'), 'বিশ্রাম নিন।');
  assert.equal(Persona.stripDisclaimers('आराम करें। यह निदान नहीं है।'), 'आराम करें।');
  assert.equal(Persona.stripDisclaimers('Please rest. This is not medical advice.'), 'Please rest.');
  const plain = 'A doctor can confirm the diagnosis after an examination.';
  assert.equal(Persona.stripDisclaimers(plain), plain);
  assert.equal(Prompts.guard('Rest. This is not a diagnosis.')[0], 'Rest.');
});
test('intro and replies in every language', () => {
  for (const l of Languages.SUPPORTED) {
    assert.ok(Persona.intro(l).includes('Sushrut AI'), l); assert.ok(!Persona.closingReply(l).includes('?')); assert.equal(Persona.intro(l), Persona.greetingReply(l));
  }
  assert.ok(Prompts.system('en', true).includes('NO DISCLAIMERS'));
});
test('greeting gets identity and no cards', () => {
  const p = prep('hello'); assert.ok(p.greetingTurn); assert.ok(!p.wantsAi);
  const o = ConsultationEngine.compose(p, null);
  assert.equal(o.reply, Persona.greetingReply('en')); assert.equal(o.cards.question, null); assert.equal(o.cards.doctor, null);
  assert.equal(ConsultationEngine.compose(prep('নমস্কার', 'bn'), null).reply, Persona.greetingReply('bn'));
});
test('thank you ends without a question or cards', () => {
  const first = ConsultationEngine.turn({ text: 'I have had a headache for 2 days', lang: 'en', history: [], state: engineState(), now });
  const hist: ChatTurn[] = [{ id: 'u', role: 'user', text: 'I have had a headache for 2 days', at: 0, classification: first.patientClassification },
    { id: 'a', role: 'assistant', text: first.reply, at: 1, cards: first.cards, classification: first.assistantClassification }];
  for (const said of ['thank you', 'ok bye', 'ধন্যবাদ', 'dhonnobad']) {
    const p = prep(said, 'en', hist, first.state); assert.ok(p.closerTurn, said); assert.ok(!p.wantsAi);
    const o = ConsultationEngine.compose(p, null);
    assert.equal(o.reply, Persona.closingReply('en')); assert.equal(o.cards.question, null);
    assert.equal(ConsultationEngine.early(p, first.cards).symptoms.length, 0);
  }
});
test('emergency is never small talk', () => {
  const p = prep("thank you, but I have severe chest pain and can't breathe"); assert.ok(!p.smallTalk); assert.ok(p.emergency);
});

// ---- OpeningTest
const oProfile = profileFacts({ ageYears: 34, sex: 'male' });
const oNow = new LocalDateTime(2026, 12, 8, 12, 0);
const playO = (lang: string, ...msgs: string[]) => play(lang, msgs, { profile: oProfile, now: oNow, depth: diagnoseDepthOf('short') });
test('vague openers get the topic question', () => {
  for (const m of ['I am not feeling well', "I'm not feeling well today", 'something is wrong with me', 'I feel off since yesterday',
    'my body feels strange', 'I feel unwell', 'I need help', "I don't feel good"]) {
    const o = playO('en', m)[0];
    assert.equal(o.cards.question?.key, 'opening_topic', m);
    for (const c of ['Fever', 'Pain', 'Sleep or mood', 'Something else']) assert.ok(o.cards.question!.quickReplies.includes(c), m);
    assert.equal(o.state.phase, 'IDLE'); assert.equal(o.state.questionsAsked, 0);
    assert.ok(!/blood pressure|medicine|chest pain|when did/i.test(o.reply), m);
  }
});
test('hindi and bengali openers', () => {
  for (const [l, m] of [['hi', 'मेरी तबीयत ठीक नहीं है'], ['hi', 'tabiyat theek nahi lag rahi'], ['hi', 'कुछ अच्छा नहीं लग रहा'],
    ['bn', 'আমার শরীর ভালো লাগছে না'], ['bn', 'শরীরটা খারাপ'], ['bn', 'shorir bhalo nei']]) {
    const o = playO(l, m)[0]; assert.equal(o.cards.question?.key, 'opening_topic', m); assert.equal(o.state.phase, 'IDLE');
  }
  assert.ok(playO('hi', 'मेरी तबीयत ठीक नहीं है')[0].cards.question!.quickReplies.includes('बुखार'));
  assert.ok(playO('bn', 'আমার শরীর ভালো লাগছে না')[0].cards.question!.quickReplies.includes('জ্বর'));
});
test('someone else unwell', () => { const o = playO('en', "my mother isn't well")[0]; assert.equal(o.cards.question?.key, 'opening_topic'); assert.ok(o.reply.includes('them'), o.reply); });
test('topic starts the interview; opening not counted', () => {
  const outs = playO('en', 'I am not feeling well', 'Fever', 'no', 'no', 'no', 'no', 'no', 'no');
  assert.equal(outs[1].state.phase, 'QUESTIONING'); assert.equal(outs[1].state.questionsAsked, 1);
  const c = outs.findIndex((o) => o.state.phase === 'CONCLUDED'); assert.ok(c >= 5 && c <= 6, String(outs.map((o) => o.state.phase)));
});
test('pain asks where', () => {
  const outs = playO('en', "I'm not feeling well", 'Pain', 'Back pain');
  assert.equal(outs[1].cards.question?.key, 'opening_pain_where'); assert.ok(outs[1].cards.question!.quickReplies.includes('Headache'));
  assert.equal(outs[1].state.questionsAsked, 0); assert.equal(outs[2].state.phase, 'QUESTIONING');
});
test('no twice ends gently', () => {
  const outs = playO('en', "I'm not feeling well", 'no', 'nothing really');
  assert.equal(outs[1].cards.question?.key, 'opening_retry'); assert.equal(outs[2].cards.question, null);
  assert.ok(!outs[2].reply.trimEnd().endsWith('?')); assert.equal(outs[2].state.phase, 'IDLE');
});
test('no after greeting gets no onset question', () => {
  const o = playO('en', 'hi doctor', 'no').at(-1)!; assert.ok(!/when did|first start/i.test(o.reply), o.reply); assert.equal(o.cards.question, null);
});
test('still vague runs body-system check', () => {
  const outs = playO('en', 'I am not feeling well', 'not sure, just unwell', 'no', 'no');
  assert.equal(outs[1].state.phase, 'QUESTIONING');
  assert.deepEqual(outs.slice(1).map((o) => o.cards.question?.key).filter(Boolean).slice(0, 2), ['sweep_fever', 'sweep_pain']);
  assert.equal(outs[1].state.questionsAsked, 1);
});
test('fever found by the check becomes the complaint', () => {
  const keys = playO('en', 'I am not feeling well', 'not sure', 'yes I have fever since 2 days', 'no').map((o) => o.cards.question?.key);
  assert.ok(keys.includes('rf_fever_meningitis_dengue') || keys.includes('fever_measured_temp'), String(keys));
});
test('sleep or mood', () => { const outs = playO('en', "I don't feel good", 'Sleep or mood'); assert.equal(outs[1].state.phase, 'QUESTIONING'); assert.equal(outs[1].cards.question?.key, 'sleep_mood_detail'); });
test('something else asks for own words', () => {
  const outs = playO('en', 'I feel unwell', 'Something else', 'my eyes are itchy and watering');
  assert.equal(outs[1].cards.question?.key, 'opening_describe'); assert.equal(outs[1].state.questionsAsked, 0); assert.equal(outs[2].state.phase, 'QUESTIONING');
});
test('warning sign in vague opener escalates', () => { const o = playO('en', "I'm not feeling well and I can't breathe properly")[0]; assert.ok(o.emergency); assert.notEqual(o.cards.question?.key, 'opening_topic'); });
test('named symptom skips the opening', () => {
  const o = playO('en', 'I am not feeling well, I have a headache since morning')[0];
  assert.equal(o.state.phase, 'QUESTIONING'); assert.ok(!o.cards.question?.key?.startsWith('opening_'));
});
test('plain unwellness does not open with BP medicines', () => {
  const keys = playO('en', 'I am not feeling well', 'not sure', 'no', 'no', 'no').map((o) => o.cards.question?.key).filter(Boolean);
  assert.ok(!keys.slice(0, 4).includes('ortho_bp_sugar_meds'), String(keys));
});
