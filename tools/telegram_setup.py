"""One-time set-up of the SushrutAI Telegram bot, run by you after deploying (not by the server on every start).

    export TELEGRAM_BOT_TOKEN=...            # from BotFather
    export TELEGRAM_WEBHOOK_SECRET=...       # the same value as on the server
    python tools/telegram_setup.py --api https://sushrutai-api.onrender.com
    python tools/telegram_setup.py --info    # only show what Telegram reports

It does four things with the Bot API: checks the token (getMe), points Telegram at the server's webhook
(setWebhook with the secret), sets the command menu in English, Hindi and Bengali (setMyCommands), and prints
getWebhookInfo. It also prints the cron-job.org jobs to create for TELEGRAM_REMINDER_TIMES.
Uses only the Python standard library.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "services" / "api"))


def call(token: str, method: str, payload: dict | None = None) -> dict:
    req = urllib.request.Request(f"https://api.telegram.org/bot{token}/{method}",
                                 data=json.dumps(payload or {}).encode(), headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            body = json.loads(r.read().decode())
    except urllib.error.HTTPError as e:  # the URL holds the token: report only the method and status
        body = json.loads(e.read().decode() or "{}")
    if not body.get("ok"):
        raise SystemExit(f"{method} failed: {body.get('description', 'unknown error')}")
    return body["result"]


def cron_jobs(times: str) -> list[str]:
    out = []
    for t in [x.strip() for x in times.split(",") if x.strip()]:
        h, m = (int(x) for x in t.split(":"))
        early = (h * 60 + m - 3) % (24 * 60)
        out.append(f"{early // 60:02d}:{early % 60:02d} (wake) and {h:02d}:{m:02d} (send)")
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--api", help="the API's public address, e.g. https://sushrutai-api.onrender.com")
    ap.add_argument("--info", action="store_true", help="only print getMe and getWebhookInfo")
    a = ap.parse_args()
    token = os.environ.get("TELEGRAM_BOT_TOKEN", "")
    if not token:
        raise SystemExit("Set TELEGRAM_BOT_TOKEN first (from BotFather).")
    me = call(token, "getMe")
    print(f"Bot: @{me['username']} ({me['first_name']})  -> set TELEGRAM_BOT_USERNAME={me['username']} on the server")
    if not a.info:
        if not a.api:
            raise SystemExit("Give --api https://<your API address>")
        secret = os.environ.get("TELEGRAM_WEBHOOK_SECRET", "")
        if not secret:
            raise SystemExit("Set TELEGRAM_WEBHOOK_SECRET (the same value as on the server).")
        url = a.api.rstrip("/") + "/api/v1/channels/telegram/webhook"
        call(token, "setWebhook", {"url": url, "secret_token": secret, "max_connections": 10,
                                   "allowed_updates": ["message", "callback_query", "my_chat_member"]})
        print(f"Webhook set: {url}")
        from app.channels.telegram.texts import COMMANDS
        for lang, cmds in COMMANDS.items():
            payload = {"commands": [{"command": c, "description": d} for c, d in cmds]}
            if lang != "en":
                payload["language_code"] = lang
            call(token, "setMyCommands", payload)
        print("Command menu set (English default; Hindi and Bengali).")
    info = call(token, "getWebhookInfo")
    print("Webhook info:", json.dumps({k: info.get(k) for k in ("url", "pending_update_count", "last_error_date",
                                                                 "last_error_message", "max_connections")}, indent=2))
    times = os.environ.get("TELEGRAM_REMINDER_TIMES", "07:00,08:00,09:00,13:00,14:00,20:00,21:00,22:00")
    print("\ncron-job.org jobs (India time, POST <API>/api/v1/channels/telegram/tick, header X-Tick-Secret):")
    for line in cron_jobs(times):
        print("  " + line)


if __name__ == "__main__":
    main()
