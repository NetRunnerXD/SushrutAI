# Orb Stage (web)

Sushrut picked the Orb Stage direction for the web redesign. This document records the token, typography, orb, and navigation contracts so later screens can stay consistent.

## Tokens

One system lives in `app/globals.css`, selected with `data-palette` on `<html>`:

| Palette id   | Character                          | Default |
|--------------|------------------------------------|---------|
| `midnight`   | Midnight Clinic (navy, aqua, iris) | yes (dark) |
| `original`   | P1 Original Logo (teal, leaf, gold)|         |
| `ocean`      | Ocean Mist                         |         |
| `wellness`   | Soft Wellness                      |         |

Each palette has light and dark ramps. `data-theme`, `data-contrast`, and `data-motion` still apply. Switching a palette adds `html.palette-ready` and crossfades colour custom properties. Palette choice is stored in `sushrut.prefs.palette` and can be changed in Me → Settings.

Existing semantic variables (`--bg`, `--surface`, `--brand`, `--accent`, `--orb1/2/3`, …) are the only ones components should use.

## Type

`app/layout.tsx` loads fonts with `next/font` (self-hosted, CSP-safe):

- **Fraunces** — display (`--font-fraunces`)
- **Nunito** — UI (`--font-nunito`)
- **Noto Sans** latin + Devanagari, plus the Indic script families that Indian languages in the app still need

Mukta and the extra Noto Sans Devanagari family were dropped.

## Orb

`lib/neural-orb.ts` is the O5 Neural seed renderer (Fibonacci constellation, `requestAnimationFrame`, no React in the paint loop). `components/orb/OrbStage.tsx` mounts **one** `<canvas>` in the shell (`OrbLayer`) and never remounts it. The canvas is transformed (`translate3d` + `scale`) to the measured `[data-orb-slot]` of the current route:

- Home — hero
- Ask — docked
- elsewhere — hidden (opacity 0, not unmounted)

Level comes from the real mic / playback via `lib/orb-bus.ts` (wired in `components/Voice.tsx`). States are `idle | listening | thinking | speaking | interrupted | error`, with spring colour shifts. `data-motion="reduce"` paints a frozen frame.

`VoiceWell` / the floating mic are no longer the ask/home voice affordance. Tapping the orb on Home goes to Ask; on Ask it toggles capture.

## Navigation

Five destinations: Home, Ask, Medicines, Records, Me.

- Desktop: icon rail (`.orb-rail`)
- Mobile: bottom bar (`.bottom-nav`) that never covers content (`--nav-h` padding)

`/context` redirects to `/records?view=context`. `/me/settings` redirects to `/me?panel=settings`. Settings (including palettes) is embedded in Me.

## Ask

- Streaming drafts use per-word blur-in (`WordStream`).
- Tool cards are born from the orb and collapse to chips (`ToolBorn`), with a “Tell me more” action and tilt-on-press.
- Follow-up questions surface in a `NextDock`.
- Auto-scroll only happens when the thread is already near the bottom; otherwise a “Latest” pill appears.
- On small screens, model / live / style controls live in a “More” sheet so the composer stays uncluttered.

## Payloads

`lib/safe.ts` unwraps mixed API shapes (`[]` vs `{ items }`, missing `progress`, `started_at` vs `updated_at`) so Suggestions, the day calendar, doses, and recent chats do not crash.
