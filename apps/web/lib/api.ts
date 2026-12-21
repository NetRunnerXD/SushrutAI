"use client";

// The API runs on the same machine as the web app. In the browser, reach it on the host the page was opened from:
// "localhost" on this PC, "192.168.x.y" on a phone over the home network. NEXT_PUBLIC_API_URL overrides it.
const API_PORT = process.env.NEXT_PUBLIC_API_PORT || "8787";
// Same clean-up as next.config.ts: a hosting dashboard value may lack "https://", have spaces or a trailing slash
function hostedApi(raw: string | undefined): string {
  let v = (raw ?? "").trim().replace(/^["']|["']$/g, "").replace(/\/+$/, "");
  if (!v) return "";
  if (!/^https?:\/\//i.test(v)) v = `https://${v}`;
  if (!/\/api\/v1$/.test(v)) v = `${v}/api/v1`;
  return v;
}
export const API = hostedApi(process.env.NEXT_PUBLIC_API_URL) || (typeof window !== "undefined"
  ? `${window.location.protocol}//${window.location.hostname}:${API_PORT}/api/v1`
  : `http://localhost:${API_PORT}/api/v1`);

/** API host root (no /api/v1). Health checks live here, e.g. GET /healthz. */
export function apiRoot(base: string = API): string {
  return String(base || "").replace(/\/api\/v1\/?$/, "");
}

type Tokens = { access_token: string; refresh_token: string; user_id: string; is_guest: boolean };
const KEY = "sushrut.auth";

// Tokens live in sessionStorage for guests (cleared when the tab closes) and localStorage for signed-in users.
export function getTokens(): Tokens | null {
  try {
    const raw = sessionStorage.getItem(KEY) ?? localStorage.getItem(KEY);
    return raw ? (JSON.parse(raw) as Tokens) : null;
  } catch {
    return null;
  }
}

export function setTokens(t: Tokens | null) {
  try {
    sessionStorage.removeItem(KEY);
    localStorage.removeItem(KEY);
    if (t) (t.is_guest ? sessionStorage : localStorage).setItem(KEY, JSON.stringify(t));
    if (typeof window !== "undefined") window.dispatchEvent(new Event("sushrut:auth-changed"));
  } catch {
    /* storage unavailable: session lives in memory only */
  }
}

// ---- active family profile: whose health data the app is showing (absent = the account holder)
export type ActiveProfile = { id: string; name: string; relation: string };
const PROFILE_KEY = "sushrut.profile";

export function getProfile(): ActiveProfile | null {
  try {
    const raw = localStorage.getItem(PROFILE_KEY);
    return raw ? (JSON.parse(raw) as ActiveProfile) : null;
  } catch {
    return null;
  }
}

/** This device remembers the open chat and check-up so a reload keeps them. They belong to one person: without this, the
 *  next profile (or the next person to use the phone) saw the last one's chat and could carry it on in the wrong record. */
const PERSONAL_KEYS = ["sushrut.emergencyCard", "sushrut.guided.current", "sushrut.consult.v1", "sushrut.consult.history.v1"];
export function forgetPerson() {
  try {
    PERSONAL_KEYS.forEach((k) => localStorage.removeItem(k));
    ["sushrut.activeSessionId", "sushrut.pendingAsk"].forEach((k) => sessionStorage.removeItem(k));
    Object.keys(sessionStorage).filter((k) => k.startsWith("sushrut.turns.")).forEach((k) => sessionStorage.removeItem(k));
  } catch { /* storage unavailable */ }
}

/** Switch profile and reload so every screen refetches that person's data. */
export function switchProfile(p: ActiveProfile | null, to = "/") {
  try {
    p ? localStorage.setItem(PROFILE_KEY, JSON.stringify(p)) : localStorage.removeItem(PROFILE_KEY);
  } catch { /* ignore */ }
  forgetPerson();
  location.href = to;
}

/** Authorization + the active family profile, for every request to the API. */
export function authHeaders(): Record<string, string> {
  const t = getTokens();
  const p = getProfile();
  return { ...(t ? { Authorization: `Bearer ${t.access_token}` } : {}), ...(p ? { "X-Profile-Id": p.id } : {}) };
}

/** Download an authenticated file (exports, calendar). */
export async function downloadFile(path: string, name: string) {
  const r = await authFetch(`${API}${path}`);
  if (!r.ok) throw new ApiError(r.status, r.statusText);
  const a = document.createElement("a");
  a.href = URL.createObjectURL(await r.blob());
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 10_000);
}

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

export const SERVICE_ERROR_EVENT = "sushrut:service-error";
export type ServiceErrorDetail = { service: string; reason: string; hint?: string; status?: number };

/** What a person reads when a request fails, in their language (set by I18nProvider). */
const errorText = { offline: "You are offline. Check your internet and try again.", server: "Something went wrong on our side. Please try again." };
export function setErrorText(x: Partial<typeof errorText>) { Object.assign(errorText, x); }

export function reportServiceFailure(detail: ServiceErrorDetail) {
  if (typeof window === "undefined") return;
  window.dispatchEvent(new CustomEvent<ServiceErrorDetail>(SERVICE_ERROR_EVENT, { detail }));
}

function serviceLabel(path: string): string {
  if (path.startsWith("/chat")) return "Chat & AI Model";
  if (path.startsWith("/tts") || path.startsWith("/stt") || path.startsWith("/voice")) return "Speech Service";
  if (path.startsWith("/clinical")) return "Clinical Context";
  if (path.startsWith("/me")) return "Profile & Settings API";
  return "Backend API";
}

// One refresh at a time: the refresh token rotates, so two parallel refreshes would spend it twice.
let refreshing: Promise<boolean> | null = null;
/** The last renewal could not be tried properly (no signal, server busy): the session may still be good. */
let refreshUnsure = false;
function refresh(): Promise<boolean> {
  refreshing ??= doRefresh().catch(() => { refreshUnsure = true; return false; }).finally(() => { refreshing = null; });
  return refreshing;
}

async function doRefresh(): Promise<boolean> {
  const t = getTokens();
  if (!t) return false;
  const r = await fetch(`${API}/auth/refresh`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ refresh_token: t.refresh_token }),
  });
  if (r.status === 429 || r.status >= 500) throw new ApiError(r.status, errorText.server);
  refreshUnsure = false;
  if (!r.ok) return false;
  const j = await r.json();
  setTokens({ ...t, access_token: j.access_token, refresh_token: j.refresh_token });
  return true;
}

/** fetch() for a raw response (images, files, streams) with the session headers; renews an expired token once. */
export async function authFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const open = () => fetch(url, { ...init, headers: { ...(init.headers as Record<string, string> | undefined), ...authHeaders() } });
  const r = await open();
  return r.status === 401 && (await refresh()) ? open() : r;
}

// ---- shared read cache: many components read the same data (settings is read by 13), so one page load used to
// ask the server for it up to 7 times. Reads of these paths share one request and its answer for a short while;
// any successful write, a sign-in change or a profile switch (which reloads the page) clears it.
const CACHE_TTL: [RegExp, number][] = [
  [/^\/voice\/engines$/, 10 * 60_000],
  [/^\/me\/tip$/, 10 * 60_000],
  [/^\/(consents|me\/(settings|profile|vitals|doses|care-schedule|follow-ups|medications|refills|checkins|timeline)|prescriptions|reports\/(labs|library)|chat\/sessions|medicines\/mine\/check)(\?.*)?$/, 20_000],
];
const BOOT_PATHS = new Set(["/consents", "/me/settings", "/me/profile", "/voice/engines"]);
const readCache = new Map<string, { at: number; ttl: number; p: Promise<unknown> }>();
export function clearApiCache() { readCache.clear(); }
if (typeof window !== "undefined") window.addEventListener("sushrut:auth-changed", clearApiCache);

/** Put an answer in the shared cache (used by the startup bundle so later reads need no request). */
export function primeApiCache(path: string, data: unknown) {
  const ttl = CACHE_TTL.find(([re]) => re.test(path))?.[1];
  if (ttl) readCache.set(cacheKey(path), { at: Date.now(), ttl, p: Promise.resolve(data) });
}
function cacheKey(path: string) { return `${getProfile()?.id ?? ""}|${path}`; }

export async function api<T = unknown>(path: string, init: RequestInit = {}, retry = true, silent = false): Promise<T> {
  const method = (init.method || "GET").toUpperCase();
  if (method !== "GET") {
    const out = await apiFetch<T>(path, init, retry, silent);
    readCache.clear();
    return out;
  }
  const ttl = CACHE_TTL.find(([re]) => re.test(path))?.[1];
  if (!ttl || init.signal) return apiFetch<T>(path, init, retry, silent);
  const key = cacheKey(path);
  if (BOOT_PATHS.has(path) && !readCache.has(key) && getTokens()) await loadBootstrap().catch(() => {});
  const hit = readCache.get(key);
  if (hit && Date.now() - hit.at < hit.ttl) return hit.p.then((d) => structuredClone(d) as T);
  const p = apiFetch<T>(path, init, retry, silent);
  readCache.set(key, { at: Date.now(), ttl, p });
  p.catch(() => { if (readCache.get(key)?.p === p) readCache.delete(key); });
  return p.then((d) => structuredClone(d) as T);
}

async function apiFetch<T>(path: string, init: RequestInit, retry: boolean, silent: boolean): Promise<T> {
  const headers = new Headers(init.headers);
  for (const [k, v] of Object.entries(authHeaders())) headers.set(k, v);
  if (init.body && !(init.body instanceof FormData)) headers.set("Content-Type", "application/json");
  let r: Response;
  try {
    r = await fetch(`${API}${path}`, { ...init, headers });
  } catch (e: any) {
    if (!silent && e?.name !== "AbortError") {
      reportServiceFailure({
        service: serviceLabel(path),
        reason: errorText.offline,
      });
    }
    if (e?.name === "AbortError") throw e;
    console.warn(`${serviceLabel(path)}: ${e?.message}`);
    throw new ApiError(0, errorText.offline);
  }
  if (r.status === 401 && retry && (await refresh())) return apiFetch<T>(path, init, false, silent);
  if (r.status === 401 && retry && refreshUnsure) throw new ApiError(0, errorText.server);   // not proof that the session ended
  if (r.status === 403 && retry && getProfile()) {
    // the family profile was removed (or belongs to an old guest session): fall back to the account holder
    const detail = await r.clone().json().catch(() => ({}));
    if (detail?.detail === "Not a profile you manage") {
      try { localStorage.removeItem(PROFILE_KEY); } catch { /* ignore */ }
      return apiFetch<T>(path, init, false, silent);
    }
  }
  if (!r.ok) {
    let msg = r.statusText;
    try {
      const j = await r.json();
      // a sentence written for people is shown; a validation dump or a server error is not
      msg = r.status < 500 && typeof j.detail === "string" ? j.detail : errorText.server;
    } catch { msg = errorText.server; }
    if (r.status >= 500 || msg === errorText.server) console.warn(`${serviceLabel(path)}: HTTP ${r.status}`);
    // Do not popup on 501 TTS fallback (expected when device speech synthesis handles playback)
    if (!silent && !(path.startsWith("/tts") && r.status === 501)) {
      reportServiceFailure({ service: serviceLabel(path), reason: msg || `HTTP ${r.status}`, status: r.status });
    }
    throw new ApiError(r.status, msg);
  }
  return (r.status === 204 ? undefined : await r.json()) as T;
}

/** One request for what every screen reads on start; its parts fill the shared cache so those reads need none. */
let booting: { at: number; p: Promise<void> } | null = null;
function loadBootstrap(): Promise<void> {
  if (booting && Date.now() - booting.at < 20_000) return booting.p;
  const p = fetchBootstrap();
  booting = { at: Date.now(), p };
  p.catch(() => { if (booting?.p === p) booting = null; });
  return p;
}
async function fetchBootstrap() {
  const b = await apiFetch<Record<string, unknown>>("/me/bootstrap", {}, true, true);
  primeApiCache("/consents", b.consents);
  primeApiCache("/me/settings", b.settings);
  primeApiCache("/me/profile", b.profile);
  primeApiCache("/voice/engines", b.voice_engines);
}

let pending: Promise<Tokens> | null = null;

export function ensureSession(): Promise<Tokens> {
  pending ??= createOrReuseSession().finally(() => { pending = null; });
  return pending;
}

async function createOrReuseSession(): Promise<Tokens> {
  const t = getTokens();
  if (t) {
    try {
      await loadBootstrap();
      return getTokens()!;
    } catch (e) {
      // Only the server saying "this session is not valid" ends it. A lost signal, a server still waking up or a
      // rate limit used to end it too: that signed people out, and a guest's records were lost for good.
      if (!(e instanceof ApiError) || e.status !== 401) return t;
      setTokens(null);
      forgetPerson();
    }
  }
  const g = await api<Tokens>("/auth/guest", { method: "POST" });
  setTokens(g);
  await loadBootstrap().catch(() => {});
  return g;
}

/** POST that returns a Server-Sent-Events stream; calls onEvent for each event. */
/** POST and read a server-sent event stream. `signal` aborts it (Stop): the server then stops the model too. */
export async function postSSE(path: string, body: unknown, onEvent: (event: string, data: any) => void,
                              signal?: AbortSignal) {
  let r: Response;
  try {
    r = await authFetch(`${API}${path}`, {  // renews a token that expired mid-chat
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), signal });
  } catch (e: any) {
    if (e?.name !== "AbortError") {
      reportServiceFailure({
        service: serviceLabel(path),
        reason: e?.message || "Connection failed while streaming",
        hint: "Check that the SushrutAI backend server is running.",
      });
    }
    throw e;
  }
  if (!r.ok || !r.body) {
    let msg = r.statusText;
    try { msg = (await r.json()).detail; } catch {}
    reportServiceFailure({ service: serviceLabel(path), reason: msg || `HTTP ${r.status}`, status: r.status });
    throw new ApiError(r.status, msg);
  }
  const reader = r.body.getReader();
  const dec = new TextDecoder();
  let buf = "";
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buf += dec.decode(value, { stream: true });
    let idx;
    while ((idx = buf.indexOf("\n\n")) >= 0) {
      const block = buf.slice(0, idx);
      buf = buf.slice(idx + 2);
      const ev = /^event: (.+)$/m.exec(block)?.[1];
      const data = /^data: (.+)$/m.exec(block)?.[1];
      if (ev && data) {
        const parsed = JSON.parse(data);
        if (ev === "error") {
          reportServiceFailure({
            service: parsed?.busy ? "AI Model (Busy)" : "AI Model",
            reason: parsed?.message || "Model failed to generate a response",
            hint: parsed?.hint,
          });
        }
        onEvent(ev, parsed);
      }
    }
  }
}

// ---- optional email account (docs/ACCOUNTS.md). Signing in keeps a guest's records; it is never required.
export type Account = { user_id: string; is_guest: boolean; email: string | null; email_verified_at: string | null;
  has_password: boolean; phone_linked: boolean; created_at: string | null; last_login_at: string | null };
export type LoginResult =
  | { ok: true; account: "created" | "claimed" | "signed_in" | "merged"; records_moved: number; password_changed: boolean; email?: string }
  | { ok: false; status: number; code?: string; records?: number; message: string };
export type GuestRecords = "merge" | "leave";

export function getAccount(): Promise<Account> {
  return api<Account>("/auth/account", {}, true, true);
}

/** Email a 6-digit code (for creating an account or resetting a password). The code only ever arrives by email. */
export async function requestCode(email: string, lang: string, purpose: "signup" | "reset" = "signup"): Promise<void> {
  const r = await fetch(`${API}/auth/otp/request`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, lang, purpose }),
  });
  if (!r.ok) {
    const j = await r.json().catch(() => ({}));
    throw new ApiError(r.status, typeof j.detail === "string" ? j.detail : r.statusText);
  }
}

// Both calls go with this device's guest session, so the server can keep or move its records. A 409 with code
// "guest_records" means the email already has an account and this device has records: call again with
// guestRecords "merge" or "leave".
async function finishLogin(r: Response): Promise<LoginResult> {
  const j = await r.json().catch(() => ({}));
  if (!r.ok) {
    const d = j.detail;
    if (d && typeof d === "object" && !Array.isArray(d)) return { ok: false, status: r.status, code: d.code, records: d.records, message: d.message ?? "" };
    return { ok: false, status: r.status, message: typeof d === "string" ? d : r.statusText };
  }
  setTokens({ access_token: j.access_token, refresh_token: j.refresh_token, user_id: j.user_id, is_guest: false });
  try { localStorage.removeItem(PROFILE_KEY); } catch { /* ignore */ }
  forgetPerson();
  return { ok: true, account: j.account, records_moved: j.records_moved ?? 0, password_changed: !!j.password_changed, email: j.email };
}

/** Sign in with email and password. */
export async function passwordLogin(email: string, password: string, guestRecords?: GuestRecords): Promise<LoginResult> {
  return finishLogin(await authFetch(`${API}/auth/login`, {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, password, ...(guestRecords ? { guest_records: guestRecords } : {}) }),
  }));
}

/** Sign in with Google: `credential` is the ID token Google's button hands the page. */
export async function googleLogin(credential: string, guestRecords?: GuestRecords): Promise<LoginResult> {
  return finishLogin(await authFetch(`${API}/auth/google`, {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ credential, ...(guestRecords ? { guest_records: guestRecords } : {}) }),
  }));
}

/** The Google OAuth client ID when the server has Google sign-in turned on, else null. */
let providers: Promise<{ google_client_id: string | null }> | null = null;
export function signInProviders() {
  providers ??= fetch(`${API}/auth/providers`).then((r) => r.json()).catch(() => { providers = null; return { google_client_id: null }; });
  return providers;
}

/** Create an account, or reset a forgotten password: the emailed code proves the email, then the password is set.
 *  A reset signs out every other device. */
export async function verifyCode(email: string, code: string, newPassword: string, guestRecords?: GuestRecords): Promise<LoginResult> {
  return finishLogin(await authFetch(`${API}/auth/otp/verify`, {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ email, code, new_password: newPassword, ...(guestRecords ? { guest_records: guestRecords } : {}) }),
  }));
}

/** Sign this device out. The next page load starts a fresh guest session. */
export async function signOut(): Promise<void> {
  await api("/auth/logout", { method: "POST" }, true, true).catch(() => {});
  setTokens(null);
  try { localStorage.removeItem(PROFILE_KEY); } catch { /* ignore */ }
  forgetPerson();
}

/** Sign out every other device; this one stays signed in. Returns how many were signed out. */
export async function signOutOthers(): Promise<number> {
  const r = await api<{ ended: number }>("/auth/logout-all?keep_this_device=true", { method: "POST" }, true, true);
  return r.ended;
}

export const OPEN_ACCOUNT_EVENT = "sushrut:open-account";
/** Open the sign-in window from anywhere (the top bar, the Me page, the welcome screen). */
export function openAccount() {
  if (typeof window !== "undefined") window.dispatchEvent(new Event(OPEN_ACCOUNT_EVENT));
}
