"use client";

import { CircleUserRound, Eye, EyeOff, LogIn, LogOut, Mail, MonitorSmartphone } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/Button";
import { Card } from "@/components/ui/Card";
import { Sheet } from "@/components/ui/Sheet";
import { Banner } from "@/components/ui/Trust";
import {
  type Account, ApiError, type GuestRecords, type LoginResult, OPEN_ACCOUNT_EVENT, getAccount, getTokens, openAccount,
  googleLogin, passwordLogin, requestCode, signInProviders, signOut, signOutOthers, verifyCode,
} from "@/lib/api";
import { fill, useI18n } from "@/lib/i18n";

/** Who is signed in on this device: null while loading or on a guest session. Updates when the tokens change. */
export function useAccount(): Account | null {
  const [acct, setAcct] = useState<Account | null>(null);
  useEffect(() => {
    let live = true;
    const load = () => {
      const t = getTokens();
      if (!t || t.is_guest) { setAcct(null); return; }
      getAccount().then((a) => { if (live) setAcct(a.is_guest ? null : a); }).catch(() => { if (live) setAcct(null); });
    };
    load();
    window.addEventListener("sushrut:auth-changed", load);
    return () => { live = false; window.removeEventListener("sushrut:auth-changed", load); };
  }, []);
  return acct;
}

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const MIN_PASSWORD = 8;
type Mode = "signin" | "signup" | "reset";
type Step = "form" | "code" | "link" | "elsewhere" | "merge" | "done";
const RESEND_S = 30;
// The button in the code email opens /welcome#acct=<signup|reset>&email=…&code=…. If the tab that asked for the code
// is still open it gets the code over this channel and finishes there (it holds the password); otherwise this tab
// asks for the password with the code filled in.
const CHANNEL = "sushrut-email-code";
type Pending = { kind: "login" } | { kind: "code" } | { kind: "google" };

/** Google's own "Sign in with Google" button (Google Identity Services), shown only when the server has a client ID. */
function GoogleButton({ onCredential, lang }: { onCredential: (credential: string) => void; lang: string }) {
  const box = useRef<HTMLDivElement>(null);
  const cb = useRef(onCredential);
  cb.current = onCredential;
  const [on, setOn] = useState(false);
  useEffect(() => {
    let live = true;
    signInProviders().then(async ({ google_client_id: id }) => {
      if (!id || !live) return;
      const w = window as any;
      if (!w.google?.accounts?.id) {
        await new Promise<void>((ok, bad) => {
          const el = document.createElement("script");
          el.src = "https://accounts.google.com/gsi/client"; el.async = true;
          el.onload = () => ok(); el.onerror = () => bad(new Error("gsi"));
          document.head.appendChild(el);
        });
      }
      if (!live || !box.current) return;
      w.google.accounts.id.initialize({ client_id: id, callback: (r: { credential: string }) => cb.current(r.credential),
        ux_mode: "popup", auto_select: false, cancel_on_tap_outside: true });
      w.google.accounts.id.renderButton(box.current, { theme: "outline", size: "large", shape: "pill", text: "continue_with",
        width: Math.min(400, box.current.clientWidth || 320), locale: lang });
      setOn(true);
    }).catch(() => {});
    return () => { live = false; };
  }, [lang]);
  return (
    <div className={on ? "space-y-4" : "hidden"}>
      <div ref={box} className="flex min-h-11 justify-center" />
      <div className="flex items-center gap-3 text-muted" aria-hidden><span className="h-px flex-1 bg-border" /><span className="text-sm">·</span><span className="h-px flex-1 bg-border" /></div>
    </div>
  );
}

/** A password box with a show/hide button. `fresh` makes browsers offer to save a new password. */
function PasswordField({ label, value, onChange, fresh, hint }: {
  label: string; value: string; onChange: (v: string) => void; fresh?: boolean; hint?: string;
}) {
  const { t } = useI18n();
  const [shown, setShown] = useState(false);
  return (
    <label className="block font-semibold">{label}
      <span className="relative mt-1 block">
        <input className="input pr-14" type={shown ? "text" : "password"} required minLength={fresh ? MIN_PASSWORD : undefined}
               maxLength={128} autoComplete={fresh ? "new-password" : "current-password"} autoCapitalize="none" spellCheck={false}
               value={value} onChange={(e) => onChange(e.target.value)} />
        <button type="button" onClick={() => setShown(!shown)} aria-pressed={shown}
                aria-label={shown ? t.acctHidePassword : t.acctShowPassword}
                className="absolute inset-y-0 right-0 grid w-12 place-items-center text-muted hover:text-text">
          {shown ? <EyeOff aria-hidden className="h-5 w-5" /> : <Eye aria-hidden className="h-5 w-5" />}
        </button>
      </span>
      {hint && <span className="mt-1 block text-[0.875rem] font-normal text-muted">{hint}</span>}
    </label>
  );
}

/** The sign-in / create-account window, with password reset. Mounted once in the shell; anything can open it with
 *  openAccount(). Creating an account and resetting a password both email a code that proves the email. */
export function AccountSheet() {
  const { t, lang } = useI18n();
  const [open, setOpen] = useState(false);
  const [mode, setMode] = useState<Mode>("signin");
  const [step, setStep] = useState<Step>("form");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [code, setCode] = useState("");
  const [records, setRecords] = useState(0);
  const [pending, setPending] = useState<Pending>({ kind: "login" });
  const [done, setDone] = useState("");
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [wait, setWait] = useState(0);  // seconds until another code may be asked for
  const live = useRef({ step, email, code });
  live.current = { step, email, code };
  const submitCode = useRef<(c: string) => void>(() => {});
  const handled = useRef("");

  const go = (m: Mode) => { setMode(m); setStep("form"); setPassword(""); setCode(""); setErr(null); };
  useEffect(() => {
    const on = () => { go("signin"); setOpen(true); };
    window.addEventListener(OPEN_ACCOUNT_EVENT, on);
    return () => window.removeEventListener(OPEN_ACCOUNT_EVENT, on);
  }, []);

  useEffect(() => {
    if (wait <= 0) return;
    const id = setTimeout(() => setWait(wait - 1), 1000);
    return () => clearTimeout(id);
  }, [wait]);

  // the tab waiting for a code: take one that arrives from the email's button
  useEffect(() => {
    if (typeof BroadcastChannel === "undefined") return;
    const ch = new BroadcastChannel(CHANNEL);
    ch.onmessage = (ev) => {
      const m = ev.data as { type?: string; email?: string; code?: string };
      const cur = live.current;
      if (m?.type === "code" && m.code && handled.current === m.code) { ch.postMessage({ type: "taken" }); return; }
      if (m?.type !== "code" || cur.step !== "code" || !m.code || !/^\d{6}$/.test(m.code)) return;
      if ((m.email ?? "").toLowerCase() !== cur.email.trim().toLowerCase()) return;
      ch.postMessage({ type: "taken" });
      handled.current = m.code;
      setOpen(true); setCode(m.code); submitCode.current(m.code);
    };
    return () => ch.close();
  }, []);

  // the tab the email's button opened. Read once: the hash is cleared straight away, and effects can run twice.
  const fromLink = useRef<{ purpose: Mode; email: string; code: string } | null | undefined>(undefined);
  useEffect(() => {
    if (fromLink.current === undefined) {
      const h = new URLSearchParams(location.hash.slice(1));
      const purpose = h.get("acct"), e = h.get("email") ?? "", c = h.get("code") ?? "";
      const ok = (purpose === "signup" || purpose === "reset") && /^\d{6}$/.test(c) && EMAIL_RE.test(e);
      fromLink.current = ok ? { purpose: purpose as Mode, email: e, code: c } : null;
      if (ok) history.replaceState(null, "", location.pathname + location.search);  // the code leaves the address bar
    }
    const l = fromLink.current;
    if (!l) return;
    setMode(l.purpose); setEmail(l.email); setCode(l.code); setPassword(""); setErr(null);
    let taken = false;
    const ch = typeof BroadcastChannel === "undefined" ? null : new BroadcastChannel(CHANNEL);
    if (ch) {
      ch.onmessage = (ev) => { if ((ev.data as { type?: string })?.type === "taken") taken = true; };
      ch.postMessage({ type: "code", email: l.email, code: l.code });
    }
    const id = setTimeout(() => { ch?.close(); setStep(taken ? "elsewhere" : "link"); setOpen(true); }, ch ? 700 : 0);
    return () => { clearTimeout(id); ch?.close(); };
  }, []);

  const close = () => {
    setOpen(false);
    setPassword("");
    // every screen refetches as the account; from the welcome screen go on into the app
    if (step === "done") { if (location.pathname.startsWith("/welcome")) location.href = "/"; else location.reload(); }
  };

  const failMessage = (status: number, message: string) =>
    status === 503 ? t.acctNoEmail : status === 429 ? t.acctTooMany : message && status < 500 ? message : t.acctFailed;

  function finished(r: Extract<LoginResult, { ok: true }>) {
    const e = email.trim();
    setPassword("");
    setDone(r.account === "merged" ? t.acctMerged
      : r.password_changed ? t.acctPasswordSaved
      : r.account === "signed_in" ? fill(t.acctSignedIn, { email: e })
      : fill(t.acctCreated, { email: e }));
    setStep("done");
  }

  async function handle(r: LoginResult, kind: Pending["kind"]) {
    if (r.ok) { finished(r); return; }
    if (r.status === 409 && r.code === "guest_records") {
      setPending({ kind }); setRecords(r.records ?? 0); setStep("merge"); return;
    }
    if (kind === "login" && r.status === 401) setErr(t.acctWrongPassword);
    else if (kind === "login" && r.status === 429) setErr(t.acctLocked);
    else if (kind === "code" && r.status === 400) setErr(t.acctWrongCode);
    else setErr(failMessage(r.status, r.message));
    setStep(kind === "code" ? "code" : "form");
  }

  async function signIn(choice?: GuestRecords) {
    setBusy(true); setErr(null);
    try { await handle(await passwordLogin(email.trim(), password, choice), "login"); }
    catch { setErr(t.acctFailed); } finally { setBusy(false); }
  }

  async function sendCode() {
    const e = email.trim();
    if (!EMAIL_RE.test(e)) { setErr(t.acctBadEmail); return; }
    if (password.length < MIN_PASSWORD) { setErr(t.acctPasswordShort); return; }
    setBusy(true); setErr(null);
    try { await requestCode(e, lang, mode === "reset" ? "reset" : "signup"); setCode(""); setStep("code"); setWait(RESEND_S); }
    catch (x) { setErr(x instanceof ApiError ? failMessage(x.status, "") : t.acctFailed); }
    finally { setBusy(false); }
  }

  async function confirmCode(choice?: GuestRecords, c: string = code) {
    if (password.length < MIN_PASSWORD) { setErr(t.acctPasswordShort); return; }
    setBusy(true); setErr(null);
    try { await handle(await verifyCode(email.trim(), c.trim(), password, choice), "code"); }
    catch { setErr(t.acctFailed); } finally { setBusy(false); }
  }
  submitCode.current = (c: string) => { if (!busy) void confirmCode(undefined, c); };

  const googleCred = useRef("");
  async function google(credential: string, choice?: GuestRecords) {
    googleCred.current = credential;
    setBusy(true); setErr(null);
    try {
      const r = await googleLogin(credential, choice);
      if (r.ok && r.email) setEmail(r.email);
      if (r.ok) setDone(r.account === "merged" ? t.acctMerged : fill(r.account === "signed_in" ? t.acctSignedIn : t.acctCreated, { email: r.email ?? "" }));
      if (r.ok) { setPassword(""); setStep("done"); } else await handle(r, "google");
    } catch { setErr(t.acctFailed); } finally { setBusy(false); }
  }

  const choose = (c: GuestRecords) => (pending.kind === "login" ? signIn(c) : pending.kind === "google" ? google(googleCred.current, c) : confirmCode(c));
  const link = "min-h-12 font-semibold text-brand underline-offset-4 hover:underline";
  const emailField = (
    <label className="block font-semibold">{t.acctEmail}
      <input className="input mt-1" type="email" inputMode="email" autoComplete="email" autoCapitalize="none"
             spellCheck={false} required value={email} onChange={(e) => setEmail(e.target.value)} placeholder="name@example.com" />
    </label>
  );

  return (
    <Sheet open={open} onClose={close} title={mode === "reset" ? t.acctResetTitle : t.acctTitle} closeLabel={t.close}>
      <div className="space-y-4">
        {mode !== "reset" && step === "form" && (
          <div role="tablist" aria-label={t.acctTitle} className="well grid grid-cols-2 gap-1 rounded-[16px] p-1">
            {(["signin", "signup"] as const).map((m) => (
              <button key={m} type="button" role="tab" aria-selected={mode === m} onClick={() => go(m)}
                      className={`min-h-12 rounded-[12px] font-semibold ${mode === m ? "bg-surface shadow-[var(--rim)]" : "text-muted"}`}>
                {m === "signin" ? t.acctSignIn : t.acctSignUp}</button>
            ))}
          </div>
        )}

        {err && <Banner tone="danger">{err}</Banner>}

        {step === "form" && mode !== "reset" && <GoogleButton lang={lang} onCredential={(c) => void google(c)} />}

        {step === "form" && mode === "signin" && (
          <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); signIn(); }}>
            <p className="text-muted">{t.acctIntro}</p>
            {emailField}
            <PasswordField label={t.acctPassword} value={password} onChange={setPassword} />
            <Button type="submit" size="lg" className="w-full" icon={LogIn} loading={busy}>{t.acctSignIn}</Button>
            <button type="button" className={link} onClick={() => go("reset")}>{t.acctForgot}</button>
          </form>
        )}

        {step === "form" && mode !== "signin" && (
          <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); sendCode(); }}>
            <p className="text-muted">{mode === "signup" ? t.acctSignUpIntro : t.acctResetIntro}</p>
            {emailField}
            <PasswordField label={mode === "signup" ? t.acctPassword : t.acctNewPassword} value={password} onChange={setPassword}
                           fresh hint={fill(t.acctPasswordRule, { n: MIN_PASSWORD })} />
            <Button type="submit" size="lg" className="w-full" icon={Mail} loading={busy}>{t.acctSendCode}</Button>
            {mode === "reset" && <button type="button" className={link} onClick={() => go("signin")}>{t.acctBackToSignIn}</button>}
          </form>
        )}

        {step === "code" && (
          <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); confirmCode(); }}>
            <p>{fill(t.acctCodeSent, { email: email.trim() })}</p>
            <label className="block font-semibold">{t.acctCode}
              <input className="input mt-1 text-center font-mono text-[1.5rem] tracking-[0.4em]" inputMode="numeric"
                     autoComplete="one-time-code" pattern="\d{6}" maxLength={6} required autoFocus
                     value={code} onChange={(e) => {
                       const v = e.target.value.replace(/\D/g, "").slice(0, 6);
                       setCode(v);
                       if (v.length === 6 && code.length < 6 && !busy) void confirmCode(undefined, v);  // typed or pasted in full
                     }} />
            </label>
            <Button type="submit" size="lg" className="w-full" loading={busy} disabled={code.length !== 6}>
              {mode === "reset" ? t.acctSavePassword : t.acctSignUp}</Button>
            <div className="flex flex-wrap justify-between gap-2">
              <button type="button" className={`${link} disabled:text-muted disabled:no-underline`} onClick={sendCode}
                      disabled={busy || wait > 0} aria-live="polite">
                {wait > 0 ? fill(t.acctResendIn, { n: wait }) : t.acctResend}</button>
              <button type="button" className={link} onClick={() => { setStep("form"); setErr(null); }}>{t.acctOtherEmail}</button>
            </div>
          </form>
        )}

        {step === "link" && (
          <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); confirmCode(); }}>
            <p>{fill(t.acctLinkIntro, { email })}</p>
            <PasswordField label={mode === "signup" ? t.acctPassword : t.acctNewPassword} value={password} onChange={setPassword}
                           fresh hint={fill(t.acctPasswordRule, { n: MIN_PASSWORD })} />
            <label className="block font-semibold">{t.acctCode}
              <input className="input mt-1 text-center font-mono text-[1.5rem] tracking-[0.4em]" inputMode="numeric"
                     autoComplete="one-time-code" pattern="\d{6}" maxLength={6} required
                     value={code} onChange={(e) => setCode(e.target.value.replace(/\D/g, "").slice(0, 6))} />
            </label>
            <Button type="submit" size="lg" className="w-full" loading={busy} disabled={code.length !== 6}>
              {mode === "reset" ? t.acctSavePassword : t.acctSignUp}</Button>
          </form>
        )}

        {step === "elsewhere" && <Banner tone="success">{t.acctLinkElsewhere}</Banner>}

        {step === "merge" && (
          <div className="space-y-4">
            <h3>{t.acctMergeTitle}</h3>
            <p>{fill(t.acctMergeBody, { n: records })}</p>
            <Button size="lg" className="w-full" loading={busy} onClick={() => choose("merge")}>{t.acctMerge}</Button>
            <Button size="lg" variant="secondary" className="w-full" disabled={busy} onClick={() => choose("leave")}>{t.acctLeave}</Button>
          </div>
        )}

        {step === "done" && (
          <div className="space-y-4">
            <Banner tone="success">{done}</Banner>
            <Button size="lg" className="w-full" onClick={close}>{t.acctContinue}</Button>
          </div>
        )}
      </div>
    </Sheet>
  );
}

/** Top-bar button: "Sign in" for guests, the account mark once signed in (opens the Me page). */
export function AccountButton() {
  const { t } = useI18n();
  const acct = useAccount();
  if (acct) {
    return (
      <a href="/me" className="grid h-12 w-12 place-items-center rounded-full hover:bg-surface-2"
         aria-label={fill(t.acctSignedInAs, { email: acct.email ?? "" })} title={acct.email ?? undefined}>
        <CircleUserRound aria-hidden className="h-7 w-7 text-brand" />
      </a>
    );
  }
  return (
    <button type="button" onClick={openAccount}
            aria-label={t.acctSignIn} className="btn btn-outline min-h-12 shrink-0 px-3 text-[0.9375rem]">
      <CircleUserRound aria-hidden className="h-5 w-5" /><span className="hidden sm:inline">{t.acctSignIn}</span>
    </button>
  );
}

/** Me page card: invite guests to sign in; show the email and sign-out to signed-in users. */
export function AccountCard({ bare = false }: { bare?: boolean } = {}) {
  const { t } = useI18n();
  const acct = useAccount();
  const [busy, setBusy] = useState<"out" | "others" | null>(null);
  const [note, setNote] = useState<string | null>(null);
  // Inside a panel that is already a card (Settings), drop the second frame.
  const Box = bare ? "div" : Card;

  if (!acct) {
    return (
      <Box className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
        <p className="flex min-w-0 flex-1 items-start gap-3"><CircleUserRound aria-hidden className="h-8 w-8 shrink-0 text-brand" />{t.acctGuestCard}</p>
        <Button icon={Mail} onClick={openAccount} className="w-full shrink-0 sm:w-auto">{t.acctTitle}</Button>
      </Box>
    );
  }
  return (
    <Box className="space-y-3">
      <p className="flex min-w-0 items-center gap-3 font-semibold">
        <CircleUserRound aria-hidden className="h-8 w-8 shrink-0 text-brand" />
        <span className="truncate">{fill(t.acctSignedInAs, { email: acct.email ?? "" })}</span>
      </p>
      {note && <Banner tone="success">{note}</Banner>}
      <div className="flex flex-col gap-2 sm:flex-row sm:flex-wrap">
        <Button variant="secondary" icon={MonitorSmartphone} loading={busy === "others"} onClick={async () => {
          setBusy("others");
          try { setNote(fill(t.acctOthersDone, { n: await signOutOthers() })); } catch { setNote(t.acctFailed); } finally { setBusy(null); }
        }}>{t.acctSignOutOthers}</Button>
        <Button variant="danger" icon={LogOut} loading={busy === "out"} onClick={async () => {
          if (!confirm(t.acctSignOutConfirm)) return;
          setBusy("out");
          await signOut();
          location.href = "/";
        }}>{t.acctSignOut}</Button>
      </div>
    </Box>
  );
}
