# Android app — use your SushrutAI server

The second AI engine is the SushrutAI server running on your computer (`python main.py`). The phone must be on the
same Wi-Fi.

## Connect
1. Start the launcher. It prints the LAN addresses and, for the HTTPS phone proxy, a line like
   `Android app: confirm this certificate fingerprint when it asks → 5E:8B:34:…:CC:C5`.
2. In the app: **Settings → AI engine → SushrutAI server**, and enter `https://<your-computer-LAN-IP>:3443`.
   On the Android emulator, use `https://10.0.2.2:3443`.
3. Tap **Test connection**. The server uses its own self-signed certificate, so the app shows its fingerprint.
   **Compare it with the launcher's line**, then tap **Trust this server**. From then on the app talks only to a
   server presenting exactly that certificate. Changing the address forgets the trust and the login.
4. Make sure **Allow cloud AI** is on in Settings (it covers both engines).

`http://<ip>:8787` also works, but only for private (home-network) addresses, and the app warns that it is not
encrypted. Prefer https.

## What the server sees and keeps
- The app creates a **guest account** on your server and grants only the `core_service` consent. It does **not**
  grant `history_storage`, so the server stores no messages. The consultation record lives encrypted on the phone.
- Each message is sent with the last 12 messages and the same short context block as the Gemini route.
- The server's local AI writes the explanation. Safety checks, the doctor, tests, the next question and all cards
  still come from the app's on-device rules, so both engines behave the same.

## Server version
The app sends `client_interview: true` so the server skips its own question-first triage (`chat_flow`): the
phone already runs the clinical interview, and two sets of questions would confuse the patient. Servers
started before 2026-11-28 ignore the flag and answer with their own clarifying questions first. **Restart the
launcher once** to pick it up, together with the JSON fix for replies such as `doesn"t` that used to be cut off.

## When it can't answer
If the server is unreachable, the certificate isn't confirmed, or its local AI isn't running (for example
"Ollama not reachable"), the app answers with its on-device engine and shows the reason under the reply.
It never silently pretends that the AI answered.
