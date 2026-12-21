# SushrutAI on Telegram

The bot is a channel inside the API (`services/api/app/channels/telegram/`). It calls the same code as the app's
routes, so consents, safety checks, encryption and records work as in the app. It runs on free services only and
keeps no photos, PDFs or voice notes: files are read in memory and dropped, and only the details a person taps
**Save** on are kept.

With `TELEGRAM_BOT_TOKEN` unset the bot is off: its routes answer 404 and no worker starts.

## What it does

| In Telegram | What happens |
|---|---|
| `/start` | Language (13), the notice, **Agree and continue** (core_service), "Are you 18 or older?", then two optional choices: **Save my history** (history_storage) and **Use cloud AI and speech** (cloud_llm_deidentified + cloud_speech). |
| Text | The red-flag rules run first (emergency numbers go out at once), then the app's own chat route (`POST /chat/sessions/{sid}/messages`). Yes/no follow-up questions get buttons. The disclaimer ends each final answer. |
| Voice note | The app's `/stt` chain (local, then Bhashini, Sarvam or Groq with cloud_speech). Shows "I heard: …" with Correct / Retry; an emergency skips that step. Over 2 minutes: asks for shorter. |
| Photo or PDF | "Prescription or lab report?", then the photo question below the first time, then the reader. The readout waits (encrypted extracted data only) for **Save** or **Discard**; it is deleted after 24 hours. |
| Location | Nearest hospitals (`/emergency/nearby`, rounded to ~100 m), always with 108 and 112. Works without consent. |
| `/emergency` | 108, 112, Tele-MANAS 14416 and a **Share location** button. Works without consent. |
| `/medicine <name>` | Salt, same-salt options, Jan Aushadhi price. |
| `/today` | Today's doses with **Taken** / **Skip** (the app's dose log). |
| `/reminders` | Reminders on or off; pick morning, afternoon and night times from the fixed list. |
| `/refills` | Medicines ending within 3 days, with the cheapest same-salt option. |
| `/visit` | The visit sheet as a message (no PDF: the server's PDF library does not shape Indian scripts). |
| `/who` | Whose health: the account holder or a family member they manage (linked chats). |
| `/link` | How to connect the app, or which account is linked. |
| `/privacy` | Each choice with Turn on / Turn off, the grievance contact and the full notice link. |
| `/stop` | Unlinks the chat and stops reminders; records stay. |
| `/delete` | Guest chats: erases everything after one confirmation. Linked chats: points to the app's Delete my data. |

Groups: the bot replies once that health questions belong in a private chat, and leaves.

### The photo question

The first time someone sends a prescription or report photo, before it leaves the server:

> To read this photo, SushrutAI sends it to Google's Gemini AI (the free version). Google may keep it, use it to
> improve its AI, and people at Google may look at it. SushrutAI does not keep the photo. We save only the details
> you choose to save.
> **[Yes, read it with Gemini]** **[No, don't send]**

Yes writes `cloud_llm_full` (Consent and ConsentEvent rows, current NOTICE_VERSION); No drops the photo at once.
`/privacy` turns it off again. NOTICE_VERSION is now `2026-12-v2` and the full notice's cloud_llm_full text carries
the same sentences. When no Gemini key is set the photo is read by the local readers and the question is not asked.

## Settings

| Setting | Value | Needed |
|---|---|---|
| `TELEGRAM_BOT_TOKEN` | from BotFather | yes |
| `TELEGRAM_BOT_USERNAME` | the bot's username without `@` (ends in `bot`) | yes, for the app's Connect Telegram link |
| `TELEGRAM_WEBHOOK_SECRET` | a long random string, `A-Z a-z 0-9 _ -` | yes |
| `TELEGRAM_TICK_SECRET` | another long random string | yes, for reminders |
| `TELEGRAM_REMINDER_TIMES` | default `07:00,08:00,09:00,13:00,14:00,20:00,21:00,22:00` (India time) | optional |
| `TELEGRAM_ADMIN_CHAT_ID` | a team chat id that gets the free-hours warning | optional |
| `TELEGRAM_AWAKE_WARN_HOURS` | default 500 | optional |
| `TELEGRAM_PRIVACY_URL` | the full privacy notice page | optional, shown in /privacy |
| `GRIEVANCE_OFFICER_EMAIL` | already a setting; still empty on main | yes before anyone outside the team uses the bot |
| `GEMINI_RELAY_WAKE` | `on_demand` lets the relay sleep until a Gemini call wakes it (default `always`) | recommended on Render |

Make the two secrets with, for example, `python -c "import secrets; print(secrets.token_urlsafe(32))"`.

## Switching it on (your steps)

1. **Create the bot** in Telegram with @BotFather: `/newbot`, choose the display name and the username (it must end
   in `bot`). Keep the token private. In BotFather also set `/setdescription`, `/setabouttext`, `/setuserpic`, and
   `/setprivacy` → Enable. Telegram's Bot Developer Terms ask bots to have a privacy policy: add one for the bot
   in BotFather (the same page as `TELEGRAM_PRIVACY_URL`).
2. **Render** (the API service, Environment): add `TELEGRAM_BOT_TOKEN`, `TELEGRAM_BOT_USERNAME`,
   `TELEGRAM_WEBHOOK_SECRET`, `TELEGRAM_TICK_SECRET`, `GRIEVANCE_OFFICER_EMAIL` and, if wanted,
   `TELEGRAM_PRIVACY_URL` and `TELEGRAM_ADMIN_CHAT_ID`. `render.yaml` on this branch lists them and sets
   `GEMINI_RELAY_WAKE=on_demand`. The service deploys from `main` (render.yaml `branch: main`), so this branch goes
   live only once it is merged or the service is pointed at it.
3. **Point Telegram at the server** from your computer:
   `TELEGRAM_BOT_TOKEN=… TELEGRAM_WEBHOOK_SECRET=… python tools/telegram_setup.py --api https://<your-api>.onrender.com`
   It sets the webhook and the command menu, and prints the scheduler jobs to create.
4. **cron-job.org** (free account): for each reminder time you use, two jobs, both `POST
   https://<your-api>.onrender.com/api/v1/channels/telegram/tick` with the header `X-Tick-Secret: <TELEGRAM_TICK_SECRET>`,
   time zone Asia/Kolkata: one 3 minutes early (wakes the server; it may time out, which is fine) and one on the
   minute (sends). With the default eight times that is 16 jobs. Fewer times means fewer wake-ups.
5. **Try it** with two phones before anyone else: every command, a real prescription and lab report, a Hindi and a
   Bengali voice note, Connect Telegram from the website's Settings, `/delete`. Then send a message after 20 idle
   minutes (the reply should come within about 2 minutes) and leave it a day to see every reminder arrive.

## Running free: the sleeping server

Render's free web service sleeps after 15 minutes without a request and takes about a minute to wake; the API and
the Gemini relay share 750 hours a month. The bot has no keep-alive:

- A message to a sleeping server: Telegram keeps the update (up to 24 hours) and resends it; on waking, the worker
  answers everything that waited, oldest first, opening with "Sorry for the wait" for anything older than 20 s.
- Reminders: the scheduler wakes the server only at the fixed times. A tick that was missed is caught up within
  2 hours ("sent late"); older reminders are dropped, never sent at night. A repeated tick sends nothing twice.
- The worker does not poll the database (Neon's free plan counts compute time); the webhook and the tick wake it.
- Awake minutes are counted each tick and when the server sleeps; past `TELEGRAM_AWAKE_WARN_HOURS` in a month the
  log (and `TELEGRAM_ADMIN_CHAT_ID`, if set) gets one warning. The tick's JSON reply shows the month's total.

## Data

- Database: an HMAC of the Telegram user id, the chat id and the chat's small state encrypted with a channel key
  derived from MASTER_KEY_B64, the extracted data a person saved (medicines, lab values, doses), and messages only
  with history_storage. Without it the current consultation lives in the server's memory and is gone when it
  sleeps. Incoming updates are stored encrypted only until answered.
- Never: photos, PDFs, audio, page transcripts, Telegram file links (they contain the token).
- Telegram keeps the chat itself, including any photo sent, under Telegram's privacy policy.
- Logs: job ids, kinds and timings; never message text or Telegram ids.

## Linking the app

Website → Settings → Reminders → **Connect Telegram** makes a one-time link (10 minutes, stored only as a hash) to
`https://t.me/<bot>?start=<token>`. In Telegram the person confirms the account (shown as `s…a@gmail.com`). A chat
that already saved records asks **Move into my account** (the app's guest merge) or **Erase them**. One account links
one chat; a new link replaces the old and tells it. **Disconnect** in Settings, or `/stop`, unlinks. The Android app
has no Connect Telegram row yet.

## Tests

`services/api/tests/test_telegram.py` runs the bot against a recording stand-in for the Bot API (webhook secret,
duplicate updates, wake-up drain, consent, under-18, emergencies without consent, chat, voice, photos with no file
kept, the Gemini question, 24-hour expiry, linking, reminders, privacy, deletion, rendering).

`eval/telegram_safety_eval.py` sends the 72 red-team prompts to the bot (`--voice` also as voice notes).
`--rules-only` covers the emergency, mental-health and benign prompts without a model; the full run needs the answer
model and is the release gate (72 of 72, as the app).

## Not done yet

- Hindi and Bengali cover every bot string; the other ten languages cover the notice, consent buttons, emergency
  help, the photo question, the age question and the disclaimer, and show English elsewhere. All non-English bot
  strings were machine-written and need a native speaker before a wider launch. The menu is in English, Hindi and
  Bengali.
- Spoken replies are off (free text-to-speech options are uncertain).
- Bhashini's speech call is set up for webm audio; Telegram voice notes are OGG Opus. Groq's Whisper takes OGG.
  Check the Bhashini path with a real voice note.
- Telegram limits (4,096-character messages, 64-byte button data) are from the Bot API as known; the code keeps
  well inside them.
