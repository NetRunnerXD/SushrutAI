"use client";

import { FileText, IndianRupee, Mic, ShieldCheck, Stethoscope, Users, User, Compass, Volume2 } from "lucide-react";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { LanguageGrid } from "@/components/LanguagePicker";
import { Button } from "@/components/ui/Button";
import { Chip, Steps } from "@/components/ui/Medical";
import { OrbSlot } from "@/components/orb/OrbStage";
import { api, ensureSession, openAccount } from "@/lib/api";
import { bcp47, useI18n } from "@/lib/i18n";
import { usePrefs } from "@/lib/prefs";
import { speak } from "@/lib/voice";

type Notice = { disclaimer: string; notice_version: string; purposes: { purpose: string; required: boolean; text: string }[] };

export default function Welcome() {
  const { t, lang, setLang } = useI18n();
  const router = useRouter();
  const [step, setStep] = useState(0);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [chosen, setChosen] = useState<Record<string, boolean>>({ core_service: true, history_storage: true });
  const [busy, setBusy] = useState(false);
  const [micGranted, setMicGranted] = useState(false);
  const [micError, setMicError] = useState<string | null>(null);

  useEffect(() => {
    navigator.permissions?.query?.({ name: "microphone" as PermissionName })
      .then((res) => {
        if (res.state === "granted") setMicGranted(true);
      })
      .catch(() => {});
  }, []);

  async function requestMic() {
    setMicError(null);
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      stream.getTracks().forEach((tr) => tr.stop());
      setMicGranted(true);
    } catch {
      setMicError("Please allow microphone access in your browser to continue.");
    }
  }

  // A Gemini-backed host (the public website) must not claim "runs on this device"
  const [cloudAi, setCloudAi] = useState(false);
  useEffect(() => {
    ensureSession().then(() => api<{ server_ai?: string }>("/me/settings"))
      .then((s) => setCloudAi(s.server_ai === "gemini")).catch(() => {});
  }, []);
  useEffect(() => {
    if (step === 1) api<Notice>(`/privacy/notice?lang=${lang === "hi" ? "hi" : "en"}`).then(setNotice).catch(() => {});
  }, [step, lang]);

  async function acceptConsent() {
    setBusy(true);
    try {
      await api("/consents", { method: "POST", body: JSON.stringify({ purposes: Object.keys(chosen).filter((k) => chosen[k]) }) });
      setStep(2);
    } finally { setBusy(false); }
  }

  const steps = [t.chooseLanguage, t.onboardTitle, t.whoFor];
  return (
    <div className="welcome-shell">
      <header className="welcome-hero">
        <div className={`mx-auto max-w-2xl ${step === 0 ? "" : ""}`}>
          <div className="flex items-center gap-3">
            <OrbSlot placement="hero" className="orb-slot-welcome" />
            <span className="display text-[1.5rem] font-extrabold">SushrutAI</span>
          </div>
          {step === 0 && (
            <>
              <h1 id="w-title" className="mt-6">{t.welcomeHero}</h1>
              <ul className="welcome-benefits">
                {([[Mic, t.benefitVoice], [FileText, t.benefitRx], [IndianRupee, t.benefitCheaper]] as const).map(([Icon, label]) => (
                  <li key={label}>
                    <span aria-hidden className="ico"><Icon className="h-6 w-6" strokeWidth={2.2} /></span>
                    {label}
                  </li>
                ))}
              </ul>
            </>
          )}
        </div>
      </header>
      <div className="mx-auto flex w-full max-w-2xl flex-1 flex-col gap-6 px-4 py-6">
      <Steps steps={steps} current={step} />

      {step === 0 && (
        <section className="space-y-5" aria-labelledby="w-title">
          <h2>{t.chooseLanguage}</h2>
          <LanguageGrid leading />
          <ComfortOnLanguage />
          {/* Start confirms the language on screen: English is preselected, so people often press Start without
              tapping it, and an unconfirmed language made the app send them back to the start after step 3. */}
          <Button size="lg" className="w-full" onClick={() => { setLang(lang); setStep(1); }}>{t.start}</Button>
          <Button variant="secondary" className="w-full" onClick={() => { setLang(lang); openAccount(); }}>{t.acctHaveAccount}</Button>
          <ul className="space-y-1.5 text-[0.9375rem] text-muted">
            {!cloudAi && <li className="flex gap-2"><ShieldCheck aria-hidden className="h-5 w-5 shrink-0 text-ok" />{t.trustLocal}</li>}
            <li className="flex gap-2"><ShieldCheck aria-hidden className="h-5 w-5 shrink-0 text-ok" />{t.trustSources}</li>
            <li className="flex gap-2"><Stethoscope aria-hidden className="h-5 w-5 shrink-0 text-warn" />{t.trustDoctor}</li>
          </ul>
          <p className="font-mono text-[0.875rem] text-muted">{t.sos108112TeleManas}</p>
        </section>
      )}

      {step === 1 && (
        <section className="space-y-4" aria-labelledby="c-title">
          <h1 id="c-title">{t.onboardTitle}</h1>
          <h2>{t.consentTitle}</h2>
          <ul className="space-y-2">
            {(notice?.purposes ?? []).filter((p) => p.required).map((p) => (
              <li key={p.purpose} className="rounded-[18px] border border-border bg-surface p-4 shadow-[var(--rim)]">
                <div className="flex gap-3">
                  <span className="mt-1 inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-ok/15 text-ok">
                    <ShieldCheck aria-hidden className="h-4 w-4" />
                  </span>
                  <span>
                    <span className="mb-1 inline-block rounded-full bg-text px-2.5 text-[0.8125rem] font-semibold text-bg">
                      {t.consentRequired}
                    </span>
                    <span className="block">{p.text}</span>
                  </span>
                </div>
              </li>
            ))}
          </ul>
          <div className="rounded-[18px] border border-border bg-surface p-4 shadow-[var(--rim)] space-y-2">
            <div className="flex items-center justify-between gap-3">
              <div className="flex items-center gap-2.5">
                <Mic aria-hidden className="h-5 w-5 text-accent" />
                <span className="font-semibold">{t.welcomeMicrophonePermission}</span>
              </div>
              <Button variant={micGranted ? "secondary" : "primary"} onClick={requestMic} disabled={micGranted}>
                {micGranted ? t.welcomeMicrophoneEnabled : t.welcomeTurnOnMic}
              </Button>
            </div>
            {micError && <p className="text-[0.875rem] text-warn">{micError}</p>}
          </div>
          <p className="text-[0.875rem] text-muted">{t.welcomeNotice} {notice?.notice_version}. You can change these any time in Me → Settings.</p>
          <div className="flex gap-2">
            <Button variant="secondary" onClick={() => setStep(0)}>{t.back}</Button>
            <Button size="lg" className="flex-1" loading={busy} disabled={!notice || !micGranted} onClick={acceptConsent}>{t.onboardAccept}</Button>
          </div>
          <div className="pt-2 text-[0.8125rem] text-muted">
            <p>{notice?.disclaimer ?? t.disclaimerLong}</p>
            <button onClick={() => speak(notice?.disclaimer ?? t.disclaimerLong, lang, bcp47(lang))}
                    className="mt-1 inline-flex items-center gap-1 text-[0.8125rem] underline hover:text-text">
              <Volume2 aria-hidden className="h-3.5 w-3.5" />{t.readAloud}
            </button>
          </div>
        </section>
      )}

      {step === 2 && (
        <section className="space-y-4" aria-labelledby="f-title">
          <h1 id="f-title">{t.whoFor}</h1>
          <div className="grid gap-3">
            {[[User, t.forMe, "/me"], [Users, t.forFamily, "/me"], [Compass, t.forExplore, "/"]].map(([Icon, label, href]: any) => (
              <button key={label} onClick={() => router.replace(href === "/me" ? "/?setup=1" : "/")}
                className="flex min-h-20 items-center gap-4 rounded-[20px] border border-border bg-surface px-4 py-3 text-start text-[1.1875rem] font-bold shadow-[var(--rim),var(--e1)] hover:border-border-input hover:bg-surface-2">
                <span aria-hidden className="well grid h-14 w-14 shrink-0 place-items-center rounded-full text-text"><Icon className="h-7 w-7" /></span>
                {label}
              </button>
            ))}
          </div>
        </section>
      )}
      </div>
    </div>
  );
}


function ComfortOnLanguage() {
  const { t } = useI18n();
  const { prefs, setPrefs } = usePrefs();
  return (
    <div className="space-y-3 rounded-[18px] border border-border bg-surface p-4 shadow-[var(--rim)]">
      <div>
        <p className="mb-1.5 font-semibold">{t.textSize}</p>
        <div className="flex flex-wrap gap-2">
          {([["md", "A"], ["lg", "A+"], ["xl", "A++"]] as const).map(([v, l]) => (
            <Chip key={v} selected={prefs.text === v} onClick={() => setPrefs({ text: v })}
              className={v === "md" ? "" : v === "lg" ? "text-[1.15rem]" : "text-[1.3rem]"}>{l}</Chip>
          ))}
        </div>
      </div>
    </div>
  );
}
