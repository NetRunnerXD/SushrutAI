"""SushrutAI on Telegram: a channel inside the API that calls the same code as the app's routes.

router.py   webhook, scheduler tick and the app's link routes
client.py   thin Bot API client
worker.py   drains the job table (updates, reminders) in the background
identity.py guest accounts, linking, /who, CurrentUser for a chat
handlers.py one function per kind of update
render.py   results -> Telegram HTML and buttons
reminders.py what the scheduler tick queues
texts.py    the bot's fixed strings
See docs/TELEGRAM_BOT.md for set-up.
"""
