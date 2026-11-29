# SushrutAI web app — deployment

Status: 2026-11-29. Chosen stack: **Vercel** (website) + **Render free** (API) + **Neon free** (Postgres), with every
AI call going to the **Gemini API** (no GPU on these hosts). Addresses are the free `*.vercel.app` / `*.onrender.com` ones.

```
Browser / Android ──https──▶ Vercel: apps/web (Next.js)   sushrutai.vercel.app
                └─https/wss──▶ Render: services/api (FastAPI) sushrutai-api.onrender.com ──▶ Gemini API (Google)
                                         └──TLS──▶ Neon Postgres (Singapore)
```

## What changed in the code for this

| Change | Where |
|---|---|
| `LLM_BACKEND=gemini`: every call meant for a local Ollama model goes to Gemini (careful models → `GEMINI_MODEL`, small fast ones → `GEMINI_FAST_MODEL`); Llama Guard and typing suggestions fall back to their rule-based paths; embeddings use `gemini-embedding-001` at 1024 dimensions | `app/llm/providers.py` (`GeminiAsLocal`) |
| Gemini resilience: a model that answers 503 / times out is skipped for 2 minutes; a schema Gemini rejects is remembered and sent as plain JSON with the schema in the prompt | `app/llm/providers.py` |
| No PyTorch on Render: the neural memory graph falls back to empty | `app/memory/neural.py` |
| Neon URLs (`postgresql://…?sslmode=require`) are converted for asyncpg | `app/db.py` (`async_db_url`) |
| Rate limits: sign-in 10/min, chat 20/min, uploads 10/min, everything else 120/min per address | `app/security/ratelimit.py`, `main.py` |
| HSTS from the API; HSTS + Content-Security-Policy from the website (only when `NEXT_PUBLIC_API_URL` is set) | `main.py`, `apps/web/next.config.ts` |
| The API refuses to start on Render without `MASTER_KEY_B64` (records would be unreadable after a restart) | `main.py` |
| Privacy notice `…-gemini`: the required consent says answers are written by Google's Gemini API; grievance contact from `GRIEVANCE_OFFICER_EMAIL` | `app/security/consent.py`, `routers/consent.py` |
| The website no longer says "Runs privately on this device" / "Processed on this device" on a Gemini-backed server | `app/welcome/page.tsx`, `components/Shell.tsx` (`server_ai` from `/me/settings`) |
| Android: a public https server is checked with normal certificates; pinning stays for home-network addresses | `ServerConnection.kt` |

Checked locally in production mode (`SUSHRUT_ENV=prod`, `LLM_BACKEND=gemini`): guest sign-in, consent, chat answered by
Gemini, CSP with no console errors, headers present. Tests: `tests/test_deploy.py`.

## Step by step (your accounts)

Do these in order; each needs only a browser.

### 1. Gemini API key
1. <https://aistudio.google.com/apikey> → **Create API key**.
2. **Strongly recommended:** turn on billing for that Google Cloud project. On the free tier Google may use what is sent
   to improve its products, which the privacy notice warns about, but for real patients' health questions a paid
   key (not used for training) is the safer position under DPDP.

### 2. Neon database
1. <https://neon.tech> → sign up → **New project**, region **AWS Asia Pacific (Singapore)**, Postgres 16+.
2. Copy the connection string (`postgresql://…neon.tech/neondb?sslmode=require`). Keep it private.

### 3. Render API
1. <https://render.com> → sign up with GitHub → **New → Blueprint** → choose this repository. Render reads
   `render.yaml` and proposes the `sushrutai-api` service (free, Singapore).
2. Fill the values it asks for:
   - `DATABASE_URL` = the Neon string
   - `GEMINI_API_KEY` = the key from step 1
   - `CORS_ORIGINS` = `https://<your-project>.vercel.app` (fill in after step 4 if you don't know it yet; then redeploy)
   - `GRIEVANCE_OFFICER_EMAIL` = the contact shown in the privacy notice
3. **Apply.** The first build takes ~5 minutes. Then open `https://<service>.onrender.com/healthz` → `{"ok":true,…}`.
4. **Copy `MASTER_KEY_B64`** (Render → service → Environment) into a password manager. It decrypts every stored
   record; if it is lost, the records are lost.

### 4. Vercel website
1. <https://vercel.com> → sign up with GitHub → **Add New → Project** → this repository.
2. **Root Directory:** `apps/web` (framework: Next.js, detected).
3. Environment variable: `NEXT_PUBLIC_API_URL` = `https://<service>.onrender.com/api/v1` (must end in `/api/v1`).
4. **Deploy.** Put the resulting `https://<project>.vercel.app` into Render's `CORS_ORIGINS` (step 3.2) if you hadn't.

### 5. Android app
Settings → AI engine → SushrutAI server → `https://<service>.onrender.com` → Test connection.

### 6. Smoke test (phone on mobile data)
Guest sign-in → consent → a text chat → Talk live → a prescription photo → medicine search → hospitals near me →
Me → Settings → delete my data.

## Limits of the free plan (know these before sharing the link)

- **Speed.** Measured 2026-11-29 on the free Gemini tier for one triage step: `gemini-3.8-flash` timed out (90 s, "high
  demand"), `gemini-3.5-flash` 19–41 s, `gemini-3.5-flash-lite` ~3 s. `render.yaml` uses `gemini-3.5-flash` for careful
  answers and `-lite` for fast ones. For snappier answers set `GEMINI_MODEL=gemini-3.5-flash-lite` in Render
  (lower quality); billing on the key usually removes the "high demand" errors.
- **Cold starts.** Render's free service sleeps after 15 minutes idle; the first request then takes ~1 minute. The
  Android app waits 15 s to connect, so open the website first or use a free uptime pinger on `/healthz`.
- **Uploaded photos vanish** on every restart/deploy (`STORAGE_DIR` is on Render's temporary disk). Chats and records in
  Neon are kept. Fix later with S3-compatible storage (e.g. Cloudflare R2 free tier).
- **Rate limits are per server process, in memory** — fine for one free instance, not for several.
- **Neon free:** 0.5 GB storage, the database pauses when idle (first query after a pause takes a second or two).

## Still open

| Item | Why |
|---|---|
| Backups of Neon (Neon keeps 24 h of history on free; add a scheduled `pg_dump`) | The incident runbook assumes a tested restore |
| Durable file storage for photos | See limits above |
| The 5 backend tests failing before the deployment work (encryption/FHIR chat flow, greeting, search, pivot guard, voice language) | Should pass before real patient data |
| Red-flag rules for the newer languages | Emergency detection is strongest in en/hi/bn |
| Error tracking and an uptime alert on `/healthz` | To notice outages without leaking health data in logs |

## Rollback

Vercel and Render keep every deployment: **Deployments → … → Rollback / Redeploy** on the previous one. Suspending the
Render service takes the API offline without touching the data in Neon.
