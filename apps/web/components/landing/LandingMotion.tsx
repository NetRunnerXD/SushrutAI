"use client";

import { useEffect } from "react";
import { mountOrb, type OrbHandle, type OrbVisualState } from "@/lib/neural-orb";

/* Motion for the /landing page, ported from the approved A2 mock's script.
   - One rAF loop reads layout, then writes transforms/opacity (no interleaved reads and writes).
   - Everything (rAF, timers, observers, listeners, orbs, three.js) is torn down on unmount.
   - prefers-reduced-motion (or the app's "reduce motion" setting) leaves the static layout from landing.css. */

type Cleanup = () => void;

const clamp = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));
const lerp = (a: number, b: number, t: number) => a + (b - a) * t;

function prefersReduced() {
  return window.matchMedia("(prefers-reduced-motion: reduce)").matches ||
    document.documentElement.getAttribute("data-motion") === "reduce";
}

export function LandingMotion() {
  useEffect(() => {
    const root = document.getElementById("lp-root");
    if (!root) return;
    const cleanups: Cleanup[] = [];
    const reduce = prefersReduced();
    const fine = window.matchMedia("(pointer: fine)").matches;
    const $ = <T extends Element = HTMLElement>(sel: string) => root.querySelector<T>(sel);
    const $$ = <T extends Element = HTMLElement>(sel: string) => [...root.querySelectorAll<T>(sel)];
    const on = (t: EventTarget, type: string, fn: EventListenerOrEventListenerObject, opts?: AddEventListenerOptions) => {
      t.addEventListener(type, fn, opts);
      cleanups.push(() => t.removeEventListener(type, fn, opts));
    };

    /* ---------- line splitting that respects wrapping (headings marked data-lines) ---------- */
    const lineEls = $$<HTMLElement>("[data-lines]");
    const originals = new Map<HTMLElement, string>();
    function splitLines(el: HTMLElement) {
      const text = originals.get(el) ?? el.textContent ?? "";
      originals.set(el, text);
      const words = text.trim().split(/\s+/);
      el.textContent = "";
      const spans = words.map((w) => {
        const s = document.createElement("span");
        s.textContent = w; s.style.display = "inline-block";
        el.appendChild(s); el.appendChild(document.createTextNode(" "));
        return s;
      });
      const lines: string[][] = []; let top: number | null = null;
      spans.forEach((s) => {
        const t = s.offsetTop;
        if (top === null || Math.abs(t - top) > 4) { lines.push([]); top = t; }
        lines[lines.length - 1].push(s.textContent ?? "");
      });
      el.textContent = "";
      lines.forEach((ln, i) => {
        const o = document.createElement("span"); o.className = "ln"; o.style.setProperty("--li", String(i));
        const inner = document.createElement("span"); inner.textContent = ln.join(" ");
        o.appendChild(inner); el.appendChild(o);
      });
    }
    let disposed = false;
    const fontsReady: Promise<unknown> = document.fonts?.ready ?? Promise.resolve();

    const io = new IntersectionObserver((es) => es.forEach((e) => {
      if (e.isIntersecting) { e.target.classList.add("in"); io.unobserve(e.target); }
    }), { threshold: 0.2, rootMargin: "0px 0px -8% 0px" });
    cleanups.push(() => io.disconnect());

    fontsReady.then(() => {
      if (disposed) return;
      lineEls.forEach(splitLines);
      $$(".fade, [data-lines]").forEach((el) => io.observe(el));
    });
    let reflowT = 0;
    on(window, "resize", () => {
      window.clearTimeout(reflowT);
      reflowT = window.setTimeout(() => { if (!disposed) lineEls.forEach(splitLines); }, 160);
    });
    cleanups.push(() => window.clearTimeout(reflowT));

    /* ---------- light / dark ---------- */
    const html = document.documentElement;
    type Theme = "light" | "dark";
    const themeCbs: ((t: Theme) => void)[] = [];
    const resolveTheme = (): Theme => {
      let t: string | null = null;
      try { t = localStorage.getItem("sushrut.landing.theme"); } catch { /* ignore */ }
      if (t !== "light" && t !== "dark") {
        try {
          const p = JSON.parse(localStorage.getItem("sushrut.prefs") || "{}");
          if (p.theme === "light") t = "light"; else if (p.theme === "dark" || p.theme === "dim") t = "dark";
        } catch { /* ignore */ }
      }
      if (t !== "light" && t !== "dark") t = window.matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark";
      return t as Theme;
    };
    const toggleBtn = $<HTMLButtonElement>("[data-theme-toggle]");
    const applyTheme = (t: Theme) => {
      html.setAttribute("data-lp-theme", t);
      toggleBtn?.setAttribute("aria-label", t === "light" ? "Switch to dark theme" : "Switch to light theme");
      toggleBtn?.setAttribute("aria-pressed", String(t === "light"));
      themeCbs.forEach((cb) => cb(t));
    };
    applyTheme((html.getAttribute("data-lp-theme") as Theme) || resolveTheme());
    if (toggleBtn) on(toggleBtn, "click", () => {
      const next: Theme = html.getAttribute("data-lp-theme") === "light" ? "dark" : "light";
      try { localStorage.setItem("sushrut.landing.theme", next); } catch { /* ignore */ }
      applyTheme(next);
    });
    // follow the system setting while the visitor has not chosen a theme anywhere
    const scheme = window.matchMedia("(prefers-color-scheme: light)");
    on(scheme, "change", () => {
      let chosen = false;
      try { chosen = !!localStorage.getItem("sushrut.landing.theme"); } catch { /* ignore */ }
      try { const p = JSON.parse(localStorage.getItem("sushrut.prefs") || "{}"); if (p.theme && p.theme !== "auto") chosen = true; } catch { /* ignore */ }
      if (!chosen) applyTheme(resolveTheme());
    });
    cleanups.push(() => html.removeAttribute("data-lp-theme"));


    /* ---------- orbs (the app's neural-seed orb) ---------- */
    const orbs: OrbHandle[] = [];
    const orbCanvas = $<HTMLCanvasElement>("#orb");
    const howCanvas = $<HTMLCanvasElement>("#howOrb");
    const hero = orbCanvas ? mountOrb(orbCanvas, { state: "listening" }) : null;
    const howOrb = howCanvas ? mountOrb(howCanvas, { state: "listening" }) : null;
    if (hero) orbs.push(hero);
    if (howOrb) orbs.push(howOrb);
    $$<HTMLCanvasElement>("[data-orb-fixed]").forEach((c) => orbs.push(mountOrb(c, { state: "idle" })));
    cleanups.push(() => orbs.forEach((o) => o.destroy()));
    themeCbs.push(() => orbs.forEach((o) => o.refreshColors()));

    const btns = $$<HTMLButtonElement>(".state-pill button");
    let stopCycle = false;
    btns.forEach((b) => on(b, "click", () => {
      hero?.setState((b.dataset.state ?? "idle") as OrbVisualState);
      btns.forEach((x) => x.setAttribute("aria-pressed", String(x === b)));
      stopCycle = true;
    }));
    if (!reduce && hero) {
      const seq: OrbVisualState[] = ["listening", "thinking", "speaking", "idle"]; let k = 0;
      const id = window.setInterval(() => {
        if (stopCycle) return;
        k = (k + 1) % seq.length;
        hero.setState(seq[k]);
        btns.forEach((x) => x.setAttribute("aria-pressed", String(x.dataset.state === seq[k])));
      }, 3800);
      cleanups.push(() => window.clearInterval(id));
    }

    /* ---------- 3D particle sphere: three.js, lazy-loaded; 2D canvas if WebGL is unavailable ---------- */
    const sphereCleanup = mountSphere($<HTMLCanvasElement>("#sphere"), reduce, themeCbs, () => html.getAttribute("data-lp-theme") === "light");
    cleanups.push(sphereCleanup.stop);

    /* pointer depth on hero */
    const orb3d = $<HTMLElement>("#orb3d");
    const stage = $<HTMLElement>("#orbStage");
    if (!reduce && fine && orb3d && stage) {
      on(stage, "pointermove", ((e: PointerEvent) => {
        const r = stage.getBoundingClientRect();
        const x = (e.clientX - r.left) / r.width - 0.5, y = (e.clientY - r.top) / r.height - 0.5;
        orb3d.style.setProperty("--ty", (x * 16).toFixed(2) + "deg");
        orb3d.style.setProperty("--tx", (-y * 12).toFixed(2) + "deg");
        sphereCleanup.state.px = x; sphereCleanup.state.py = y;
      }) as EventListener);
      on(stage, "pointerleave", () => {
        orb3d.style.setProperty("--ty", "0deg"); orb3d.style.setProperty("--tx", "0deg");
        sphereCleanup.state.px = 0; sphereCleanup.state.py = 0;
      });
      /* layered card tilt */
      $$<HTMLElement>("[data-tilt-host]").forEach((host) => {
        const t = host.querySelector<HTMLElement>("[data-tilt]");
        if (!t) return;
        on(host, "pointermove", ((e: PointerEvent) => {
          const r = host.getBoundingClientRect();
          const x = (e.clientX - r.left) / r.width - 0.5, y = (e.clientY - r.top) / r.height - 0.5;
          t.style.setProperty("--ry", (x * 14).toFixed(2) + "deg");
          t.style.setProperty("--rx", (-y * 10).toFixed(2) + "deg");
        }) as EventListener);
        on(host, "pointerleave", () => { t.style.setProperty("--ry", "0deg"); t.style.setProperty("--rx", "0deg"); });
      });
      $$<HTMLElement>(".magnetic").forEach((btn) => {
        on(btn, "pointermove", ((e: PointerEvent) => {
          const r = btn.getBoundingClientRect();
          btn.style.transform = `translate(${(e.clientX - r.left - r.width / 2) * 0.16}px, ${(e.clientY - r.top - r.height / 2) * 0.26}px)`;
        }) as EventListener);
        on(btn, "pointerleave", () => { btn.style.transform = ""; });
      });
    }

    /* ---------- scroll engine ---------- */
    const progress = $<HTMLElement>(".progress");
    const stars = $<HTMLElement>(".stars");
    const heroCopy = $<HTMLElement>("[data-hero-copy]");
    const heroStage = $<HTMLElement>("[data-hero-stage]");
    const heroSec = $<HTMLElement>(".hero");
    const feat = $<HTMLElement>("#features"), htrack = $<HTMLElement>("#htrack");
    const panels = htrack ? ([...htrack.children] as HTMLElement[]) : [];
    const featNow = $<HTMLElement>("#featNow");
    const featBar = $<HTMLElement>(".feat-bar");
    const how = $<HTMLElement>("#how");
    const hsteps = $$<HTMLElement>(".hstep");
    const hcards = $$<HTMLElement>(".how-card");
    const howBack = $<HTMLElement>("#howOrbBack");
    const and = $<HTMLElement>("#android");
    const phones = $$<HTMLElement>(".phone");
    const aslides = $$<HTMLElement>(".aslide");
    const adots = $$<HTMLElement>(".and-dots i");
    const scrubs = $$<HTMLElement>("[data-scrub]").map((p) => ({ p, words: [...p.querySelectorAll<HTMLElement>(".wd")] }));
    const langTrack = $<HTMLElement>("#langTrack");

    let hMax = 0, langHalf = 0, pageMax = 0;
    function measure() {
      if (htrack) hMax = Math.max(0, htrack.scrollWidth - window.innerWidth);
      if (langTrack) langHalf = langTrack.scrollWidth / 2;
      pageMax = document.documentElement.scrollHeight - window.innerHeight;
    }
    measure();
    on(window, "resize", measure);
    fontsReady.then(() => { if (!disposed) measure(); });

    const pinP = (top: number, height: number, vh: number) => { const len = height - vh; return len > 0 ? clamp(-top / len, 0, 1) : 0; };

    let lastY = window.scrollY, smVel = 0, mx = 0, dir = -1, lastT = performance.now();
    let raf = 0;
    function frame(now: number) {
      const dt = Math.min(0.05, (now - lastT) / 1000) || 0.016; lastT = now;
      const y = window.scrollY, vh = window.innerHeight, vw = window.innerWidth;
      const vel = (y - lastY) / dt; lastY = y;
      smVel = lerp(smVel, clamp(vel, -4000, 4000), 0.08);

      /* ---- reads ---- */
      const heroH = heroSec ? heroSec.offsetHeight || vh : vh;
      const fr = feat?.getBoundingClientRect();
      const panelRects = !reduce ? panels.map((pn) => pn.getBoundingClientRect()) : [];
      const wr = how?.getBoundingClientRect();
      const ar = and?.getBoundingClientRect();
      const scrubRects = !reduce ? scrubs.map((s) => s.p.getBoundingClientRect()) : [];

      /* ---- writes ---- */
      progress?.style.setProperty("--pg", (pageMax > 0 ? clamp(y / pageMax, 0, 1) : 0).toFixed(4));
      if (stars) stars.style.transform = `translate3d(0, ${(-y * 0.06).toFixed(1)}px, 0)`;

      if (!reduce) {
        /* hero parallax exit */
        const hp = clamp(y / heroH, 0, 1);
        if (heroCopy) {
          heroCopy.style.transform = `translate3d(0, ${(-hp * 60).toFixed(1)}px, 0)`;
          heroCopy.style.opacity = (1 - hp * 0.9).toFixed(3);
        }
        if (heroStage) {
          heroStage.style.transform = `translate3d(0, ${(hp * 70).toFixed(1)}px, 0) scale(${(1 - hp * 0.12).toFixed(3)})`;
          heroStage.style.opacity = (1 - hp * 0.6).toFixed(3);
        }
        sphereCleanup.state.scroll = hp;

        /* languages marquee */
        if (langTrack) {
          if (Math.abs(smVel) > 40) dir = smVel > 0 ? -1 : 1; // scrolling down: moves left
          const speed = 42 + Math.min(260, Math.abs(smVel) * 0.09);
          mx += dir * speed * dt;
          if (langHalf) mx = ((mx % langHalf) + langHalf) % langHalf;
          const skew = clamp(smVel * 0.0016, -6, 6);
          langTrack.style.transform = `translate3d(${(-mx).toFixed(2)}px,0,0) skewX(${(-skew).toFixed(2)}deg)`;
        }

        /* statement word scrub */
        scrubs.forEach((s, j) => {
          const r = scrubRects[j];
          const t = clamp((vh * 0.82 - r.top) / (r.height + vh * 0.3), 0, 1);
          const n = Math.round(t * s.words.length * 1.05);
          s.words.forEach((w, i) => w.classList.toggle("on", i < n));
        });

        /* features horizontal */
        if (fr && htrack) {
          const fp = pinP(fr.top, fr.height, vh);
          htrack.style.transform = `translate3d(${(-(fp * hMax)).toFixed(2)}px,0,0)`;
          const mid = vw / 2;
          let best = 0, bd = 1e9;
          panels.forEach((pn, i) => {
            const r = panelRects[i];
            const d = (r.left + r.width / 2 - mid) / vw;
            const ad = Math.min(1, Math.abs(d));
            pn.style.transform = `perspective(1600px) rotateY(${(-d * 16).toFixed(2)}deg) translateZ(${(-ad * 120).toFixed(1)}px) scale(${(1 - ad * 0.06).toFixed(3)})`;
            pn.style.opacity = (1 - ad * 0.45).toFixed(3);
            if (Math.abs(d) < bd) { bd = Math.abs(d); best = i; }
          });
          if (featNow) { const txt = String(best + 1).padStart(2, "0"); if (featNow.textContent !== txt) featNow.textContent = txt; }
          featBar?.style.setProperty("--fp", fp.toFixed(4));
        }

        /* how it works */
        if (wr) {
          const wp = pinP(wr.top, wr.height, vh);
          const ws = wp < 0.3 ? 0 : wp < 0.64 ? 1 : 2;
          hsteps.forEach((s, i) => s.classList.toggle("on", i === ws));
          hcards.forEach((c, i) => c.classList.toggle("on", i === ws && wp > 0.06));
          howBack?.classList.toggle("dim", wp > 0.06);
          const st: OrbVisualState = (["listening", "thinking", "speaking"] as OrbVisualState[])[ws];
          if (howOrb && howOrb.getState() !== st) howOrb.setState(st);
        }

        /* android phones */
        if (ar) {
          const ap = pinP(ar.top, ar.height, vh);
          const f = ap * 4; // 0..4
          const active = Math.round(clamp(f, 0, 4));
          const mob = vw < 1024;
          phones.forEach((ph, i) => {
            const d = i - f;
            const ad = Math.abs(d);
            const x = d * (mob ? 62 : 58);            // % of phone width
            const z = -Math.min(ad, 2.2) * (mob ? 160 : 260);
            const ry = clamp(-d, -1.6, 1.6) * (mob ? 22 : 32);
            const rx = 4 + Math.sin(now / 2400 + i) * 1.2;
            const sc = 1 - Math.min(ad, 2) * 0.08;
            ph.style.transform = `translate(-50%,-50%) translate3d(${x.toFixed(2)}%, ${(Math.min(ad, 2) * 3).toFixed(2)}%, ${z.toFixed(1)}px) rotateY(${ry.toFixed(2)}deg) rotateX(${rx.toFixed(2)}deg) scale(${sc.toFixed(3)})`;
            ph.style.opacity = clamp(1.25 - ad * 0.62, 0, 1).toFixed(3);
            ph.style.zIndex = String(10 - Math.round(ad * 2));
            ph.style.visibility = ad > 2.1 ? "hidden" : "visible";
          });
          aslides.forEach((s, i) => s.classList.toggle("on", i === active));
          adots.forEach((s, i) => s.classList.toggle("on", i === active));
        }
      }
      if (!reduce) raf = requestAnimationFrame(frame);
    }
    raf = requestAnimationFrame(frame);
    cleanups.push(() => cancelAnimationFrame(raf));

    /* smooth anchor jumps that respect reduced motion; pinned offsets land mid-scene */
    $$<HTMLAnchorElement>('a[href^="#"]').forEach((a) => on(a, "click", (ev) => {
      const id = (a.getAttribute("href") ?? "").slice(1);
      const el = id === "main" ? null : document.getElementById(id);
      if (!el || !root.contains(el)) return;
      ev.preventDefault();
      let top = el.getBoundingClientRect().top + window.scrollY;
      if (!reduce && el.classList.contains("pin")) top += (el.offsetHeight - window.innerHeight) * (id === "features" ? 0 : 0.02);
      window.scrollTo({ top, behavior: reduce ? "auto" : "smooth" });
      history.replaceState(null, "", "#" + id);
    }));

    return () => {
      disposed = true;
      cleanups.forEach((c) => { try { c(); } catch { /* ignore */ } });
    };
  }, []);
  return null;
}

/* ---------- 3D particle sphere ---------- */
type SphereState = { rx: number; ry: number; px: number; py: number; scroll: number };

function mountSphere(cv: HTMLCanvasElement | null, reduce: boolean, themeCbs: ((t: "light" | "dark") => void)[], isLight: () => boolean): { state: SphereState; stop: Cleanup } {
  const state: SphereState = { rx: 0.35, ry: 0, px: 0, py: 0, scroll: 0 };
  if (!cv) return { state, stop: () => {} };
  let stopped = false;
  let raf = 0;
  let visible = true;
  let draw: (() => void) | null = null;
  let dispose: Cleanup = () => {};

  const N = window.innerWidth < 700 ? 900 : 1800;
  const pts = new Float32Array(N * 4);
  for (let i = 0; i < N; i++) {
    const y = 1 - 2 * (i + 0.5) / N, r = Math.sqrt(1 - y * y), th = i * 2.399963;
    pts[i * 4] = Math.cos(th) * r; pts[i * 4 + 1] = y; pts[i * 4 + 2] = Math.sin(th) * r; pts[i * 4 + 3] = Math.random();
  }

  const VS = `attribute vec4 aP;uniform float uRy,uRx,uDpr,uSize;varying float vZ;varying float vR;
    void main(){float cy=cos(uRy),sy=sin(uRy);float x=aP.x*cy+aP.z*sy;float z=-aP.x*sy+aP.z*cy;
    float cx=cos(uRx),sx=sin(uRx);float y=aP.y*cx-z*sx;z=aP.y*sx+z*cx;
    float persp=1.0/(1.0-z*0.28);gl_Position=vec4(x*0.86*persp,y*0.86*persp,0.0,1.0);
    vZ=(z+1.0)*0.5;vR=aP.w;gl_PointSize=uSize*uDpr*(0.45+1.1*vZ)*persp;}`;
  // uLight 0 = Midnight Clinic (teal / iris / white, additive); 1 = Original Logo light (teal #23767D, leaf #2F7A23,
  // blue #3C6E9E, normal blending, back particles fade further so the sphere keeps its depth on a light ground)
  const FS = `precision mediump float;varying float vZ;varying float vR;uniform float uLight;
    void main(){vec2 d=gl_PointCoord-0.5;float m=smoothstep(0.5,0.32,length(d));
    vec3 teal=vec3(0.31,0.82,0.85);vec3 iris=vec3(0.66,0.61,1.0);vec3 wh=vec3(0.91,0.93,0.97);
    vec3 c=vR>0.92?iris:(vR>0.7?wh:teal);float a=m*(0.12+0.8*vZ*vZ);
    if(uLight>0.5){vec3 lteal=vec3(0.137,0.463,0.490);vec3 leaf=vec3(0.184,0.478,0.137);vec3 blue=vec3(0.235,0.431,0.620);
      c=vR>0.92?leaf:(vR>0.7?blue:lteal);a=m*(0.22+0.78*vZ*vZ);}
    gl_FragColor=vec4(c,a);}`;

  const dprFor = () => Math.min(window.innerWidth < 700 ? 1.5 : 2, window.devicePixelRatio || 1);
  const angles = () => ({ ry: state.ry + state.px * 0.5, rx: state.rx + state.py * 0.4 + state.scroll * 0.6 });

  function fallback2d() {
    const g = cv!.getContext("2d");
    if (!g) return;
    draw = () => {
      const dpr = Math.min(2, window.devicePixelRatio || 1), S = Math.round((cv!.clientWidth || 300) * dpr);
      if (cv!.width !== S) { cv!.width = S; cv!.height = S; }
      g.clearRect(0, 0, S, S);
      const { ry, rx } = angles();
      for (let i = 0; i < N; i++) {
        const x0 = pts[i * 4], y0 = pts[i * 4 + 1], z0 = pts[i * 4 + 2];
        const x = x0 * Math.cos(ry) + z0 * Math.sin(ry); let z = -x0 * Math.sin(ry) + z0 * Math.cos(ry);
        const y = y0 * Math.cos(rx) - z * Math.sin(rx); z = y0 * Math.sin(rx) + z * Math.cos(rx);
        const d = (z + 1) / 2;
        g.fillStyle = isLight() ? `rgba(35,118,125,${0.22 + 0.78 * d * d})` : `rgba(79,209,217,${0.12 + 0.8 * d * d})`;
        g.beginPath(); g.arc(S / 2 + x * S * 0.43, S / 2 + y * S * 0.43, (0.6 + 1.4 * d) * dpr, 0, Math.PI * 2); g.fill();
      }
    };
  }

  // Lazy: three.js is only fetched on the client, after the page is interactive.
  const start = () => {
    import("@/lib/landing/three.module.js").then((THREE) => {
      if (stopped) return;
      try {
        const renderer = new THREE.WebGLRenderer({ canvas: cv, alpha: true, antialias: true, premultipliedAlpha: false });
        renderer.setClearColor(0x000000, 0);
        const scene = new THREE.Scene();
        const camera = new THREE.PerspectiveCamera(); // unused by the clip-space shader; keeps three's pipeline happy
        const geo = new THREE.BufferGeometry();
        geo.setAttribute("aP", new THREE.BufferAttribute(pts, 4));
        const mat = new THREE.ShaderMaterial({
          vertexShader: VS, fragmentShader: FS, transparent: true, depthTest: false, depthWrite: false,
          blending: THREE.AdditiveBlending,
          uniforms: { uRy: { value: 0 }, uRx: { value: 0 }, uDpr: { value: 1 }, uSize: { value: 2.2 }, uLight: { value: isLight() ? 1 : 0 } },
        });
        scene.add(new THREE.Points(geo, mat));
        const applyBlend = () => {
          const light = isLight();
          mat.uniforms.uLight.value = light ? 1 : 0;
          mat.blending = light ? THREE.NormalBlending : THREE.AdditiveBlending;
          mat.needsUpdate = true;
        };
        applyBlend();
        themeCbs.push(() => { applyBlend(); if (reduce) draw?.(); });
        draw = () => {
          const dpr = dprFor();
          const S = Math.round((cv.clientWidth || 300) * dpr);
          if (cv.width !== S || cv.height !== S) renderer.setSize(S, S, false);
          const { ry, rx } = angles();
          mat.uniforms.uRy.value = ry; mat.uniforms.uRx.value = rx; mat.uniforms.uDpr.value = dpr;
          renderer.render(scene, camera);
        };
        dispose = () => { geo.dispose(); mat.dispose(); renderer.dispose(); renderer.forceContextLoss?.(); };
        cv.dataset.engine = "three";
      } catch {
        fallback2d();
        cv.dataset.engine = "2d";
      }
      if (reduce) { draw?.(); cv.classList.add("ready"); }
    }).catch(() => {
      if (stopped) return;
      fallback2d();
      cv.dataset.engine = "2d";
      if (reduce) { draw?.(); cv.classList.add("ready"); }
    });
  };
  const idle = (window as unknown as { requestIdleCallback?: (cb: () => void, o?: { timeout: number }) => number }).requestIdleCallback;
  let idleId = 0, timeoutId = 0;
  if (idle) idleId = idle(start, { timeout: 1500 }); else timeoutId = window.setTimeout(start, 50);

  const io = new IntersectionObserver((es) => { visible = es[0].isIntersecting; });
  io.observe(cv);
  let last = performance.now();
  function loop(now: number) {
    if (stopped) return;
    const dt = Math.min(0.05, (now - last) / 1000); last = now;
    if (visible && draw) { if (!reduce) state.ry += dt * 0.12; draw(); cv!.classList.add("ready"); }
    if (!reduce) raf = requestAnimationFrame(loop);
  }
  raf = requestAnimationFrame(loop);

  return {
    state,
    stop: () => {
      stopped = true;
      cancelAnimationFrame(raf);
      io.disconnect();
      if (timeoutId) window.clearTimeout(timeoutId);
      const cancelIdle = (window as unknown as { cancelIdleCallback?: (id: number) => void }).cancelIdleCallback;
      if (idleId && cancelIdle) cancelIdle(idleId);
      dispose();
    },
  };
}
