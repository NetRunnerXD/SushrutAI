# Accounts: optional email sign-in and saved records

Everyone starts as a guest (`POST /auth/guest`). Signing in with email is optional.
Records live in the same tables either way; signing in only attaches an email to them
so they can be opened again on another device.

## Passwords and the email code

Every account has a password. The emailed 6-digit code is used only to prove the email:
when the account is created, and when a forgotten password is reset. There is no
sign-in by code alone, and the code is never returned by the API (a local server with
`SUSHRUT_ENV=dev` and no SMTP writes it to its own log instead).

1. `POST /auth/otp/request {"email": "...", "lang": "hi"}` emails a code. The answer is
   the same whether or not the email has an account. Limits: one code per 30 s and
   `OTP_PER_HOUR` (default 5) per email per hour. With no SMTP settings outside dev the
   answer is 503 and the apps say accounts are paused. The email is plain text in the
   chosen language with English underneath (`app/security/otp_mail.py`); the
   translations need a native speaker's check.
2. `POST /auth/otp/verify {"email", "code", "new_password", "guest_records": null}`:
   **create an account** (new email) or **reset the password** (existing email). A reset
   sets the new password, signs in, and ends every other device's session
   (`password_changed: true` in the answer). A reset also lifts a lock-out.
3. `POST /auth/login {"email", "password", "guest_records": null}`: **sign in**. A wrong
   email and a wrong password get the same 401 "Wrong email or password". After
   `LOGIN_MAX_FAILURES` (5) wrong tries an email is locked for `LOGIN_LOCK_S` (15 min),
   whether or not it has an account (`login_throttle` table), so the lock shows nothing
   about who is registered.

Passwords: 8 to 128 characters, hashed with scrypt from Python's standard library
(`app/security/passwords.py`: N=2^15, r=8, p=1, 16-byte salt). Hashes made with older
settings still check and are upgraded at the next sign-in.

Both calls take the guest's access token in `Authorization` when there is one:

| Caller | Email already has an account? | Result (`account`) |
|---|---|---|
| no token | no (sign-up) | new account, `created` |
| no token | yes | signs in, `signed_in` |
| guest | no (sign-up) | the guest becomes the account, `claimed` (nothing moves) |
| guest with no records | yes | guest data merged in, `merged` |
| guest with records | yes | **409** `{"code": "guest_records", "records": n}` until the app sends `guest_records: "merge"` or `"leave"`. Nothing is used up by the 409: the app sends the same request again with the choice. |

`merge` re-encrypts every guest row with the account's key, moves uploaded files,
keeps the account's own values where both have one (filling only empty fields),
and deletes the guest. `leave` signs in and leaves the guest as it was.

## Sessions

Each sign-in creates a row in `login_sessions`; both tokens carry its id (`sid`).

- `POST /auth/refresh` swaps the refresh token. Reusing an old one ends that session,
  except within `SESSION_GRACE_S` seconds, when the current pair is sent again.
- `POST /auth/logout` ends this device. `POST /auth/logout-all?keep_this_device=true`
  ends the others.
- `GET /auth/sessions`, `DELETE /auth/sessions/{id}` list and end single devices.
- `GET /auth/account` shows the email and sign-in dates.

Access tokens are not checked against the table, so a signed-out device keeps working
for up to 15 minutes until its access token runs out.

Refresh tokens issued before this change have no `sid`; they still work once and get a session.

## Guest clean-up

`GUEST_RETENTION_DAYS` (default 0, off). When set, a daily job erases guests with no
email or phone that have not been seen for that many days, with their family members.
Decide the number with the privacy notice before turning it on.

## Sign-in window

- **Website** (`apps/web/components/Account.tsx`): a "Sign in" button in the top bar, an account card on the
  Me page, and "Already have an account? Sign in" on the welcome screen all open one window with two tabs.
  Sign in: email and password, with "Forgot password?". Create account: email and password, then the emailed
  code. Forgot password: email and new password, then the emailed code. When the email already has an account
  and this browser has records, the window asks whether to add them. Signed-in users see their email on the Me page with Sign out and Sign out other devices. Signed-in
  tokens are kept in `localStorage`; guests still use `sessionStorage`.
- **Android** (`app/.../ui/settings/Account.kt`, `data/ai/.../ServerAccount.kt`): Settings → Account, with the
  same three forms in a dialog. It needs a SushrutAI server address in Settings. The phone's health records stay on the
  phone; signing in links the phone's server login to the email.
- Text is in English and Hindi; other languages show English until translated.

## Not done yet

- Android sync of records to the account.
- Changing the password while signed in (today: sign out, then Forgot password).
- Production setup: an email sender and its SMTP settings on Render (without them, sign-up and reset answer
  503 and the apps say accounts are paused), the `sushrut_app` database role without RLS bypass
  (`infra/sql/01_app_role.sql`), and database backups.
