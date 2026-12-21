// One person's chat must never open in another person's profile (or for the next person after signing out).
import assert from "node:assert/strict";
import { test } from "node:test";

function store() {
  const s: any = {};
  for (const [k, f] of Object.entries({ getItem: (key: string) => (Object.hasOwn(s, key) ? s[key] : null), setItem: (key: string, v: string) => { s[key] = v; }, removeItem: (key: string) => { delete s[key]; } }))
    Object.defineProperty(s, k, { value: f, enumerable: false });
  return s;
}

test("switching profile and signing out forget the open chat and check-up, and keep the settings", async () => {
  const g = globalThis as any;
  const { switchProfile, signOut } = await import("./api.ts");
  for (const leave of [() => switchProfile({ id: "child", name: "A", relation: "child" }), () => switchProfile(null), () => signOut()]) {
    g.sessionStorage = store(); g.localStorage = store(); g.location = { href: "" };
    g.fetch = async () => new Response(null, { status: 204 });
    g.sessionStorage.setItem("sushrut.activeSessionId", "s1");
    g.sessionStorage.setItem("sushrut.turns.s1", "[1]");
    g.sessionStorage.setItem("sushrut.splash", "1");
    for (const k of ["guided.current", "consult.v1", "emergencyCard"]) g.localStorage.setItem(`sushrut.${k}`, "x");
    g.localStorage.setItem("sushrut.lang", "bn");
    await leave();
    assert.deepEqual(Object.keys(g.sessionStorage), ["sushrut.splash"]);
    assert.deepEqual(Object.keys(g.localStorage).filter((k) => k !== "sushrut.profile"), ["sushrut.lang"]);
  }
});
