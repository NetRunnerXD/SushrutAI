# Orb Stage (web)

Sushrut picked the Orb Stage direction for the web redesign. The **current** token, typography, orb, navigation, motion, Today (Docked Ribbon), Ask, wake-up gate, accessibility, and breakpoint contract is in [`../DESIGN.md`](../DESIGN.md).

This note is only a pointer so older links keep working. Do not treat the list below as complete.

- Tokens: `app/globals.css`, `html[data-palette]` — default `midnight` (Midnight Clinic). Also `original`, `ocean`, `wellness`. Each has light and dark ramps. `data-theme`, `data-contrast`, and `data-motion` still apply.
- Type: Fraunces (display) and Nunito (UI) in `app/layout.tsx`, plus Noto script fallbacks. Mukta is not loaded.
- Orb: `lib/neural-orb.ts` + one canvas in `OrbLayer` (`components/orb/OrbStage.tsx`), morphed with `translate3d`/`scale` onto `[data-orb-slot]`. Levels and states travel on `lib/orb-bus.ts`. States include `idle | listening | thinking | speaking | interrupted | error | waking`. `orbStyle: "classic"` paints a CSS sphere instead.
- Navigation: Today, Health, centre-orb Ask, Meds, Me. `/records` redirects to `/health`. Settings is `/me/settings`.
- Ask: slim fade-scroll chips, in-flow composer, short placeholder below 480px. Streaming words use opacity + translateY only (`WordStream`).
