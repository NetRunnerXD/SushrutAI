// A bad connection must never cost someone their session (lib/api.ts ensureSession).
import assert from "node:assert/strict";
import { test } from "node:test";

const store = () => { const m = new Map<string, string>(); return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v), removeItem: (k: string) => void m.delete(k) }; };
const SAVED = { access_token: "a", refresh_token: "r", is_guest: true };

async function open(answer: (path: string) => Response | Error) {
  const g = globalThis as any;
  g.sessionStorage = store(); g.localStorage = store();
  g.sessionStorage.setItem("sushrut.auth", JSON.stringify(SAVED));
  const calls: string[] = [];
  g.fetch = async (u: string) => { const p = String(u).split("/api/v1")[1]; calls.push(p); const r = answer(p); if (r instanceof Error) throw r; return r; };
  const api = await import(`./api.ts?${Math.random()}`);
  const t = await api.ensureSession().catch(() => null);
  return { t, calls, kept: g.sessionStorage.getItem("sushrut.auth") };
}
const say = (status: number, body: unknown = { detail: "x" }) => new Response(JSON.stringify(body), { status });

for (const [name, answer] of [
  ["no signal", () => new TypeError("Failed to fetch")], ["server error", () => say(502)], ["too many requests", () => say(429)],
  ["expired token, renewal rate limited", (p: string) => say(p.includes("refresh") ? 429 : 401)],
  ["expired token, renewal has no signal", (p: string) => (p.includes("refresh") ? new TypeError("Failed to fetch") : say(401))],
] as [string, (p: string) => Response | Error][]) {
  test(`session is kept: ${name}`, async () => {
    const r = await open(answer);
    assert.equal(JSON.parse(r.kept!).refresh_token, "r");
    assert.ok(!r.calls.includes("/auth/guest"), "no new guest");
  });
}
test("a session the server refuses is replaced", async () => {
  const r = await open((p) => (p === "/auth/guest" ? say(200, { access_token: "n", refresh_token: "n2", is_guest: true }) : p.includes("bootstrap") || p.includes("refresh") ? say(401) : say(200, {})));
  assert.ok(r.calls.includes("/auth/guest"));
  assert.equal(JSON.parse(r.kept!).access_token, "n");
});
