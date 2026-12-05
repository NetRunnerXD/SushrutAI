# Web frontend design (Orb Stage)

Status: current as of the `frontend-redesign` branch (web app in `apps/web`).
This is the design contract for the website. It is written from the running code, not from older plans.

The web UI no longer uses **Steel & Spice** (root [`DESIGN.md`](../../DESIGN.md)) or the Field Notebook look in [`docs/UI_DESIGN.md`](../../docs/UI_DESIGN.md). Those documents are kept as history. Android design is not described here.

Live tokens live in [`app/globals.css`](app/globals.css). Palette, theme, contrast, type size, motion, and orb style are applied as `data-*` attributes on `<html>` from `sushrut.prefs` (`lib/prefs.tsx`, booted before paint by `lib/prefs-boot.ts`).

Default prefs: `theme: "dark"`, `palette: "midnight"`, `orbStyle: "neural"`, `contrast: "normal"`, `motion: "auto"`, `text: "md"`, `chatUi: "v2"`, `ui: "auto"`.

---

## 1. Palettes and colour tokens

One token set, four palettes, selected with `html[data-palette]`. Each palette has a dark and a light ramp. Light is used when `data-theme="light"`, or when `data-theme` is unset and `prefers-color-scheme: light` matches. Dark is the default (`:root` and `data-theme="dark"`). The default palette is **Midnight Clinic** (`midnight`).

Palette ids (from the Android handoff notes in `globals.css`, `brand/v2/palettes.json`):

| `data-palette` | Name | Character |
|---|---|---|
| `midnight` | P2 Midnight Clinic | Navy, aqua, iris. Default, dark-first. |
| `original` | P1 Original Logo | Teal, leaf, gold/blue orbs. |
| `ocean` | P4 Ocean Mist | Cool grey-blue mist. |
| `wellness` | P6 Soft Wellness / Living Teal | Warm teal on cream (light) or deep teal (dark). |

Switching a palette adds `html.palette-ready` and crossfades colour custom properties (`@property` on `--bg`, `--surface`, `--text`, `--brand`, `--accent`, …) over 0.55s (colour) / 0.45s (text, border). The crossfade is disabled when `data-motion="reduce"` or `prefers-reduced-motion: reduce`.

Components should use the semantic variables only (`--bg`, `--surface`, `--surface-2`, `--border`, `--text`, `--muted`, `--brand`, `--brand-strong`, `--brand-ink`, `--brand-soft`, `--accent`, `--accent-soft`, `--accent-ink`, `--info`, `--ok`, `--warn`, `--danger`, `--emergency`, `--focus`, `--on-tone`, `--orb1/2/3`, `--iris`, `--rail*`, `--rim`, `--well`, `--e1/2/3`, `--series-1/2`). The same names are mapped into Tailwind via `@theme inline`.

Palette choice is changed in Me → Settings (`PalettePicker`).

### Midnight Clinic (default)

Dark (`:root`, `data-theme="dark"`):

| Token | Value | Token | Value |
|---|---|---|---|
| `--bg` | `#070D1F` | `--surface` | `#101A33` |
| `--surface-2` | `#0B1328` | `--border` / `--border-input` | `#1E2B4D` |
| `--text` | `#E8EEF8` | `--muted` | `#93A3C0` |
| `--brand` | `#4FD1D9` | `--brand-strong` | `#8BE6EB` |
| `--brand-ink` | `#04131A` | `--brand-soft` | `#0F3140` |
| `--accent` / `--iris` | `#A99CFF` | `--accent-soft` / `--iris-soft` | `#252048` |
| `--info` | `#7FA8FF` | `--ok` | `#6FD69A` |
| `--warn` | `#F5BE5C` | `--danger` / `--emergency` | `#FF8A80` |
| `--focus` | `#4FD1D9` | `--on-tone` | `#04131A` |
| `--orb1` | `#4FD1D9` | `--orb2` | `#3B6CF6` |
| `--orb3` | `#8E7CFF` | `--rail-on-ink` | `#4FD1D9` |
| `--series-1` | `#4FD1D9` | `--series-2` | `#A99CFF` |

Light (`data-theme="light"`, or OS light when theme is auto):

| Token | Value | Token | Value |
|---|---|---|---|
| `--bg` | `#EEF2F8` | `--surface` | `#FFFFFF` |
| `--surface-2` | `#E4EAF3` | `--border` / `--border-input` | `#D3DBE8` |
| `--text` | `#0E1A36` | `--muted` | `#4F5D78` |
| `--brand` / `--focus` | `#0F6E8C` | `--brand-strong` | `#1C8BAE` |
| `--brand-ink` / `--on-tone` | `#FFFFFF` | `--brand-soft` | `#D9EEF5` |
| `--accent` / `--iris` | `#5146C2` | `--accent-soft` | `#E6E3FA` |
| `--info` | `#2F5FB3` | `--ok` | `#2E7D4F` |
| `--warn` | `#955A00` | `--danger` / `--emergency` | `#B3261E` |
| `--orb1` | `#4FD1D9` | `--orb2` | `#3B6CF6` |
| `--orb3` | `#8E7CFF` | `--series-1` | `#2F6690` |
| `--series-2` | `#1A7470` | | |

### Original Logo

Dark: `--bg #0B1530`, `--surface #13213F`, `--text #EAF2F4`, `--muted #9FB1C8`, `--brand #5CB8BA`, `--brand-ink #0B1530`, `--accent` / `--iris #8BC34A`, `--orb1 #5CB8BA`, `--orb2 #8BC34A`, `--orb3 #4A7FC0`.

Light: `--bg #F7F9F8`, `--surface #FFFFFF`, `--text #1B2D5A`, `--brand #23767D`, `--brand-ink #FFFFFF`, `--accent` / `--iris #2F7A23`, same orb hues with `--orb3 #3C6E9E`.

### Ocean Mist

Dark: `--bg #0F161C`, `--surface #18222B`, `--text #E6EEF3`, `--brand #8CC3EE`, `--brand-ink #0C1D2B`, `--accent` / `--iris #7FCAD6`, `--orb1 #7FB4D6`, `--orb2 #A7C2D8`, `--orb3 #79C2C4`.

Light: `--bg #EEF3F6`, `--surface #FAFCFD`, `--text #1D2B38`, `--brand #2F6690`, `--accent` / `--iris #286C7A`, `--orb1 #9CC3DD`, `--orb2 #B9CFE0`, `--orb3 #8FC7C9`.

### Soft Wellness

Dark: `--bg #0E1726`, `--surface #16223A`, `--text #F3EEE6`, `--brand #6FD0C8`, `--brand-ink #00332F`, `--accent` / `--iris #F2B08A`, `--orb1 #F3B58C`, `--orb2 #6FC2BB`, `--orb3 #9CCB7E`.

Light: `--bg #FBF4EA`, `--surface #FFFCF7`, `--text #1B2D4F`, `--brand #1A7470`, `--accent` / `--iris #A4552A`, `--orb2 #7CCBC4`, `--orb3 #A9D88B`.

### High contrast, print, and display flags

- `data-contrast="high"` (Settings): two-value black/white. `--bg` / `--surface` white, `--text` / `--brand` / `--border` black, rims and elevation collapse to 2px black rings, wells become a 2px black inset ring.
- `@media print`: always light and ink-friendly (white surfaces, black text, `--brand #3D1257`, no rims or shadows). App chrome is hidden with `print:hidden`.
- `data-text="lg"` sets the root font size to 21px; `xl` to 24px. The default root is 17px.
- Family spice dots remain `--sp-0` … `--sp-5` (theme-specific).

---

## 2. Typography

`app/layout.tsx` loads faces with `next/font` (self-hosted, `display: "swap"`, CSP `font-src 'self' data:`):

- **Fraunces** — display (`--font-fraunces`). Variable axes `SOFT`, `WONK`, `opsz`. Used for `h1`, `h2`, and `.display`, with `font-weight: 560` and `font-variation-settings: "opsz" 72, "SOFT" 50, "WONK" 0`, letter-spacing `-0.02em`.
- **Nunito** — UI / body (`--font-nunito`, latin + latin-ext). `body` uses `--font-sans`.
- **Noto Sans** latin + Devanagari (`--font-noto`), plus script fallbacks (unicode-range) for Bengali, Tamil, Telugu, Gujarati, Kannada, Malayalam, Oriya, Gurmukhi, and Noto Nastaliq Urdu.

Mukta and a second Noto Sans Devanagari family are not loaded. `--font-mono` is Nunito + Noto (not a separate monospace file); `.font-mono` turns on tabular lining numerals.

Hierarchy in CSS:

- `h1`: 1.875rem / line-height 1.12, 2.25rem from 1024px, `text-wrap: balance`.
- `h2`: 1.3125rem / 1.25.
- Body: 1rem on a 17px root, line-height 1.6; 1.7 for Indic langs; Urdu body 2.1, Urdu headings 1.9, and the layout is RTL (`RTL_LANGS` in `lib/i18n.tsx`).

---

## 3. The orb

`lib/neural-orb.ts` is the O5 Neural seed renderer: a 54-point Fibonacci constellation, painted on a canvas with `requestAnimationFrame` and no React in the paint loop. Colours are read from `--brand`, `--orb1/2/3`, `--iris`, `--brand-strong`, and `--text`.

`components/orb/OrbStage.tsx` mounts **one** 280px host (`OrbLayer`, portaled to `document.body`) and never remounts the canvas. The host is moved with `translate3d` + `scale` onto the measured `[data-orb-slot]` of the current route. Slot priority: BackendGate (`gate`) → Home or Welcome hero (`hero`) → an Ask-page dock → the nav dock in the tab bar or desktop rail. If no usable slot is found, the host is left mounted at `opacity: 0` (not unmounted).

`lib/orb-bus.ts` is the bus (`sushrut:orb`) so the persistent orb can read mic/playback level and visual state without remounting. `publishOrb` / `onOrb` / `getOrbSnapshot` / `setOrbLevelSource` / `readOrbLevel` are the API. Voice code wires the level source; if none is set, `simOrbLevel` is used.

Visual states (`OrbVisualState`): `idle`, `listening`, `thinking`, `speaking`, `interrupted`, `error`, `waking`. Colour and motion shift per state. `data-motion="reduce"` or `prefers-reduced-motion: reduce` paints a frozen frame (no looping rAF).

`orbStyle: "classic"` sets `html[data-orb="classic"]`: the canvas is hidden and a CSS glowing sphere (`::before`) is shown instead.

Tapping the orb on Home (and the centre disc in the tab bar) dispatches `sushrut:orb-tap`, which the shell routes to `/ask`. On Ask, tapping the orb toggles capture.

---

## 4. Motion

UI motion is transform and opacity (plus colour interpolation for palette changes). Durations and easings in `:root`:

- `--t-micro: 120ms`, `--t-small: 200ms`, `--t-panel: 280ms`, `--t-page: 360ms`
- `--ease-out: cubic-bezier(0.16, 1, 0.3, 1)`, `--ease-in-out: cubic-bezier(0.65, 0, 0.35, 1)`, `--ease-in: cubic-bezier(0.4, 0, 1, 1)`
- Springs used in the orb host, incoming messages, and WordStream: `cubic-bezier(0.22, 1, 0.36, 1)` (also referenced as `--ease-spring`)
- The selected tab pill uses `cubic-bezier(0.34, 1.4, 0.64, 1)` for width/transform

In-app page changes use the View Transitions API (`.d-page` / `stage-body` have `view-transition-name`). `::view-transition-old(page)` exits in 200ms (`--ease-in`); `::view-transition-new(page)` enters in `--t-page` (`--ease-out`). The shell skips the transition when reduced motion is on.

Ask streaming uses per-word fade-in (`.words .w`): opacity and `translateY` only, 0.5s, stagger 28ms. Tool cards use a `born` keyframe (opacity + translateY + scale).

Reduced motion:

- `prefers-reduced-motion: reduce` collapses animation and transition durations to 0.01ms.
- `html[data-motion="reduce"]` (Settings) turns animations and transitions off (`none`).
- Palette crossfades, the orb host transition, tab-bar hide, WordStream, tool-card birth, and view transitions all have explicit reduce-motion overrides.

---

## 5. Backend wake-up (`BackendGate`)

`components/BackendGate.tsx` plus `lib/backend-ready.ts` cover the API cold start.

The probe is `GET ${apiRoot}/healthz` (`cache: "no-store"`). A CORS request is tried first (4s abort, `WAKE.tryMs`); if that looks like a CORS failure, a `no-cors` request is tried. Polling backs off from 1500ms to 3000ms (`pollMin` / `pollMax`, eased over the first six attempts). The overall timeout is 90s (`timeoutMs`, overridable with `?wakeTimeout=`). If the first success happens within 800ms (`skipMs`), the gate is skipped. After a healthy response, `ensureSession()` warms the session.

Status: `probing` | `ready` | `timeout` | `offline`. Copy stages: `wake` (< 8s or < 3 tries) → `knowledge` → `almost` (≥ 25s or ≥ 9 tries) → `longer` (timeout) or `offline`. A ring eases toward 90% over 45s (`ringMs`) and only completes on a real ready state. Retry focuses the retry button. Query flags `?gate=timeout` and `?gate=offline` force those views for QA. `navigator.onLine` is honoured (2s retry while offline).

The gate does not replace the logo splash (`LogoSplash` / `#sushrut-splash` in `layout.tsx`).

---

## 6. Information architecture

Shared in `lib/nav.ts`. Four tab roots, plus Ask on the centre orb (Ask is **not** a tab):

| Place | Route | Role |
|---|---|---|
| **Today** | `/` | Greeting, hero orb, glance cards, Quick actions, Docked Ribbon chips + composer |
| **Health** | `/health` | Records, reports, timeline (old `/records` land here) |
| **Ask** | `/ask` | Voice and text assistant. Symptom check is `/ask/check`. Centre orb / `sushrut:orb-tap` |
| **Meds** | `/medicines` | Catalogue, doses, upload (`/medicines/rx`), detail (`/medicines/[id]`) |
| **Me** | `/me` | Profile, family, settings entry. Settings is `/me/settings` |

Mobile: a frosted floating tab bar (`.tab-bar`, `--nav-h: 88px`) with Today, Health, the orb disc, Meds, Me. The selected slot expands to show its label (a sliding `.tab-pill`). The bar is `position: absolute` at the bottom of `.stage-main`, hidden at 1024px and up, hidden while the on-screen keyboard is open (`html[data-kb]`), and given `.is-away` when the user is not on a tab root **or** has scrolled down in the stage (`.is-away` translates the bar off-screen; under reduced motion it only fades). Content on tab roots reserves space with padding that includes `--nav-h` and `env(safe-area-inset-bottom)`.

Desktop (`data-ui="desktop"`): a left icon rail (`.orb-rail`, `--rail-w: 88px`) including a docked orb; the tab bar is not shown. SOS stays in the header on small screens (`.sos-compact`) and in the rail on desktop (`.rail-sos`).

**Pushed screens** (no tab highlighted, bar hidden): `/ask` and `/ask/*`, `/history` and `/history/[id]`, `/emergency`, `/welcome`, `/me/settings` (and `/me?panel=settings`, which client-replaces to `/me/settings`), `/me/card`, `/me/care`, `/me/family`, `/me/visit`, `/medicines/rx`, `/medicines/[id]`, and anything else `tabIdOf` does not recognise. `/medicines` itself is a tab; medicine detail is not.

Unvisited tab roots stay mounted (`TabKeep` in `Shell.tsx`) so Today / Health / Meds / Me restore scroll and form state.

### Redirects (`next.config.ts`, temporary)

| From | To |
|---|---|
| `/triage` | `/ask/check` |
| `/prescriptions` | `/medicines/rx` |
| `/reports`, `/records` | `/health` |
| `/context` | `/health?view=context` |
| `/profile` | `/me` |
| `/chats` | `/history` |
| `/sos` | `/emergency` |

### First visit

If no language has been chosen, or the session has no `core_service` consent, the shell replaces the route with `/welcome`. Backend work waits until `useBackendReady()` reports ready.

---

## 7. Today — Docked Ribbon

Today (`app/page.tsx`, classes in `globals.css`) is a flex column `.today-page`:

- `.today-stage` scrolls the greeting, hero orb, Today glance (real dose / care data), and five Quick actions (Health, Meds, Care, Scan, History; Scan uses the short label `quickScanShort`).
- `.today-dock` is overlaid at the bottom of `.today-page`. It holds a slim suggestion chip row and the `.home-composer` pill (camera, rotating hint, mic). The stage’s `padding-bottom` is `--today-dock-h` (chips + composer + tab-bar spacer) so glance tiles and action labels never sit under the dock.
- The dock’s own padding includes `calc(1.15rem + var(--nav-h) + env(safe-area-inset-bottom))` so the composer sits above the tab bar. Under the keyboard (`data-kb`) that spacer shrinks.
- From 1024px, `.today-stage` becomes a two-column grid (greeting + orb | Today + actions) and the dock padding drops the tab-bar spacer.

Horizontal overflow is clipped at the stage, not at the padded column, so composer shadows can paint into the gutter. Chip rows and the stage hide their scrollbars.

### Slim chips (Today and Ask)

`.suggest-row` / `.suggest-scroller` is a single-line, horizontally scrolling row with the scrollbar hidden and a right-edge CSS `mask-image` fade (`calc(100% - 2rem)`). Today uses `SYMPTOM_CHIPS`. Ask uses `components/Suggestions.tsx` (`GET /chat/suggestions`, falling back to the same symptoms when the thread is empty). Chips can be long-pressed / right-clicked to edit.

The Home composer sends the pending prompt through `sushrut.pendingAsk` and navigates to `/ask`.

---

## 8. Ask

The bulky “Suggested for you” card is gone. On an empty thread, the slim chip row sits above `form.composer.ask-compose`. The composer is in normal flow (not `position: fixed`). The tab bar is hidden on this route, and the composer has extra bottom padding on viewports below 1024px so its radius and shadow are not flush-clipped.

Below 480px the textarea placeholder is `askPlaceholderShort` (“Ask about a symptom or medicine”); wider screens keep `askPlaceholder` (“Describe your symptoms or ask about a medicine…”). The empty field is forced to one line with `nowrap` and ellipsis.

Model, live-voice, and style controls sit in a “More” sheet on small screens (`md:hidden`); from 1024px they can show as `.ask-tools`.

Auto-scroll only runs when the thread is already near the bottom; otherwise a “Latest” pill appears. Streaming answers use `WordStream`. Tool cards are born from the orb and can collapse (`ToolBorn`); follow-ups use `NextDock`.

The Ask column uses `min-width: 0`, `box-sizing: border-box`, and overflow clipping at the stage so chips fade-scroll and the composer’s right edge stays on-screen.

---

## 9. Responsive breakpoints

These are the widths the layout actually branches on (plus Tailwind `sm` / `md` / `lg` utilities):

| Width | What changes |
|---|---|
| 360–479px | Short Ask placeholder; Today compact orb and action tiles (also `max-width: 500px`) |
| 500px | Today: 128px orb, tighter gaps, 3.75rem action tiles |
| 640px | Various content padding; a forced-mobile layout can be framed from this width |
| 768px | Gutters become `md:px-6`; some Ask / welcome sizing |
| 1024px | Desktop mode when `pointer: fine` (or always from 1280px in `auto`). Tab bar hides, rail shows, Today two-column, Ask tools, larger `h1`, gutters `lg:px-8` |
| 1280px | `auto` desktop even without a fine pointer. Forced desktop on a narrower screen uses `width=1280` viewport squeeze (`data-ui-squeeze`) |

`lib/ui-mode.ts` writes `html[data-ui="desktop"|"mobile"]` before first paint (`prefs-boot.ts`). `prefs.ui` can force a mode; `Ctrl+Shift+D` toggles the forced value. Forced mobile on a wide screen can run in a centred frame (`Shell` / desktop mobile frame). The work column is `max-w-[1200px]` with `px-4` / `md:px-6` / `lg:px-8`.

---

## 10. Accessibility

- Skip link to `#main` (`t.skipToContent`).
- `:focus-visible` is a 3px `var(--focus)` ring with 2px offset (not removed on inputs that use a brand halo instead).
- Buttons and text fields use a 48px minimum target (`.btn`, `.input`, header home control).
- Large text (`data-text="lg"|"xl"`) scales the root; layouts must reflow.
- High contrast is a real two-value theme, not a filter.
- Reduced motion is honoured both from the OS and from Settings (`motion: "reduce"`).
- Language is `lang` on `<html>`; Urdu is RTL.
- Images used as marks are `alt=""` / `aria-hidden` when decorative; controls have accessible names (orb disc, SOS, language, composer).
- Offline state is announced in the header (`role="status"`).
- Permissions-Policy allows microphone, camera, and geolocation only on `self`.

---

## 11. Performance notes (as implemented)

- One orb canvas for the whole app; the paint loop is outside React; reduced motion freezes it.
- Fonts are self-hosted via `next/font` (no runtime font CDN).
- Palette colours interpolate on registered `@property` values instead of swapping classes mid-frame.
- The decorative aurora is `position: fixed` and does not resize the document. Scrolling lists and sticky chrome over them are told not to use `filter` / `backdrop-filter` (see the Phase 2 comment in `globals.css`).
- Chip rows, Today’s stage, and the Ask stage hide scrollbars and clip horizontal overflow at the viewport edge so a gutter scrollbar does not cover the composer.
- `will-change: transform, opacity` is used only on the orb host and a few short-lived motion elements.
