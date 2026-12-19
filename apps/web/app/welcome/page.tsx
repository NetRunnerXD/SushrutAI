"use client";

import { ArrowLeft, ChevronDown, LockKeyhole, MessageCircleQuestion, Server, Stethoscope, User, Users, Volume2 } from "lucide-react";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { LanguageGrid } from "@/components/LanguagePicker";
import { Button } from "@/components/ui/Button";
import { Chip } from "@/components/ui/Medical";
import { OrbSlot } from "@/components/orb/OrbStage";
import { api, ensureSession, forgetPerson, getProfile, openAccount } from "@/lib/api";
import { bcp47, fill, useI18n } from "@/lib/i18n";
import { onboardText } from "@/lib/messages-onboard";
import { usePrefs } from "@/lib/prefs";
import { speak, stopSpeaking } from "@/lib/voice";
import "./welcome.css";

type Notice = { disclaimer: string; notice_version: string; purposes: { purpose: string; required: boolean; text: string }[] };
const TOTAL = 3;
const RELATIONS = ["parent", "child", "spouse", "sibling", "grandparent", "other"] as const;

/** First run: language, how information is used, who it is for; then the app opens on Home. */
export default function Welcome() {
  const { t, lang, setLang } = useI18n();
  const o = onboardText(lang);
  const router = useRouter();
  const [step, setStep] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const moved = useRef(false);

  const goTo = useCallback((n: number) => {
    moved.current = true;
    stopSpeaking();
    setError(null);
    setStep(n);
  }, []);
  // A new step starts at its heading, for screen readers and for anyone who had scrolled down.
  useEffect(() => {
    if (!moved.current) return;
    window.scrollTo(0, 0);
    heading.current?.focus({ preventScroll: true });
  }, [step]);

  // ---- step 2: how information is used. The answer comes from the server, so the page never claims
  // "on this device" on a host that sends questions to Gemini.
  const [cloudAi, setCloudAi] = useState<boolean | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [keep, setKeep] = useState(true);
  const agreed = useRef(false);
  const loadPrivacy = useCallback(async () => {
    setError(null);
    try {
      await ensureSession();
      const [s, n] = await Promise.all([
        api<{ server_ai?: string }>("/me/settings"),
        api<Notice>(`/privacy/notice?lang=${lang === "hi" ? "hi" : "en"}`),
      ]);
      setCloudAi(s.server_ai === "gemini");
      setNotice(n);
    } catch { setError("load"); }
  }, [lang]);
  useEffect(() => { if (step === 1) void loadPrivacy(); }, [step, loadPrivacy]);

  async function agree() {
    setBusy(true); setError(null);
    try {
      await api("/consents", { method: "POST", body: JSON.stringify({ purposes: ["core_service", ...(keep ? ["history_storage"] : [])] }) });
      // They came back and switched history off after agreeing to it: withdraw it.
      if (!keep && agreed.current) await api("/consents/history_storage", { method: "DELETE" });
      agreed.current = true;
      goTo(2);
    } catch { setError("save"); } finally { setBusy(false); }
  }

  // ---- step 3: who it is for
  const [who, setWho] = useState<"me" | "family">("me");
  const [name, setName] = useState("");
  const [relation, setRelation] = useState<string>("parent");
  const [age, setAge] = useState("");
  const [gender, setGender] = useState("");
  const [tried, setTried] = useState(false);
  const [memberId, setMemberId] = useState<string | null>(null);
  const ageNum = age.trim() === "" ? null : Number(age);
  const ageBad = ageNum !== null && !(Number.isInteger(ageNum) && ageNum >= 0 && ageNum <= 125);
  const nameMissing = who === "family" && !name.trim();

  const leave = useCallback(() => {
    // A family member's record was chosen here: load the app afresh so every screen opens on that person.
    if (getProfile()) window.location.assign("/"); else router.replace("/");
  }, [router]);

  async function savePerson() {
    setTried(true);
    if (ageBad || nameMissing) return;
    setBusy(true); setError(null);
    const details = { ...(ageNum !== null ? { age: ageNum } : {}), ...(gender ? { gender } : {}),
      // the health checks read `sex` (e.g. pregnancy questions); "other" leaves it unset instead of guessing
      ...(gender === "female" || gender === "male" ? { sex: gender } : {}) };
    try {
      if (who === "family") {
        const body = JSON.stringify({ name: name.trim(), relation });
        let id = memberId;
        if (id) await api(`/family/${id}`, { method: "PATCH", body });   // came back and edited: never a second person
        else {
          id = (await api<{ id: string }>("/family", { method: "POST", body })).id;
          setMemberId(id);
        }
        setActive({ id, name: name.trim(), relation });
      } else setActive(null);
      const mine = who === "me" && name.trim() ? { name: name.trim() } : {};
      if (Object.keys({ ...details, ...mine }).length) await api("/me/profile", { method: "PUT", body: JSON.stringify({ ...details, ...mine }) });
      leave();
    } catch { setError("save"); } finally { setBusy(false); }
  }

  const head = [[o.hero, o.langSub], [o.privTitle, o.privSub], [t.whoFor, o.whoSub]][step];
  const problem = error && (
    <p role="alert" className="ob-error">
      {o.saveError}
      {error === "load" && <button type="button" onClick={() => void loadPrivacy()} className="ob-link">{t.retry}</button>}
    </p>
  );

  return (
    <div className="ob" data-step={step}>
      <header className="ob-top">
        {step > 0
          ? <button type="button" className="ob-back" onClick={() => goTo(step - 1)} aria-label={t.back}><ArrowLeft aria-hidden className="rtl:rotate-180" /></button>
          : <span className="ob-brand display">SushrutAI</span>}
        <div className="ob-progress" role="img" aria-label={fill(o.step, { n: step + 1, total: TOTAL })}>
          {Array.from({ length: TOTAL }, (_, i) => <i key={i} data-on={i <= step || undefined} />)}
        </div>
        <TextSize />
      </header>

      <div className="ob-body">
        <div className="ob-lead">
          <OrbSlot placement="hero" className="ob-orb" />
          <h1 ref={heading} tabIndex={-1}>{head[0]}</h1>
          <p className="ob-sub">{head[1]}</p>
        </div>

        <main className="ob-work" key={step}>
          {step === 0 && <LanguageGrid leading className="ob-langs" />}

          {step === 1 && (
            <>
              <ul className="ob-facts">
                <Fact icon={MessageCircleQuestion}>{o.privUse}</Fact>
                {cloudAi === null ? !error && <li className="skeleton h-20" aria-hidden /> : <Fact icon={Server}>{cloudAi ? o.privCloud : o.privLocal}</Fact>}
                <Fact icon={LockKeyhole}>{o.privStore}</Fact>
                <Fact icon={Stethoscope}><Phones text={o.privDoctor} /></Fact>
              </ul>
              <label className="ob-switch">
                <span><b>{o.keepTitle}</b><span id="ob-keep">{o.keepBody}</span></span>
                <input type="checkbox" role="switch" checked={keep} aria-describedby="ob-keep" onChange={(e) => setKeep(e.target.checked)} />
                <i aria-hidden />
              </label>
              <div className="ob-more">
                <button type="button" className="ob-link" disabled={cloudAi === null}
                  onClick={() => speak([o.privUse, cloudAi ? o.privCloud : o.privLocal, o.privStore, o.privDoctor, o.keepTitle, o.keepBody].join(" "), lang, bcp47(lang))}>
                  <Volume2 aria-hidden />{t.readAloud}
                </button>
                {notice && (
                  <details>
                    <summary className="ob-link">{o.fullNotice}<ChevronDown aria-hidden /></summary>
                    <div lang={lang === "hi" ? "hi" : "en"} dir="ltr">
                      {notice.purposes.filter((p) => p.required || p.purpose === "history_storage").map((p) => <p key={p.purpose}>{p.text}</p>)}
                      <p>{notice.disclaimer}</p>
                      <p>{t.welcomeNotice} {notice.notice_version}</p>
                    </div>
                  </details>
                )}
              </div>
            </>
          )}

          {step === 2 && (
            <form id="ob-person" className="ob-form" onSubmit={(e) => { e.preventDefault(); void savePerson(); }} noValidate>
              <div role="group" aria-label={t.whoFor} className="ob-who">
                {([["me", User, t.forMe], ["family", Users, t.forFamily]] as const).map(([v, Icon, label]) => (
                  <button key={v} type="button" aria-pressed={who === v} onClick={() => { setWho(v); setTried(false); }}><Icon aria-hidden />{label}</button>
                ))}
              </div>
              {who === "family" && (
                <div role="group" aria-label={t.relation}>
                  <p className="ob-label">{t.relation}</p>
                  <div className="flex flex-wrap gap-2">{RELATIONS.map((r) => <Chip key={r} selected={relation === r} onClick={() => setRelation(r)}>{t.rel?.[r] ?? r}</Chip>)}</div>
                </div>
              )}
              <div className="ob-fields">
                <label>
                  <span className="ob-label">{t.memberName}</span>
                  <input value={name} maxLength={40} autoComplete={who === "me" ? "given-name" : "off"} onChange={(e) => setName(e.target.value)}
                    aria-invalid={(tried && nameMissing) || undefined} aria-describedby={tried && nameMissing ? "ob-name-e" : undefined} />
                  {tried && nameMissing && <span id="ob-name-e" role="alert" className="ob-field-error">{o.nameNeeded}</span>}
                </label>
                <label>
                  <span className="ob-label">{o.age}</span>
                  <input value={age} inputMode="numeric" maxLength={3} autoComplete="off" onChange={(e) => setAge(e.target.value.replace(/\D/g, ""))}
                    aria-invalid={ageBad || undefined} aria-describedby={ageBad ? "ob-age-e" : undefined} />
                  {ageBad && <span id="ob-age-e" role="alert" className="ob-field-error">{o.ageBad}</span>}
                </label>
              </div>
              <div role="group" aria-label={t.sexLabel}>
                <p className="ob-label">{t.sexLabel}</p>
                <div className="flex flex-wrap gap-2">
                  {([["female", t.female], ["male", t.male], ["other", o.other]] as const).map(([v, label]) => <Chip key={v} selected={gender === v} onClick={() => setGender(gender === v ? "" : v)}>{label}</Chip>)}
                </div>
              </div>
            </form>
          )}

        </main>
      </div>

      <footer className="ob-bar">
        <div>
          {problem}
          {step === 0 && (
            <>
              {/* confirms the language on screen: one is preselected, so people press Continue without tapping it */}
              <Button size="lg" onClick={() => { setLang(lang); goTo(1); }}>{o.go}</Button>
              <button type="button" className="ob-link" onClick={() => { setLang(lang); openAccount(); }}>{o.signIn}</button>
            </>
          )}
          {step === 1 && <Button size="lg" loading={busy} disabled={!notice || cloudAi === null} onClick={() => void agree()}>{o.agree}</Button>}
          {step === 2 && (
            <>
              <Button size="lg" type="submit" form="ob-person" loading={busy}>{o.go}</Button>
              <button type="button" className="ob-link" disabled={busy} onClick={leave}>{o.skip}</button>
            </>
          )}
        </div>
      </footer>
    </div>
  );
}

/** Whose record the app opens on (same key as switchProfile, without its reload in the middle of the flow). */
function setActive(p: { id: string; name: string; relation: string } | null) {
  try {
    if (p) localStorage.setItem("sushrut.profile", JSON.stringify(p)); else localStorage.removeItem("sushrut.profile");
    forgetPerson();
  } catch { /* storage unavailable */ }
}

function Fact({ icon: Icon, children }: { icon: typeof Server; children: ReactNode }) {
  return <li><Icon aria-hidden /><span>{children}</span></li>;
}

/** The emergency numbers inside a sentence, as links that dial. */
function Phones({ text }: { text: string }) {
  return <>{text.split(/(108|112)/).map((s, i) => (i % 2 ? <a key={i} href={`tel:${s}`}>{s}</a> : s))}</>;
}

function TextSize() {
  const { t } = useI18n();
  const { prefs, setPrefs } = usePrefs();
  return (
    <div role="group" aria-label={t.textSize} className="ob-size">
      {(["md", "lg", "xl"] as const).map((v, i) => (
        <button key={v} type="button" aria-pressed={prefs.text === v} aria-label={`${t.textSize} ${i + 1}`} onClick={() => setPrefs({ text: v })}>A</button>
      ))}
    </div>
  );
}
