// Port of ServerAiProvider.answer (Android): the model step goes to our API with the device's checked facts in the
// history and `client_interview: true`, so the server only writes the reply (and keeps the chat) while this
// browser runs the interview, safety and cards.
import { api, postSSE } from '../../api.ts';
import { Prompts, modelAnswer, type AiFailure, type AiRequest, type ModelAnswer } from './ai.ts';
import type { ConditionDto, SourceDto } from './models.ts';

export type AiResult = { ok: true; answer: ModelAnswer } | { ok: false; reason: AiFailure; detail: string };

let sessionId: string | null = null;
let sessionLang: string | null = null;

/** The chat session the relay writes into; reuses the page's session when it has one. */
export function useSession(id: string | null, lang: string) { sessionId = id; sessionLang = id ? lang : null; }

async function session(lang: string): Promise<string> {
  if (sessionId && sessionLang === lang) return sessionId;
  const s = await api<{ id: string }>('/chat/sessions', { method: 'POST', body: JSON.stringify({ lang }) });
  sessionId = s.id; sessionLang = lang;
  return s.id;
}
export const currentSession = () => sessionId;

const looksComplete = (reply: string) => reply.trim().split(/\s+/).length >= 4;

/** Maps the backend `answer` payload ({reply, structured{possible_conditions, self_care, watch_for, tips}}). */
export function parseAnswer(o: any): ModelAnswer | null {
  const reply = typeof o?.reply === 'string' && looksComplete(o.reply) ? o.reply : null;
  if (!reply) return null;
  const st = o.structured ?? {};
  const strings = (k: string): string[] => (Array.isArray(st[k]) ? st[k].filter((x: unknown) => typeof x === 'string') : []);
  const conditions: ConditionDto[] = (Array.isArray(st.possible_conditions) ? st.possible_conditions : [])
    .filter((c: any) => c && typeof c.name === 'string')
    .map((c: any) => ({ name: c.name, nameEn: c.name_en ?? c.name, likelihood: c.likelihood ?? null, trend: 'same', status: 'active',
      supporting: Array.isArray(c.supporting) ? c.supporting.filter((x: unknown) => typeof x === 'string') : [] }));
  const sources: SourceDto[] = (Array.isArray(o.citations) ? o.citations : [])
    .filter((c: any) => c && typeof c.title === 'string' && c.title.trim())
    .map((c: any) => ({ n: Number(c.n) || 0, title: c.title, url: c.url && c.url !== 'null' ? c.url : null }));
  const selfCare = strings('self_care');
  // Same fields as the phone reads: the engine, not the server, decides the doctor, the food list and when to conclude
  return modelAnswer({ reply, conditions, selfCare: selfCare.length ? selfCare : strings('tips'), watchFor: strings('watch_for'),
    provider: 'server', model: o.model ?? null, sources });
}

/** One model answer for [request]; [onDraft] gets the reply as it streams. Never throws. */
export async function answer(request: AiRequest, onDraft?: (text: string) => void, signal?: AbortSignal): Promise<AiResult> {
  const facts = (Prompts.context(request.profile, request.facts) + '\n' + Prompts.style(request.style) + '\n' + Prompts.language(request.lang)).slice(0, 7900);
  const body = {
    text: request.text, lang: request.lang,
    history: [
      ...request.history.slice(-12).map((t) => ({ role: t.role, content: t.text.slice(0, 7900) })),
      { role: 'user', content: facts }, { role: 'assistant', content: 'Understood.' },
    ],
    channel: 'text', context_scope: 'chat', client_interview: true,
  };
  let result: AiResult | null = null;
  for (let attempt = 0; attempt < 2 && result == null; attempt++) {
    try {
      const sid = await session(request.lang);
      await postSSE(`/chat/sessions/${sid}/messages`, body, (ev, o) => {
        if (ev === 'delta' && typeof o?.text === 'string') onDraft?.(o.text);
        else if (ev === 'answer') {
          if (o?.structured?._truncated === true || o?.structured?._truncated === 'true') result = { ok: false, reason: 'BAD_RESPONSE', detail: "the AI's answer was cut off" };
          else { const a = parseAnswer(o); result = a ? { ok: true, answer: a } : { ok: false, reason: 'BAD_RESPONSE', detail: "the AI's answer was empty or incomplete" }; }
        } else if (ev === 'error') result = { ok: false, reason: 'SERVER_ERROR', detail: [o?.message, o?.hint].filter(Boolean).join(' — ') };
      }, signal);
      result ??= { ok: false, reason: 'BAD_RESPONSE', detail: 'the AI sent no answer' };
    } catch (e: any) {
      if (e?.name === 'AbortError') return { ok: false, reason: 'OFFLINE', detail: 'stopped' };
      if (e?.status === 404 && attempt === 0) { sessionId = null; continue; }  // the session was deleted: make a new one
      const offline = typeof navigator !== 'undefined' && !navigator.onLine;
      result = { ok: false, reason: offline ? 'OFFLINE' : 'SERVER_ERROR', detail: e?.message ?? String(e) };
    }
  }
  return result!;
}
