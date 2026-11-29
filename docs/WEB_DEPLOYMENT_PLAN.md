# SushrutAI web app — deployment plan

Status: plan, 2026-11-29. Builds on `docs/PLAN.md` §14 (Stages A/B/C). Nothing here is deployed yet.

## What has to be hosted

| Part | Today | What it needs |
|---|---|---|
| Web app (`apps/web`) | Next.js 16 / React 19, `next build` + `next start` on port 3000 | Node 20+, one env var: `NEXT_PUBLIC_API_URL` (the public API address) |
| API (`services/api`) | FastAPI + uvicorn on 8787, Python 3.11–3.12 | `.env` (secrets, CORS, DB), writable `data/` (SQLite + encrypted files) or Postgres + storage |
| AI models | Ollama on this PC's RTX 3060 (MedGemma 4B, Qwen3-VL 4B, Llama Guard 1B, bge-m3, small fast models) | A GPU for usable speed; free APIs (Gemini, Groq, Sarvam) are optional fallbacks |
| Live voice | WebSocket `/api/v1/voice/live` (Gemini Live via the server) | The host and proxy must pass WebSockets |
| Android app | Talks to Gemini directly; uses the server for medicine prices, hospitals, server-mode chat | A public **https** server address (needs one app change, below) |

The deciding fact: the medical models run on this PC's GPU, and free cloud tiers have no GPU. So the first public
version keeps the AI on this PC and puts a secure public front door in front of it.

## Recommended path

### Phase 1 — public beta, free, AI stays on this PC (recommended first)

```
Browser / Android ──https──▶ Vercel (web app, free Hobby plan)
                         └─https/wss──▶ Cloudflare (free) ──Tunnel──▶ this PC: API :8787 ──▶ Ollama (GPU)
```

- **Web app on Vercel Hobby** (free; project root `apps/web`; set `NEXT_PUBLIC_API_URL=https://api.<your-domain>`).
  Alternative: serve it from this PC through the same tunnel (`web.<your-domain>` → :3000) — no Vercel account, but
  the site is down whenever the PC is.
- **API exposed with Cloudflare Tunnel** (free): no open ports on the router, automatic HTTPS, WebSockets supported.
  Needs a domain on Cloudflare DNS (≈ ₹800–1,000/year for a `.in`/`.com`); a throwaway `trycloudflare.com` address
  works for a quick demo but changes on every restart.
- **Data stays on this PC**, as today — the simplest position for DPDP and the DPIA (`docs/compliance/DPIA.md`).
- **Cost:** ₹0 except the domain. **Limits:** the PC must stay on and awake; home upload speed caps concurrent users;
  one GPU serves a handful of simultaneous conversations.

### Phase 2 — always on (when the PC can't stay on)

- **API + Postgres on Oracle Cloud Always Free** (Mumbai/Hyderabad region, ARM 4 cores / 24 GB — as in `docs/PLAN.md`),
  using `infra/docker-compose.yml` (Postgres + pgvector with row-level security, MinIO for files).
- **AI:** either the tunnel back to this PC's Ollama (data leaves the server only to your own PC), or the Gemini API for
  de-identified traffic only — which needs a consent and DPIA update before any patient text goes to Google.
- Web app stays on Vercel.

### Phase 3 — scale (paid)

Rented GPUs in an Indian region serving larger models (per `docs/PLAN.md` §14 Stage C). No code changes: models sit behind
the provider interface and storage is S3-compatible.

## Phase 1 — step by step

1. **Choose the addresses** — e.g. `sushrutai.<domain>` (web) and `api.sushrutai.<domain>` (API).
2. **Production settings** in `services/api/.env` (never committed):
   - `SUSHRUT_ENV=prod` — the API then refuses to start with a weak `JWT_SECRET`.
   - `JWT_SECRET=` 64 random characters.
   - `CORS_ORIGINS=https://sushrutai.<domain>` (only the real web origin).
   - Keep SQLite for the beta, or switch `DATABASE_URL` to Postgres (README "Postgres (optional)").
   - Leave paid/optional keys empty unless used.
3. **Run the API for production**, not the dev launcher: `uvicorn app.main:app --host 127.0.0.1 --port 8787
   --proxy-headers --forwarded-allow-ips 127.0.0.1` (no `--reload`), as a Windows service (e.g. NSSM) that starts at boot;
   Ollama set to start at boot; Windows power plan set to never sleep.
4. **Cloudflare Tunnel**: install `cloudflared` as a service; one ingress rule `api.sushrutai.<domain>` → `http://127.0.0.1:8787`.
   Bind the API to 127.0.0.1 so it is reachable only through the tunnel.
5. **Web app on Vercel**: import the GitHub repo, root directory `apps/web`, env `NEXT_PUBLIC_API_URL`, custom domain
   `sushrutai.<domain>`. Deploys from `main`.
6. **Android app**: set the server address to `https://api.sushrutai.<domain>` — after the app change below.
7. **Smoke test** from a phone on mobile data: sign-in as guest, a text chat, Talk Live, a prescription photo, medicine
   search, hospitals near me, delete-my-data.

## Must-fix before going public

| Item | Why | Where |
|---|---|---|
| **App: accept normal HTTPS certificates for public addresses** | The app only trusts a pinned LAN certificate; Cloudflare's certificate would be refused and rotates every few months. Keep pinning for private IPs only. | `apps/android/.../ServerConnection.kt` |
| **Rate limiting** on guest sign-up, chat, uploads and voice | Anyone could exhaust the GPU or quotas; there is none today. Cloudflare's free rate-limit rule as a first layer, plus per-user limits in the API. | API middleware + Cloudflare |
| **Security headers**: HSTS, a Content-Security-Policy | Not set today (only nosniff / referrer / permissions policy). | `apps/web/next.config.ts`, API |
| **Backups**: nightly encrypted copy of the database and `data/storage`, with a tested restore | None today; the incident runbook assumes one. | scheduled task / Postgres dumps |
| **Encryption-key management** | README lists "production key management" as not done; a lost key means lost records. | `services/api/app/security` |
| **Privacy notice, terms, medical disclaimer, grievance contact** reachable from the web | DPDP and the regulatory checklist (`docs/compliance/regulatory-checklist.md`). | web app |
| **Logs without health data**, error tracking, uptime alert on `/healthz` | To notice outages and not leak PHI in logs. | API logging; a free uptime monitor |
| **The 5 failing backend tests** (encryption/FHIR, greeting, search, pivot guard, voice language) | They were failing before the PR merge; at least the encryption/FHIR one should pass before real data. | `services/api/tests` |

## Open decisions (yours)

1. **Domain name** for the site and API.
2. **Web host:** Vercel (recommended; free, global, auto-deploys from `main`) or this PC through the tunnel.
3. **Phase 1 only, or plan Phase 2 now** (Oracle VM) for an always-on service.
4. **Gemini for server-side answers:** stay local-only (today's default), or allow Gemini for de-identified text with a
   consent and DPIA update.

## Rollback

Vercel keeps every deployment (one click to the previous one). On the PC, keep the previous release folder and `.env`;
stopping the `cloudflared` service takes the site offline immediately without touching data.
