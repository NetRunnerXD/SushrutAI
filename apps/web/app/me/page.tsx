"use client";

import { Activity, ChevronRight, IdCard, Pencil, Phone, Plus, Ruler, Settings, Users, Venus, X } from "lucide-react";
import Link from "next/link";
import { useEffect, useState, type ReactNode, Suspense } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { AccountCard } from "@/components/Account";
import { FamilyTiers, useActiveProfile } from "@/components/Family";
import { Button } from "@/components/ui/Button";
import { Card, Katori } from "@/components/ui/Card";
import { Chip } from "@/components/ui/Medical";
import { Sheet } from "@/components/ui/Sheet";
import { Banner } from "@/components/ui/Trust";
import { api } from "@/lib/api";
import { fill, useI18n, tx } from "@/lib/i18n";
import { useUiMode } from "@/lib/ui-mode";

const COMMON_ALLERGIES = ["Penicillin", "Sulfa drugs", "Aspirin / NSAIDs", "Peanuts", "Dust", "Seafood", "Eggs", "Milk"];
const COMMON_CONDITIONS = ["Diabetes", "High blood pressure", "Asthma", "Thyroid", "Heart disease", "Kidney disease", "Arthritis"];
const STATES = [["AP", "Andhra Pradesh"], ["AS", "Assam"], ["BR", "Bihar"], ["CG", "Chhattisgarh"], ["DL", "Delhi"], ["GA", "Goa"],
  ["GJ", "Gujarat"], ["HR", "Haryana"], ["HP", "Himachal Pradesh"], ["JH", "Jharkhand"], ["KA", "Karnataka"], ["KL", "Kerala"],
  ["MP", "Madhya Pradesh"], ["MH", "Maharashtra"], ["ML", "Meghalaya"], ["MZ", "Mizoram"], ["OR", "Odisha"], ["PB", "Punjab"],
  ["RJ", "Rajasthan"], ["TN", "Tamil Nadu"], ["TG", "Telangana"], ["TR", "Tripura"], ["UP", "Uttar Pradesh"], ["UK", "Uttarakhand"],
  ["WB", "West Bengal"], ["JK", "Jammu & Kashmir"]];

type Section = "basics" | "body" | "blood" | "lifestyle" | "women" | "contact" | "allergy" | "condition";

function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="block text-[0.9375rem] font-semibold">{label}<div className="mt-1 font-normal">{children}</div></label>;
}

function Seg({ value, options, onChange, label }: { value: any; options: [string, string][]; onChange: (v: string | null) => void; label: string }) {
  return (
    <div role="radiogroup" aria-label={label} className="flex flex-wrap gap-2">
      {options.map(([v, l]) => <Chip key={v} selected={value === v} onClick={() => onChange(value === v ? null : v)}>{l}</Chip>)}
    </div>
  );
}

function MeInner() {
  const params = useSearchParams();
  const router = useRouter();
  useEffect(() => {
    if (params.get("panel") === "settings") router.replace("/me/settings");
  }, [params, router]);
  if (params.get("panel") === "settings") return <div className="skeleton h-40" />;
  return <MeProfile />;
}

export default function Me() {
  return <Suspense><MeInner /></Suspense>;
}

function MeProfile() {
  const { t } = useI18n();
  const who = useActiveProfile();
  const desktop = useUiMode() === "desktop";
  const [p, setP] = useState<any>(null);
  const [draft, setDraft] = useState<any>({});
  const [allergies, setAllergies] = useState<any[]>([]);
  const [conds, setConds] = useState<any[]>([]);
  const [edit, setEdit] = useState<Section | null>(null);
  const [addA, setAddA] = useState("");
  const [addC, setAddC] = useState("");
  const [msg, setMsg] = useState<string | null>(null);

  const load = async () => {
    setP(await api("/me/profile"));
    setAllergies(await api("/me/allergies"));
    setConds(await api("/me/conditions"));
  };
  useEffect(() => { load(); }, []);
  if (!p) return <div className="skeleton h-40" />;

  const open = (s: Section) => { setDraft({ ...p }); setEdit(s); };
  async function save() {
    const keys = ["name", "age", "dob", "sex", "blood_group", "height_cm", "state_code", "diet", "smoking_status", "tobacco_chewing", "alcohol_units_wk",
      "activity_level", "pregnancy_status", "lactating", "emergency_contact", "occupation", "sleep", "hydration", "healthcare_access"];
    const body: any = {};
    for (const k of keys) if (draft[k] !== undefined && draft[k] !== "" && draft[k] !== p[k]) body[k] = draft[k];
    if (body.age !== undefined) body.age = Number(body.age);
    if (body.height_cm) body.height_cm = Number(body.height_cm);
    if (body.alcohol_units_wk) body.alcohol_units_wk = Number(body.alcohol_units_wk);
    try {
      setP(await api("/me/profile", { method: "PUT", body: JSON.stringify(body) }));
      if (draft._weight) await api("/me/vitals", { method: "POST", body: JSON.stringify([{ type: "weight", value: Number(draft._weight) }] ) });
      setEdit(null); setMsg(t.saved); load();
    } catch (e: any) { setMsg(e.message); }
  }
  const set = (k: string, v: any) => setDraft((d: any) => ({ ...d, [k]: v }));
  async function addAllergy(s: string) { if (!s.trim()) return; await api("/me/allergies", { method: "POST", body: JSON.stringify({ substance: s.trim() }) }); setAddA(""); load(); }
  async function addCond(s: string) { if (!s.trim()) return; await api("/me/conditions", { method: "POST", body: JSON.stringify({ display: s.trim() }) }); setAddC(""); load(); }

  const name = who ? who.name : (p.name || t.profileTitle);
  const initials = String(who ? who.name : p.name ?? "").trim().split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join("").toUpperCase();
  const age = p.age != null ? p.age : p.dob ? new Date().getFullYear() - Number(String(p.dob).slice(0, 4)) : null;
  const sexLabel = p.sex === "female" ? t.female : p.sex === "male" ? t.male : p.sex === "intersex" ? t.meIntersex : null;
  const facts = [age != null && fill(t.yearsOld, { n: age }), sexLabel, STATES.find((s) => s[0] === p.state_code)?.[1]].filter(Boolean).join(" · ");

  const about: { key: Section; icon: any; title: string; summary: string; show?: boolean }[] = [
    { key: "body", icon: Ruler, title: t.body,
      summary: [p.height_cm && `${p.height_cm} cm`, p.bmi && `BMI ${p.bmi.value} (${p.bmi.category})`].filter(Boolean).join(" · ") },
    { key: "lifestyle", icon: Activity, title: t.mpDailyLife,
      summary: [p.occupation, p.diet, p.smoking_status && `smoking: ${p.smoking_status}`, p.activity_level].filter(Boolean).join(" · ") },
    { key: "women", icon: Venus, title: t.womensHealth, show: p.sex === "female", summary: p.pregnancy_status?.replace("_", " ") ?? "" },
  ];

  const rowCls = "flex min-h-[4.5rem] w-full items-center gap-3 px-4 py-3 text-start hover:bg-surface-2";
  const listCls = "divide-y divide-border overflow-hidden rounded-[22px] border border-border bg-surface shadow-[var(--rim),var(--e1)]";

  const removable = (label: string, onRemove: () => void, danger: boolean) => (
    <li key={label} className={`inline-flex min-h-12 items-center gap-1 rounded-full ps-3 font-semibold ${danger ? "bg-danger-soft text-danger" : "bg-surface-2"}`}>{label}
      <button aria-label={`${t.removeRow} ${label}`} onClick={onRemove} className="grid h-12 w-12 place-items-center"><X aria-hidden className="h-4 w-4" /></button></li>
  );

  const emergency = (
    <Card className="space-y-4 border-2 border-danger" aria-labelledby="mp-emergency">
      <div>
        <h2 id="mp-emergency" className="text-[1.25rem]">{t.mpEmergencyTitle}</h2>
        <p className="text-[0.9375rem] text-muted">{t.showToResponder}</p>
      </div>
      <div className="flex items-center justify-between gap-3">
        <div><p className="text-[0.9375rem] text-muted">{t.bloodGroup}</p><p className="display text-[1.5rem] font-bold">{p.blood_group ?? t.mpNotAdded}</p></div>
        <Button variant="secondary" onClick={() => open("blood")}>{t.mpChange}</Button>
      </div>
      <div className="border-t border-border pt-3">
        <div className="mb-2 flex items-center justify-between gap-3">
          <p className="font-semibold">{t.allergiesLabel}</p>
          <Button variant="secondary" icon={Plus} onClick={() => open("allergy")}>{t.addShort}</Button>
        </div>
        {allergies.length ? <ul className="flex flex-wrap gap-2">{allergies.map((a) => removable(a.substance, async () => { await api(`/me/allergies/${a.id}`, { method: "DELETE" }); load(); }, true))}</ul>
          : <p className="text-muted">{t.mpNotAdded}</p>}
      </div>
      <div className="border-t border-border pt-3">
        <div className="mb-2 flex items-center justify-between gap-3">
          <p className="font-semibold">{t.mpIllnesses}</p>
          <Button variant="secondary" icon={Plus} onClick={() => open("condition")}>{t.addShort}</Button>
        </div>
        {conds.length ? <ul className="flex flex-wrap gap-2">{conds.map((c) => removable(c.display, async () => { await api(`/me/conditions/${c.id}`, { method: "DELETE" }); load(); }, false))}</ul>
          : <p className="text-muted">{t.mpNotAdded}</p>}
      </div>
      <div className="flex items-center justify-between gap-3 border-t border-border pt-3">
        <div className="min-w-0"><p className="font-semibold">{t.mpCallInEmergency}</p>
          <p className="break-words text-muted">{p.emergency_contact || t.mpNotAdded}</p></div>
        <Button variant="secondary" icon={Phone} onClick={() => open("contact")}>{t.mpChange}</Button>
      </div>
      <Link href="/me/card" className="btn btn-outline w-full"><IdCard aria-hidden className="h-5 w-5" />{t.mpShareCard}</Link>
    </Card>
  );

  const aboutList = (
    <section aria-labelledby="mp-about" className="space-y-2">
      <h2 id="mp-about" className="text-[1.25rem]">{t.mpAboutMe}</h2>
      <ul className={listCls}>
        {about.filter((s) => s.show !== false).map((s) => (
          <li key={s.key}>
            <button onClick={() => open(s.key)} className={rowCls}>
              <Katori icon={s.icon} />
              <span className="min-w-0 flex-1">
                <span className="block font-semibold">{s.title}</span>
                <span className="block truncate text-[0.9375rem] text-muted">{s.summary || t.mpNotAdded}</span>
              </span>
              <ChevronRight aria-hidden className="h-5 w-5 text-muted rtl:rotate-180" />
            </button>
          </li>
        ))}
      </ul>
    </section>
  );

  const more = (
    <ul className={listCls}>
      <li><Link href="/me/family" className={rowCls}><Katori icon={Users} />
        <span className="min-w-0 flex-1 font-semibold">{t.family}</span><ChevronRight aria-hidden className="h-5 w-5 text-muted rtl:rotate-180" /></Link></li>
      <li><Link href="/me/settings" className={rowCls}><Katori icon={Settings} />
        <span className="min-w-0 flex-1 font-semibold">{t.settingsTitle}</span><ChevronRight aria-hidden className="h-5 w-5 text-muted rtl:rotate-180" /></Link></li>
    </ul>
  );

  return (
    <div className="stage-page mx-auto max-w-3xl space-y-4 desk:max-w-[1200px]">
      <FamilyTiers />
      <header className="flex flex-wrap items-center gap-4">
        <span aria-hidden className="grid h-16 w-16 shrink-0 place-items-center rounded-full bg-brand-soft display text-[1.5rem] font-bold text-text">
          {initials || <Users className="h-7 w-7" />}</span>
        <div className="min-w-0 flex-1">
          <h1 className="truncate">{name}</h1>
          <p className="text-muted">{facts || t.mpNotAdded}</p>
        </div>
        <div className="flex gap-2">
          <Button variant="secondary" icon={Pencil} onClick={() => open("basics")}>{t.edit}</Button>
          {desktop && <Link href="/me/settings" className="btn btn-outline"><Settings aria-hidden className="h-5 w-5" />{t.settingsTitle}</Link>}
        </div>
      </header>
      {!who && <AccountCard />}
      {msg && <Banner tone={msg === t.saved ? "success" : "warning"}>{msg}</Banner>}

      <div className="space-y-4 desk:grid desk:grid-cols-2 desk:items-start desk:gap-6 desk:space-y-0">
        {emergency}
        <div className="space-y-4">{aboutList}{more}</div>
      </div>

      <Sheet open={!!edit} onClose={() => setEdit(null)}
        title={edit === "basics" ? t.basics : edit === "blood" ? t.bloodGroup : edit === "contact" ? t.mpCallInEmergency
          : edit === "allergy" ? t.meAddAllergy : edit === "condition" ? t.meAddCondition : about.find((s) => s.key === edit)?.title ?? ""}>
        <div className="space-y-4">
          {edit === "basics" && (<>
            <Field label={t.rxName}><input type="text" className="input" value={draft.name ?? ""} onChange={(e) => set("name", e.target.value)} placeholder={t.mePatientFullName} autoComplete="name" /></Field>
            <Field label={t.meAgeYears}><input type="text" inputMode="numeric" className="input font-mono" value={draft.age ?? ""} onChange={(e) => set("age", e.target.value.replace(/\D/g, ""))} placeholder="e.g. 38" /></Field>
            <Field label={t.dobLabel}><input type="date" className="input" value={draft.dob ?? ""} onChange={(e) => set("dob", e.target.value)} autoComplete="bday" /></Field>
            <Field label={t.sexLabel}><Seg label={t.sexLabel} value={draft.sex} onChange={(v) => set("sex", v)} options={[["female", t.female], ["male", t.male], ["intersex", t.meIntersex]]} /></Field>
            <Field label={t.meState}><select className="input" value={draft.state_code ?? ""} onChange={(e) => set("state_code", e.target.value || null)}>
              <option value="">—</option>{STATES.map(([c, n]) => <option key={c} value={c}>{n}</option>)}</select></Field>
            <Field label={t.healthcareAccessLabel}><input className="input" value={draft.healthcare_access ?? ""} onChange={(e) => set("healthcare_access", e.target.value)} placeholder={t.meEGPhc5} /></Field>
          </>)}
          {(edit === "body" || edit === "blood") && (
            <Field label={t.bloodGroup}><Seg label={t.bloodGroup} value={draft.blood_group} onChange={(v) => set("blood_group", v)}
              options={["A+", "A-", "B+", "B-", "AB+", "AB-", "O+", "O-"].map((b) => [b, b])} /></Field>
          )}
          {edit === "body" && (<>
            <Field label={t.meHeightCm}><input className="input font-mono" inputMode="numeric" value={draft.height_cm ?? ""} onChange={(e) => set("height_cm", e.target.value.replace(/\D/g, ""))} /></Field>
            <Field label={t.meWeightKg}><input className="input font-mono" inputMode="decimal" value={draft._weight ?? ""} onChange={(e) => set("_weight", e.target.value.replace(/[^\d.]/g, ""))} /></Field>
            <p className="text-[0.875rem] text-muted">{t.meBmiUsesAsianIndian}</p>
          </>)}
          {edit === "lifestyle" && (<>
            <Field label={t.meDiet}><Seg label={t.meDiet} value={draft.diet} onChange={(v) => set("diet", v)} options={[["veg", t.meVegetarian], ["non_veg", t.meNonVeg], ["eggetarian", t.meEggetarian], ["vegan", t.meVegan], ["jain", t.meJain]]} /></Field>
            <Field label={t.meSmoking}><Seg label={t.meSmoking} value={draft.smoking_status} onChange={(v) => set("smoking_status", v)} options={[["never", t.meNever], ["former", t.meUsedTo], ["current", t.yes]]} /></Field>
            <Field label={t.meChewTobaccoGutkaKhaini}><Seg label={t.meTobacco} value={draft.tobacco_chewing === true ? "y" : draft.tobacco_chewing === false ? "n" : null}
              onChange={(v) => set("tobacco_chewing", v === "y" ? true : v === "n" ? false : null)} options={[["n", t.no], ["y", t.yes]]} /></Field>
            <Field label={t.mePhysicalActivity}><Seg label={t.meActivity} value={draft.activity_level} onChange={(v) => set("activity_level", v)} options={[["sedentary", t.meMostlySitting], ["light", t.themeLight], ["moderate", t.meModerate], ["active", t.meActive]]} /></Field>
            <Field label={t.occupationLabel}><input className="input" value={draft.occupation ?? ""} onChange={(e) => set("occupation", e.target.value)} placeholder={t.meEGFarmingShopkeeper} /></Field>
            <Field label={t.sleepLabel}><input className="input" value={draft.sleep ?? ""} onChange={(e) => set("sleep", e.target.value)} placeholder={t.meEG6Hours} /></Field>
            <Field label={t.hydrationLabel}><input className="input" value={draft.hydration ?? ""} onChange={(e) => set("hydration", e.target.value)} placeholder={t.meEGDrinkingLess} /></Field>
          </>)}
          {edit === "women" && (
            <Field label={t.mePregnancy}><Seg label={t.mePregnancy} value={draft.pregnancy_status} onChange={(v) => set("pregnancy_status", v)}
              options={[["not_pregnant", t.meNotPregnant], ["pregnant", t.cardPregnant], ["possibly_pregnant", t.meMaybe]]} /></Field>
          )}
          {edit === "contact" && (
            <Field label={t.emergencyContact}><input className="input" value={draft.emergency_contact ?? ""} onChange={(e) => set("emergency_contact", e.target.value)}
              placeholder={t.meNameAndPhoneE} autoComplete="tel" /></Field>
          )}
          {edit === "allergy" && (<>
            <div className="flex flex-wrap gap-2">
              {COMMON_ALLERGIES.filter((x) => !allergies.some((a) => a.substance === x)).map((x) => <Chip key={x} icon={Plus} onClick={() => addAllergy(x)}>{tx(t, x)}</Chip>)}
            </div>
            <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); addAllergy(addA); }}>
              <label className="sr-only" htmlFor="addA">{t.allergiesLabel}</label>
              <input id="addA" className="input" value={addA} onChange={(e) => setAddA(e.target.value)} placeholder={t.meOtherAllergy} />
              <Button type="submit" variant="secondary" icon={Plus} aria-label={t.meAddAllergy} />
            </form>
          </>)}
          {edit === "condition" && (<>
            <div className="flex flex-wrap gap-2">
              {COMMON_CONDITIONS.filter((x) => !conds.some((c) => c.display === x)).map((x) => <Chip key={x} icon={Plus} onClick={() => addCond(x)}>{tx(t, x)}</Chip>)}
            </div>
            <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); addCond(addC); }}>
              <label className="sr-only" htmlFor="addC">{t.mpIllnesses}</label>
              <input id="addC" className="input" value={addC} onChange={(e) => setAddC(e.target.value)} placeholder={t.meOtherCondition} />
              <Button type="submit" variant="secondary" icon={Plus} aria-label={t.meAddCondition} />
            </form>
          </>)}
          {edit === "allergy" || edit === "condition"
            ? <Button size="lg" variant="secondary" className="w-full" onClick={() => setEdit(null)}>{t.close}</Button>
            : <Button size="lg" className="w-full" onClick={save}>{t.save}</Button>}
        </div>
      </Sheet>
    </div>
  );
}
