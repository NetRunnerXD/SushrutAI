"use client";

/** Per-word blur-in for a streaming (or final) assistant reply. Words already revealed stay put. */
export function WordStream({ text, live = false }: { text: string; live?: boolean }) {
  const parts = text.split(/(\s+)/);
  let i = 0;
  return (
    <p className="words m-0 text-[1.05rem] font-medium leading-[1.6]">
      {parts.map((tok, k) => {
        if (/^\s+$/.test(tok) || tok === "") return <span key={k}>{tok}</span>;
        const idx = i++;
        return <span key={k} className={`w${live ? "" : " is-in"}`} style={{ ["--i" as string]: idx }}>{tok}</span>;
      })}
    </p>
  );
}
