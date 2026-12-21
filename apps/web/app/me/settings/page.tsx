"use client";

import {
  BellRing, CalendarPlus, ChevronRight, CircleUserRound, Download, HelpCircle, Languages, Lock, Palette, Phone, SlidersHorizontal,
  Trash2, Volume2, type LucideIcon,
} from "lucide-react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useEffect, useRef, useState, type ReactNode } from "react";
import { AccountCard, useAccount } from "@/components/Account";
import { LanguageGrid } from "@/components/LanguagePicker";
import { CHAT_MODEL_KEY } from "@/components/ModelSwitch";
import { VoicePicker } from "@/components/VoicePicker";
import { useVoiceLoop } from "@/components/VoiceLoop";
import { setVoicePrefs, speak, spokenRoute, voicePrefs } from "@/lib/voice";
import { Button } from "@/components/ui/Button";
import { Card, Katori, PageTitle } from "@/components/ui/Card";
import { Chip } from "@/components/ui/Medical";
import { Banner } from "@/components/ui/Trust";
import { api, downloadFile, forgetPerson, setTokens } from "@/lib/api";
import { LANGS, fill, useI18n, tx } from "@/lib/i18n";
import { PalettePicker } from "@/components/PalettePicker";
import { usePrefs } from "@/lib/prefs";
import { useUiMode } from "@/lib/ui-mode";
import { clearOfflineData, notificationsOn, setNotifications, swSupported } from "@/components/DoseNotifier";

type Reminder = { medication_id: string; name: string; slot: string; time: string | null; timing: string | null };
type SectionId = "lang" | "look" | "reminders" | "privacy" | "account" | "help" | "advanced";
const SECTION_IDS: SectionId[] = ["lang", "look", "reminders", "privacy", "account", "help", "advanced"];
// Old links (/me/settings#reminders and the old section anchors) open the matching new section.
const LEGACY_HASH: Record<string, SectionId> = {
  reminders: "reminders", "s-lang": "lang", "s-colour": "look", "s-display": "look", "s-privacy": "privacy", "s-help": "help", "s-ai": "advanced",
};

/** Everything a section needs: the server settings, consents and reminders, loaded once for the whole page. */
type Ctx = {
  s: any; update: (patch: any) => Promise<void>;
  consents: string[]; toggleConsent: (purpose: string, on: boolean) => Promise<void>;
  rems: Reminder[]; notify: boolean; toggleNotify: () => Promise<void>;
  literacy: string | null; setLiteracy: (v: string) => void;
  erase: () => Promise<void>;
};

function Toggle({ label, help, checked, onChange, disabled }: { label: string; help?: ReactNode; checked: boolean; onChange: (v: boolean) => void; disabled?: boolean }) {
  return (
    <label className="flex min-h-14 cursor-pointer items-start justify-between gap-4 py-2">
      <span><span className="block font-semibold">{label}</span>{help && <span className="block text-[0.9375rem] text-muted">{help}</span>}</span>
      <input type="checkbox" role="switch" aria-checked={checked} checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)}
        className="mt-1 h-7 w-12 shrink-0 cursor-pointer appearance-none rounded-full bg-border-input shadow-[var(--well)] transition-colors before:block before:h-6 before:w-6
          before:translate-x-0.5 before:rounded-full before:bg-white before:transition-transform checked:bg-brand checked:before:translate-x-[22px]
          disabled:cursor-not-allowed disabled:opacity-50" />
    </label>
  );
}

function Group({ label, help, children }: { label: string; help?: ReactNode; children: ReactNode }) {
  return (
    <div role="radiogroup" aria-label={label}>
      <p className="mb-1.5 font-semibold">{label}</p>
      <div className="flex flex-wrap gap-2">{children}</div>
      {help && <p className="mt-1.5 text-[0.875rem] text-muted">{help}</p>}
    </div>
  );
}

/** Big radio cards: one line of name and one line of what it means. */
function Choices<T extends string>({ label, value, options, onPick }: { label: string; value: T; options: [T, string, string][]; onPick: (v: T) => void }) {
  return (
    <div>
      <p className="mb-1.5 font-semibold">{label}</p>
      <div role="radiogroup" aria-label={label} className="grid gap-2 sm:grid-cols-3">
        {options.map(([k, name, help]) => (
          <button key={k} type="button" role="radio" aria-checked={value === k} onClick={() => onPick(k)}
            className={`flex min-h-16 flex-col items-start justify-center gap-0.5 rounded-[16px] border-2 px-3 py-2 text-start transition-colors
              ${value === k ? "border-brand bg-brand-soft" : "border-border bg-surface hover:border-border-input"}`}>
            <span className="font-semibold">{name}</span>
            <span className="text-[0.875rem] leading-snug text-muted">{help}</span>
          </button>
        ))}
      </div>
    </div>
  );
}

function SubHead({ children }: { children: ReactNode }) {
  return <h3 className="border-t border-border pt-4 text-[0.8rem] font-extrabold uppercase tracking-widest text-muted">{children}</h3>;
}

const CONSENT_LABEL: Record<string, string> = {
  history_storage: "Save my chats, prescriptions and reports", cloud_speech: "Use India-hosted voice services when needed",
  cloud_llm_deidentified: "Send de-identified hard questions to a cloud AI", model_improvement: "Help improve prescription reading",
  cloud_llm_full: "Gemini answers: send questions, health context and photos to Google",
  cloud_voice: "Cloud voice (Sarvam / ElevenLabs): send my voice and read-aloud text",
  cloud_llm_live: "Gemini Live: send my microphone audio, and for Talk live the health context needed to answer, to Google",
};
// Shared online, one by one; saving chats has its own switch.
const ONLINE_CONSENTS = Object.keys(CONSENT_LABEL).filter((k) => k !== "history_storage");

export default function SettingsPage() {
  return <Suspense fallback={<div className="skeleton h-40" />}><SettingsInner /></Suspense>;
}

function SettingsInner() {
  const { t, lang } = useI18n();
  const desktop = useUiMode() === "desktop";
  const params = useSearchParams();
  const router = useRouter();
  const acct = useAccount();
  const asked = params.get("s") as SectionId | null;
  const open: SectionId | null = asked && SECTION_IDS.includes(asked) ? asked : desktop ? "lang" : null;

  useEffect(() => {
    const h = location.hash.slice(1);
    if (LEGACY_HASH[h]) router.replace(`/me/settings?s=${LEGACY_HASH[h]}`);
  }, [router]);

  const [s, setS] = useState<any>(null);
  const [rems, setRems] = useState<Reminder[]>([]);
  const [consents, setConsents] = useState<string[]>([]);
  const [notify, setNotify] = useState(false);
  const [literacy, setLit] = useState<string | null>(null);

  useEffect(() => {
    api<any>("/me/settings").then((res) => {
      setS(res);
      setVoicePrefs({ gender: res?.tts_voice_gender === "male" ? "male" : "female", localTts: res?.tts_engine || "auto" });
    }).catch(() => {});
    api<Reminder[]>("/me/reminders").then(setRems).catch(() => {});
    api<any>("/consents").then((c) => setConsents(c.active)).catch(() => {});
    api<any>("/me/profile").then((p) => setLit(p?.literacy_level ?? null)).catch(() => {});
  }, []);
  // Reminders are scheduled by <DoseNotifier> (service worker, with a "Taken" button) while the app is open.
  useEffect(() => { setNotify(notificationsOn() && typeof Notification !== "undefined" && Notification.permission === "granted"); }, []);

  const ctx: Ctx = {
    s, rems, notify, consents, literacy,
    update: async (patch) => {
      const res = await api<any>("/me/settings", { method: "PUT", body: JSON.stringify(patch) });
      setS(res);
      if (patch.tts_voice_gender !== undefined || patch.tts_engine !== undefined) {
        setVoicePrefs({
          gender: res?.tts_voice_gender === "male" ? "male" : "female",
          localTts: res?.tts_engine || "auto",
          ...(patch.tts_voice_gender !== undefined ? { voices: {} } : {}),
        });
      }
    },
    toggleConsent: async (purpose, on) => {
      const r = on ? await api<any>("/consents", { method: "POST", body: JSON.stringify({ purposes: [purpose] }) })
                   : await api<any>(`/consents/${purpose}`, { method: "DELETE" });
      setConsents(r.active);
    },
    toggleNotify: async () => { setNotify(await setNotifications(!notify)); },
    setLiteracy: (v) => {
      setLit(v);
      api("/me/profile", { method: "PUT", body: JSON.stringify({ literacy_level: v }) }).catch(() => {});
    },
    erase: async () => {
      if (!confirm(t.deleteConfirm)) return;
      await api("/me", { method: "DELETE" });
      await clearOfflineData();
      setTokens(null);
      forgetPerson();
      try { localStorage.clear(); } catch { /* ignore */ }
      location.href = "/welcome";
    },
  };

  const rows: { id: SectionId; icon: LucideIcon; title: string; sub: string }[] = [
    { id: "lang", icon: Languages, title: t.langVoice, sub: LANGS.find((l) => l.code === lang)?.label ?? "" },
    { id: "look", icon: Palette, title: t.stLookTitle, sub: t.stLookSub },
    { id: "reminders", icon: BellRing, title: t.reminders, sub: t.stRemindersSub },
    { id: "privacy", icon: Lock, title: t.stPrivacyTitle, sub: s ? (s.offline_mode ? t.stOnlineIsOff : t.stOnlineIsOn) : "" },
    { id: "account", icon: CircleUserRound, title: t.stAccount, sub: acct?.email ?? t.stNotSignedIn },
    { id: "help", icon: HelpCircle, title: t.help, sub: t.stHelpSub },
  ];
  const advanced = { id: "advanced" as const, icon: SlidersHorizontal, title: t.stAdvanced, sub: t.stAdvancedSub };
  const titleOf = (id: SectionId) => (id === "advanced" ? advanced : rows.find((r) => r.id === id)!).title;

  const row = (r: { id: SectionId; icon: LucideIcon; title: string; sub: string }, small = false) => {
    const current = desktop && open === r.id;
    return (
      <li key={r.id}>
        <Link href={`/me/settings?s=${r.id}`} replace={desktop} scroll={!desktop} aria-current={current ? "page" : undefined}
          className={`flex w-full items-center gap-3 px-4 text-start transition-colors duration-[120ms] ${small ? "min-h-14 py-2" : "min-h-[4.5rem] py-3"}
            ${current ? "bg-brand-soft" : "hover:bg-surface-2"}`}>
          <Katori icon={r.icon} size={small ? 36 : 40} />
          <span className="min-w-0 flex-1">
            <span className={`block font-semibold ${small ? "text-[0.9375rem]" : ""}`}>{r.title}</span>
            {r.sub && <span className={`block text-muted ${small ? "text-[0.8125rem]" : "text-[0.9375rem]"}`}>{r.sub}</span>}
          </span>
          <ChevronRight aria-hidden className="h-5 w-5 shrink-0 text-muted rtl:rotate-180" />
        </Link>
      </li>
    );
  };

  const list = (
    <nav aria-label={t.settingsTitle} className="space-y-4">
      <ul className="divide-y divide-border overflow-hidden rounded-[22px] border border-border bg-surface shadow-[var(--rim),var(--e1)]">
        {rows.map((r) => row(r))}
      </ul>
      <a href="tel:108" className="flex min-h-14 items-center justify-center gap-2 rounded-[18px] bg-emergency px-4 font-bold text-white hover:brightness-110">
        <Phone aria-hidden className="h-5 w-5" />{t.call108}
      </a>
      <ul className="overflow-hidden rounded-[18px] border border-border bg-surface">{row(advanced, true)}</ul>
    </nav>
  );

  const body = open && (
    <>
      {open === "lang" && <LanguageSection c={ctx} />}
      {open === "look" && <LookSection />}
      {open === "reminders" && <RemindersSection c={ctx} />}
      {open === "privacy" && <PrivacySection c={ctx} />}
      {open === "account" && <AccountCard bare />}
      {open === "help" && <HelpSection />}
      {open === "advanced" && <AdvancedSection c={ctx} />}
    </>
  );

  if (desktop) {
    return (
      <div className="stage-page mx-auto max-w-[1120px] space-y-4">
        <div className="flex items-center gap-2">
          <Link href="/me" className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2" aria-label={t.back ?? "Back"}>
            <span aria-hidden className="rtl:rotate-180">←</span></Link>
          <PageTitle>{t.settingsTitle}</PageTitle>
        </div>
        <div className="grid grid-cols-[320px_minmax(0,1fr)] gap-8">
          <div className="sticky top-28 h-fit">{list}</div>
          <Card as="div" className="min-w-0 space-y-4" aria-labelledby="settings-panel-title">
            <h2 id="settings-panel-title" className="text-[1.5rem]">{open && titleOf(open)}</h2>
            {body}
          </Card>
        </div>
      </div>
    );
  }

  if (!open) {
    return (
      <div className="stage-page mx-auto max-w-3xl space-y-4">
        <div className="flex items-center gap-2">
          <Link href="/me" className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2" aria-label={t.back ?? "Back"}>
            <span aria-hidden className="rtl:rotate-180">←</span></Link>
          <PageTitle>{t.settingsTitle}</PageTitle>
        </div>
        {list}
      </div>
    );
  }

  return (
    <div className="stage-page mx-auto max-w-3xl space-y-4">
      <div className="flex items-center gap-2">
        <Link href="/me/settings" className="grid h-11 w-11 place-items-center rounded-full hover:bg-surface-2" aria-label={`${t.back ?? "Back"}: ${t.settingsTitle}`}>
          <span aria-hidden className="rtl:rotate-180">←</span></Link>
        <PageTitle>{titleOf(open)}</PageTitle>
      </div>
      <Card as="div" className="space-y-4">{body}</Card>
    </div>
  );
}

// ---------------------------------------------------------------- sections

function LanguageSection({ c }: { c: Ctx }) {
  const { t, lang } = useI18n();
  const { prefs, setPrefs } = usePrefs();
  const loop = useVoiceLoop();
  const [all, setAll] = useState(false);
  const [autoLang, setAutoLang] = useState(false);
  useEffect(() => { setAutoLang(!!voicePrefs().autoLang); }, []);
  const { s, update } = c;
  // One choice for how answers read: the answer style (server) and the reading level (profile) move together.
  const style = s?.response_style === "detailed" ? "full" : c.literacy === "non_reader" ? "spoken" : "short";
  const pickStyle = (v: "short" | "spoken" | "full") => {
    const rs = v === "full" ? "detailed" : "direct";
    update({ response_style: rs });
    try { localStorage.setItem("sushrut.responseStyle", rs); } catch { /* ignore */ }
    c.setLiteracy(v === "full" ? "fluent" : v === "spoken" ? "non_reader" : "limited");
  };
  // Slow speech also gives you longer pauses in live talk (the old "elderly" speech mode).
  const pickSpeed = (v: "slow" | "normal" | "fast") => {
    setPrefs({ rate: v });
    const mode = v === "slow" ? "elderly" : "general";
    if (s && (s.speech_mode ?? "general") !== mode) update({ speech_mode: mode });
    try { localStorage.setItem("sushrut.speechMode", mode); } catch { /* ignore */ }
  };
  return (
    <div className="space-y-5">
      <div>
        <p className="mb-1.5 font-semibold">{t.stAppLanguage}</p>
        <LanguageGrid limit={all ? undefined : 4} />
        <button type="button" onClick={() => setAll(!all)} aria-expanded={all}
          className="mt-2 min-h-12 font-semibold text-info underline">{all ? t.stShowFewerLangs : fill(t.stShowAllLangs, { n: LANGS.length })}</button>
      </div>
      {s && (
        <Choices label={t.stHowWritten} value={style} onPick={pickStyle}
          options={[["short", t.stShort, t.stShortHelp], ["spoken", t.stSpoken, t.stSpokenHelp], ["full", t.stFull, t.stFullHelp]]} />
      )}
      <div className="divide-y divide-border">
        {s && <Toggle label={t.setReadAnswersAloudAutomatically} help={t.setWhenYouAskBy}
                      checked={!!s.voice_autoplay} onChange={(v) => update({ voice_autoplay: v })} />}
        <Toggle label={t.stTalkNoTap} help={t.handsFreeHelp} checked={!!loop?.on} onChange={() => { loop?.toggle(); }} />
        <Toggle label={t.stNoticeLang} help={t.autoLangHelp} checked={autoLang}
          onChange={(v) => { setAutoLang(v); setVoicePrefs({ autoLang: v }); }} />
      </div>
      <Group label={t.speechSpeed} help={t.stSpeedSlowHelp}>
        {([["slow", t.speedSlow], ["normal", t.speedNormal], ["fast", t.speedFast]] as const).map(([v, l]) => (
          <Chip key={v} selected={prefs.rate === v} onClick={() => pickSpeed(v)}>{l}</Chip>
        ))}
      </Group>
      {s && (
        <Group label={t.stVoice}>
          {([["female", t.stWoman], ["male", t.stMan]] as const).map(([k, l]) => (
            <Chip key={k} selected={(s.tts_voice_gender ?? "female") === k} onClick={() => update({ tts_voice_gender: k })}>{l}</Chip>
          ))}
          <button type="button" onClick={() => speak(t.stVoiceSample, lang)}
            className="inline-flex min-h-12 items-center gap-1.5 rounded-full bg-surface-2 px-4 font-semibold hover:bg-border">
            <Volume2 aria-hidden className="h-5 w-5" />{t.tryVoice}</button>
        </Group>
      )}
    </div>
  );
}

function LookSection() {
  const { t } = useI18n();
  const { prefs, setPrefs } = usePrefs();
  return (
    <div className="space-y-5">
      <Group label={t.textSize}>
        {([["md", "A"], ["lg", "A+"], ["xl", "A++"]] as const).map(([v, l]) => (
          <Chip key={v} selected={prefs.text === v} onClick={() => setPrefs({ text: v })} className={v === "md" ? "" : v === "lg" ? "text-[1.15rem]" : "text-[1.3rem]"}>{l}</Chip>
        ))}
      </Group>
      <div className="divide-y divide-border">
        <Toggle label={t.simpleMode} help={t.simpleModeHelp} checked={prefs.simple} onChange={(v) => setPrefs({ simple: v })} />
        <Toggle label={t.highContrast} help={t.setBlackTextAndBorders} checked={prefs.contrast === "high"} onChange={(v) => setPrefs({ contrast: v ? "high" : "normal" })} />
        <Toggle label={t.reduceMotion} help={t.setTurnsOffPulsingAnd} checked={prefs.motion === "reduce"} onChange={(v) => setPrefs({ motion: v ? "reduce" : "auto" })} />
      </div>
      <Group label={t.theme}>
        {([["auto", (t as any).themeSystem || t.themeAuto], ["light", t.themeLight], ["dim", t.themeDim], ["dark", t.themeDark]] as const).map(([v, l]) => (
          <Chip key={v} selected={prefs.theme === v} onClick={() => setPrefs({ theme: v })}>{l}</Chip>
        ))}
      </Group>
      <div>
        <p className="mb-1.5 font-semibold">{t.stColours}</p>
        <PalettePicker />
      </div>
      <div>
        <p className="mb-1.5 font-semibold">{t.assistantOrb}</p>
        <div className="grid grid-cols-2 gap-2">
          {([["neural", (t as any).orbNeural, (t as any).orbNeuralHelp], ["classic", (t as any).orbClassic, (t as any).orbClassicHelp]] as const).map(([id, name, help]) => (
            <button key={id} type="button" aria-pressed={(prefs.orbStyle || "neural") === id} onClick={() => setPrefs({ orbStyle: id })}
              className={`rounded-[16px] border-2 p-3 text-start ${(prefs.orbStyle || "neural") === id ? "border-brand bg-brand-soft" : "border-border bg-surface hover:border-border-input"}`}>
              <span className="block font-semibold">{name}</span>
              <span className="mt-1 block text-[0.8125rem] text-muted">{help}</span>
            </button>
          ))}
        </div>
      </div>
      <Group label={t.stLayoutComputers} help={t.layoutHelp}>
        {([["auto", t.layoutAuto], ["desktop", t.layoutDesktop], ["mobile", t.layoutMobile]] as const).map(([v, l]) => (
          <Chip key={v} selected={prefs.ui === v} onClick={() => setPrefs({ ui: v })}>{l}</Chip>
        ))}
      </Group>
    </div>
  );
}

function RemindersSection({ c }: { c: Ctx }) {
  const { t } = useI18n();
  const { s, update, rems, notify } = c;
  return (
    <div className="space-y-4">
      <Toggle label={t.stRemindHere} help={swSupported() ? t.stRemindHereHelp : t.remindersNeedsSecure}
        checked={notify} disabled={!swSupported() || (!rems.length && !notify)} onChange={() => { c.toggleNotify(); }} />
      {s && (
        <fieldset>
          <legend className="mb-1.5 font-semibold">{t.stReminderTimes}</legend>
          <div className="grid gap-2 sm:grid-cols-3">
            {(["morning", "afternoon", "night"] as const).map((slot) => (
              <label key={slot} className="font-semibold">{t[slot]}
                <input type="time" className="input mt-1 font-mono" value={s.reminder_times?.[slot] ?? ""}
                  onChange={(e) => update({ reminder_times: { [slot]: e.target.value } })} /></label>
            ))}
          </div>
        </fieldset>
      )}
      <Button variant="secondary" icon={CalendarPlus} disabled={!rems.length}
        onClick={() => downloadFile("/me/reminders.ics", "sushrutai-reminders.ics")}>{t.remindersCalendar}</Button>
      <p className="text-[0.9375rem] text-muted">
        {rems.length ? t.stRemListNote : t.noReminders}{" "}
        <Link href="/medicines" className="font-semibold text-info underline">{t.stOpenMeds}</Link>
      </p>
      <TelegramSetting />
    </div>
  );
}

/** "Connect Telegram": a one-time link (10 minutes) that opens the bot and joins that chat to this account.
 *  Hidden when the server has no Telegram bot (the routes answer 404). */
function TelegramSetting() {
  const { t } = useI18n();
  const [st, setSt] = useState<{ available: boolean; linked: boolean } | null>(null);
  const [opened, setOpened] = useState(false);
  const [busy, setBusy] = useState(false);
  const load = () => api<{ available: boolean; linked: boolean }>("/channels/telegram/link", {}, true, true)
    .then(setSt).catch(() => setSt(null));
  useEffect(() => { load(); }, []);
  if (!st || !st.available) return null;
  const connect = async () => {
    setBusy(true);
    try {
      const r = await api<{ url: string }>("/channels/telegram/link-token", { method: "POST" });
      window.open(r.url, "_blank", "noopener");
      setOpened(true);
    } finally { setBusy(false); }
  };
  const disconnect = async () => {
    setBusy(true);
    try { await api("/channels/telegram/link", { method: "DELETE" }); setOpened(false); await load(); }
    finally { setBusy(false); }
  };
  return (
    <div>
      <p className="mb-1.5 font-semibold">{t.stTelegram}</p>
      <p className="mb-2 text-[0.875rem] text-muted">{t.stTelegramHelp}</p>
      {st.linked ? (
        <div className="flex flex-wrap items-center gap-3">
          <span>{t.stTelegramConnected}</span>
          <Button variant="secondary" disabled={busy} onClick={disconnect}>{t.stTelegramDisconnect}</Button>
        </div>
      ) : (
        <div className="space-y-2">
          <Button variant="secondary" disabled={busy} onClick={connect}>{t.stTelegramConnect}</Button>
          {opened && <p className="text-[0.9375rem] text-muted">{t.stTelegramOpened}</p>}
        </div>
      )}
    </div>
  );
}

function PrivacySection({ c }: { c: Ctx }) {
  const { t } = useI18n();
  const { s, update, consents, toggleConsent } = c;
  const online = s ? !s.offline_mode : false;
  return (
    <div className="space-y-4">
      {s && (
        <div className="rounded-[16px] border border-border bg-surface-2/60 px-4">
          <Toggle label={t.stOnline} checked={online} disabled={!!s.offline_forced_by_server}
            help={s.offline_forced_by_server ? t.stOnlineForced : online ? t.stOnlineOnHelp : t.stOnlineOffHelp}
            onChange={(v) => update({ offline_mode: !v })} />
          <details className="group border-t border-border">
            <summary className="flex min-h-12 cursor-pointer list-none items-center justify-between gap-2 font-semibold text-info">
              {t.stSeeShared}<ChevronRight aria-hidden className="h-5 w-5 transition-transform group-open:rotate-90" />
            </summary>
            <div className="divide-y divide-border pb-2">
              {ONLINE_CONSENTS.map((k) => (
                <Toggle key={k} label={tx(t, CONSENT_LABEL[k])} checked={consents.includes(k)} onChange={(v) => toggleConsent(k, v)} />
              ))}
            </div>
          </details>
        </div>
      )}
      <div className="divide-y divide-border">
        <Toggle label={t.stKeepChats} help={t.stKeepChatsHelp} checked={consents.includes("history_storage")}
          onChange={(v) => toggleConsent("history_storage", v)} />
        {s && <Toggle label={t.stSos} help={t.stSosHelp} checked={s.sos_enabled !== false} onChange={(v) => update({ sos_enabled: v })} />}
      </div>
      <div className="space-y-3 border-t border-border pt-4">
        <Button variant="secondary" icon={Download} onClick={() => downloadFile("/me/export", "sushrutai-my-data.json")}>{t.exportData}</Button>
        <div className="rounded-[16px] border border-danger/40 bg-danger-soft/50 p-3">
          <p className="mb-2 text-[0.9375rem]">{t.stDeleteWarn}</p>
          <Button variant="danger" icon={Trash2} onClick={c.erase}>{t.deleteData}</Button>
        </div>
      </div>
    </div>
  );
}

function HelpSection() {
  const { t } = useI18n();
  return (
    <div className="space-y-3">
      <Banner tone="info" title={t.aboutAi}>
        <ul className="list-disc space-y-1 ps-5">
          <li>{t.setTheAssistantRunsOn}</li>
          <li>{t.setItReadsAbout9}</li>
          <li>{t.setEmergencyWordsLikeChest}</li>
          <li>{t.setForXRaysIt}</li>
        </ul>
      </Banner>
      <p className="font-semibold">{t.setAmbulance108Emergency112}</p>
    </div>
  );
}

function AdvancedSection({ c }: { c: Ctx }) {
  const { t } = useI18n();
  const { prefs, setPrefs } = usePrefs();
  const { s, update, consents, toggleConsent } = c;
  const [care, setCare] = useState(false);
  useEffect(() => { setCare(!!voicePrefs().voiceCare); }, []);
  if (!s) return <div className="skeleton h-40" />;
  return (
    <div className="space-y-5">
      <h3 className="text-[0.8rem] font-extrabold uppercase tracking-widest text-muted">{t.stAdvModels}</h3>
      <div className="space-y-2">
        <div>
          <p className="font-semibold">{t.answerSpeed}</p>
          <p className="text-[0.875rem] text-muted">{t.answerSpeedHelp}</p>
        </div>
        <div role="radiogroup" aria-label={t.answerSpeed} className="grid gap-2 sm:grid-cols-3">
          {([["auto", t.modelAuto, t.modelAutoHelp], ["balanced", t.modelBalanced, t.modelBalancedHelp], ["fast", t.modelFast, t.modelFastHelp],
             ["instant", t.modelInstant, t.modelInstantHelp], ["cloud", t.modelCloud, t.modelCloudHelp],
             ["gemini", t.modelGemini, t.modelGeminiHelp], ["gemini_fast", t.modelGeminiFast, t.modelGeminiFastHelp]] as const)
            .filter(([k]) => (s.model_options ?? ["balanced"]).includes(k))
            .map(([k, label, help]) => {
              const offlineBlocked = s.offline_mode && (k === "cloud" || k.startsWith("gemini"));
              const on = (s.model_pref ?? "auto") === k;
              return (
                <button key={k} type="button" role="radio" aria-checked={on} disabled={offlineBlocked}
                  onClick={async () => {
                    if (k === "cloud" && !consents.includes("cloud_llm_deidentified")) {
                      if (!window.confirm(t.cloudConsent)) return;
                      await toggleConsent("cloud_llm_deidentified", true);
                    }
                    if (k.startsWith("gemini") && !consents.includes("cloud_llm_full")) {
                      if (!window.confirm(t.geminiConsent)) return;
                      await toggleConsent("cloud_llm_full", true);
                    }
                    try { localStorage.setItem(CHAT_MODEL_KEY, k); } catch { /* ignore */ }
                    update({ model_pref: k });
                  }}
                  className={`flex min-h-20 flex-col items-start gap-1 rounded-[16px] border-2 p-3 text-start transition-colors disabled:cursor-not-allowed disabled:opacity-60
                    ${on ? "border-brand bg-brand-soft" : "border-border bg-surface hover:border-border-input"}`}>
                  <span className="font-semibold">{label}</span>
                  <span className="text-[0.8125rem] leading-snug text-muted">{offlineBlocked ? t.modelOfflineNeeds : help}</span>
                </button>
              );
            })}
        </div>
      </div>
      <Group label={t.setPreferredTranslationModel} help={t.setAutoUsesIndictrans2Locally}>
        {([["auto", "Auto (Recommended)"], ["indictrans2", "IndicTrans2 (Local)"], ["llm", "Local LLM (Ollama)"], ["gemini", "Gemini API"]] as const).map(([k, label]) => (
          <Chip key={k} selected={(s.translation_model ?? "auto") === k}
            onClick={async () => {
              if (s.offline_mode && k === "gemini") return;
              if (k === "gemini" && !consents.includes("cloud_llm_full")) {
                if (!window.confirm(t.geminiConsent)) return;
                await toggleConsent("cloud_llm_full", true);
              }
              update({ translation_model: k });
            }}>{tx(t, label)}</Chip>
        ))}
      </Group>

      <SubHead>{t.stAdvVoice}</SubHead>
      <Group label={t.setLocalTtsEngine} help={t.setKokoro82mIndicParler}>
        {([["auto", "Auto (Kokoro + Parler / MMS)"], ["kokoro", "Kokoro-82M (Fast HI/EN)"], ["parler", "Indic Parler-TTS"], ["mms", "MMS-TTS (Lightweight)"]] as const).map(([k, label]) => (
          <Chip key={k} selected={(s.tts_engine ?? "auto") === k} onClick={() => update({ tts_engine: k })}>{tx(t, label)}</Chip>
        ))}
      </Group>
      <SpokenAnswerSetting consents={consents} onConsent={(p) => toggleConsent(p, true)} offline={!!s.offline_mode} />
      <VoiceEngineSetting consents={consents} onConsent={(p) => toggleConsent(p, true)} offline={!!s.offline_mode} />
      <VoicePicker />
      <Toggle label={t.voiceCareSetting} help={t.voiceCareHelp} checked={care}
        onChange={(v) => { setCare(v); setVoicePrefs({ voiceCare: v }); }} />

      <SubHead>{t.stAdvOther}</SubHead>
      <Toggle label={t.setNeuralCorrelationEngineGnn} help={t.setUseGpuCpuNeural} checked={s.neural_correlation_enabled !== false}
        onChange={(v) => update({ neural_correlation_enabled: v })} />
      <Group label={t.setChatResponseLayout} help={t.setV2DisplaysDoctorTo}>
        {([["v1", t.setChatV1Classic], ["v2", t.setChatV2ModularCards]] as const).map(([v, l]) => (
          <Chip key={v} selected={(prefs.chatUi ?? "v2") === v} onClick={() => setPrefs({ chatUi: v })}>{l}</Chip>
        ))}
      </Group>
      <DeviceInfo />
    </div>
  );
}

/** Spoken questions: Transcribe Live, the answer model chosen above, then playback in the heard language. */
function SpokenAnswerSetting({ consents, onConsent, offline }: { consents: string[]; onConsent: (p: string) => Promise<void>; offline: boolean }) {
  const { t } = useI18n();
  const [on, setOn] = useState(false);
  const [playback, setPlayback] = useState<"device" | "gemini_tts">("device");
  const first = useRef(true);
  useEffect(() => {
    if (!first.current) return;
    first.current = false;
    setOn(spokenRoute());
    setPlayback(voicePrefs().playback ?? (spokenRoute() ? "gemini_tts" : "device"));
  }, []);
  const enable = async (v: boolean) => {
    if (v && !offline) {
      if (!consents.includes("cloud_llm_live")) {
        if (!window.confirm(t.liveConsent)) return;
        await onConsent("cloud_llm_live");
      }
      if (!consents.includes("cloud_llm_full")) {
        if (!window.confirm(t.geminiConsent)) return;
        await onConsent("cloud_llm_full");
      }
    }
    setOn(v);
    setVoicePrefs({ spoken: v, playback: v ? "gemini_tts" : "device" });
    if (v) setPlayback("gemini_tts");
  };
  const pickPlayback = async (p: "device" | "gemini_tts") => {
    if (p === "gemini_tts" && !consents.includes("cloud_llm_live")) {
      if (!window.confirm(t.liveConsent)) return;
      await onConsent("cloud_llm_live");
    }
    setPlayback(p);
    setVoicePrefs({ playback: p });
  };
  return (
    <div>
      <Toggle label={t.spokenAnswer} help={t.spokenAnswerHelp} checked={on} disabled={offline} onChange={enable} />
      <p className="mb-2 mt-2 font-semibold">{t.playbackVoice}</p>
      <div className="flex flex-wrap gap-2">
        <Chip selected={playback === "device"} onClick={() => pickPlayback("device")}>{t.playbackDevice}</Chip>
        <Chip selected={playback === "gemini_tts"} onClick={() => { if (!offline) pickPlayback("gemini_tts"); }}>{t.playbackGemini}</Chip>
      </div>
    </div>
  );
}

/** Read-aloud and listening engine: this device / local voices, or a cloud voice the person chooses. */
function VoiceEngineSetting({ consents, onConsent, offline }: { consents: string[]; onConsent: (p: string) => Promise<void>; offline: boolean }) {
  const { t } = useI18n();
  const [engine, setEngine] = useState<string>("local");
  const [cloud, setCloud] = useState<string[]>([]);
  const [live, setLive] = useState<string[]>([]);
  const [talk, setTalk] = useState<string>("off");
  useEffect(() => {
    setEngine(voicePrefs().engine ?? "local");
    setTalk(voicePrefs().talk ?? "off");
    api<{ cloud_voices?: string[]; live_voices?: string[] }>("/voice/engines").then((r) => {
      setCloud(r.cloud_voices ?? []);
      setLive(r.live_voices ?? []);
    }).catch(() => {});
  }, []);
  const pick = async (e: string) => {
    const gemini = e.startsWith("gemini_");
    const purpose = gemini ? "cloud_llm_live" : "cloud_voice";
    if (e !== "local" && !consents.includes(purpose)) {
      if (!window.confirm(gemini ? t.liveConsent : t.cloudVoiceConsent)) return;
      await onConsent(purpose);
    }
    setEngine(e);
    setVoicePrefs({ engine: e as any });
  };
  const pickTalk = async (v: "off" | "gemini_talk" | "gemini_flash") => {
    if (v !== "off" && !consents.includes("cloud_llm_live")) {
      if (!window.confirm(t.liveConsent)) return;
      await onConsent("cloud_llm_live");
    }
    setTalk(v);
    setVoicePrefs({ talk: v });
  };
  const name: Record<string, string> = { sarvam: "Sarvam AI", elevenlabs: "ElevenLabs", gemini_transcribe: t.geminiTranscribe };
  const opts: [string, string][] = [
    ["local", t.voiceEngineLocal],
    ...cloud.map((c) => [c, name[c] || c] as [string, string]),
    ...(live.includes("gemini_transcribe") ? [["gemini_transcribe", t.geminiTranscribe] as [string, string]] : []),
  ];
  return (
    <div>
      <p className="mb-2 font-semibold">{t.voiceEngine}</p>
      <div className="flex flex-wrap gap-2">
        {opts.map(([k, l]) => <Chip key={k} selected={engine === k} onClick={() => { if (k === "local" || !offline) pick(k); }}>{l}</Chip>)}
      </div>
      {cloud.length === 0 && !live.length && <p className="mt-1 text-[0.875rem] text-muted">{t.voiceEngineNoKeys}</p>}
      {live.includes("gemini_talk") && (
        <div className="pt-4">
          <p className="mb-2 font-semibold">{t.liveTalk}</p>
          <div className="flex flex-wrap gap-2">
            {(["off", "gemini_talk", "gemini_flash"] as const).map((k) => (
              <Chip key={k} selected={talk === k} onClick={() => { if (k === "off" || !offline) pickTalk(k); }}>
                {k === "off" ? t.voiceEngineLocal : k === "gemini_flash" ? t.liveFlash : t.liveTalk}
              </Chip>
            ))}
          </div>
          <p className="mt-1 text-[0.875rem] text-muted">{talk === "gemini_flash" ? t.liveFlashHelp : t.liveTalkHelp}</p>
        </div>
      )}
    </div>
  );
}

// model names as people know them (product names, not translated)
const SPEECH_MODEL_NAMES: Record<string, string> = {
  it2: "IndicTrans2 (translation)", conformer: "IndicConformer (listening)", whisper: "Whisper (listening)",
  lid: "Whisper (language detection)", mms: "MMS (read-aloud)", parler: "Indic Parler (read-aloud)",
  kokoro: "Kokoro-82M (read-aloud)",
};

/** This computer: memory, graphics memory, and which models are loaded right now. */
function DeviceInfo() {
  const { t } = useI18n();
  const [d, setD] = useState<any>(null);
  useEffect(() => { api("/system/device").then(setD).catch(() => {}); }, []);
  if (!d) return null;
  const loaded = [...(d.ollama_loaded ?? []).map((m: any) => `${m.name} (${m.vram_gb} GB)`),
                  ...Object.keys(d.speech_models_loaded ?? {}).map((k) => SPEECH_MODEL_NAMES[k] ?? k)];
  return (
    <div className="rounded-[14px] bg-surface-2 p-3 text-[0.9375rem]">
      <p className="font-semibold">{t.thisComputer}</p>
      <p className="text-muted">{[d.ram_gb && `${d.ram_gb} GB RAM (${d.ram_free_pct}% free)`, d.gpu && `${d.gpu} · ${d.vram_gb} GB`, `${d.cpu_cores} CPU threads`].filter(Boolean).join(" · ")}</p>
      <p className="text-muted">{t.modelsLoaded}: {loaded.join(", ") || t.none}</p>
    </div>
  );
}
