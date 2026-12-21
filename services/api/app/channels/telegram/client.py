"""A thin Bot API client (about ten methods). Every call goes to TELEGRAM_API_BASE/bot<token>/<method>.

The token is part of every URL, so URLs are never logged (httpx logging is turned down in main.py) and file
download links are never stored."""
from __future__ import annotations

import logging

import httpx

from app.config import get_settings

log = logging.getLogger("sushrut.telegram")

MAX_TEXT = 4096
MAX_DOWNLOAD = 20 * 1024 * 1024  # Bot API getFile limit


class TelegramError(Exception):
    def __init__(self, method: str, status: int, description: str = "", retry_after: int | None = None):
        super().__init__(f"{method}: {status} {description}")
        self.method, self.status, self.description, self.retry_after = method, status, description, retry_after


class Bot:
    def __init__(self, token: str | None = None, base: str | None = None, timeout: float = 30):
        s = get_settings()
        self.token = token if token is not None else s.telegram_bot_token
        self.base = (base or s.telegram_api_base).rstrip("/")
        self.timeout = timeout

    def _url(self, method: str) -> str:
        return f"{self.base}/bot{self.token}/{method}"

    async def call(self, method: str, data: dict | None = None, files: dict | None = None) -> dict | list | bool:
        payload = {k: v for k, v in (data or {}).items() if v is not None}
        try:
            async with httpx.AsyncClient(timeout=self.timeout) as c:
                if files:
                    import json as _json
                    form = {k: (v if isinstance(v, str) else _json.dumps(v, ensure_ascii=False)) for k, v in payload.items()}
                    r = await c.post(self._url(method), data=form, files=files)
                else:
                    r = await c.post(self._url(method), json=payload)
        except httpx.HTTPError as e:  # the message never says the URL, which holds the token
            raise TelegramError(method, 0, type(e).__name__) from None
        try:
            body = r.json()
        except ValueError:
            body = {"ok": False, "description": r.text[:200]}
        if not body.get("ok"):
            params = body.get("parameters") or {}
            raise TelegramError(method, r.status_code, str(body.get("description", ""))[:200], params.get("retry_after"))
        return body.get("result")

    # --- sending
    async def send_message(self, chat_id: int | str, text: str, *, reply_markup: dict | None = None,
                           parse_mode: str | None = "HTML", disable_preview: bool = True) -> dict:
        return await self.call("sendMessage", {
            "chat_id": chat_id, "text": text[:MAX_TEXT], "parse_mode": parse_mode, "reply_markup": reply_markup,
            "link_preview_options": {"is_disabled": True} if disable_preview else None})

    async def edit_message_text(self, chat_id: int | str, message_id: int, text: str, *,
                                reply_markup: dict | None = None, parse_mode: str | None = "HTML") -> dict | bool:
        return await self.call("editMessageText", {"chat_id": chat_id, "message_id": message_id,
                                                   "text": text[:MAX_TEXT], "parse_mode": parse_mode,
                                                   "reply_markup": reply_markup})

    async def edit_reply_markup(self, chat_id: int | str, message_id: int, reply_markup: dict | None = None):
        return await self.call("editMessageReplyMarkup", {"chat_id": chat_id, "message_id": message_id,
                                                          "reply_markup": reply_markup or {"inline_keyboard": []}})

    async def answer_callback_query(self, callback_query_id: str, text: str | None = None) -> bool:
        return await self.call("answerCallbackQuery", {"callback_query_id": callback_query_id, "text": text})

    async def send_chat_action(self, chat_id: int | str, action: str = "typing") -> bool:
        return await self.call("sendChatAction", {"chat_id": chat_id, "action": action})

    async def send_document(self, chat_id: int | str, filename: str, data: bytes, caption: str | None = None,
                            mime: str = "application/pdf") -> dict:
        return await self.call("sendDocument", {"chat_id": chat_id, "caption": caption},
                               files={"document": (filename, data, mime)})

    async def leave_chat(self, chat_id: int | str) -> bool:
        return await self.call("leaveChat", {"chat_id": chat_id})

    # --- files: bytes into memory only
    async def download(self, file_id: str, max_bytes: int = MAX_DOWNLOAD) -> bytes:
        info = await self.call("getFile", {"file_id": file_id})
        if not isinstance(info, dict) or not info.get("file_path"):
            raise TelegramError("getFile", 400, "no file path")
        if (info.get("file_size") or 0) > max_bytes:
            raise TelegramError("getFile", 413, "file too large")
        url = f"{self.base}/file/bot{self.token}/{info['file_path']}"
        try:
            async with httpx.AsyncClient(timeout=60) as c:
                async with c.stream("GET", url) as r:
                    if r.status_code != 200:
                        raise TelegramError("download", r.status_code)
                    buf = bytearray()
                    async for chunk in r.aiter_bytes():
                        buf += chunk
                        if len(buf) > max_bytes:
                            raise TelegramError("download", 413, "file too large")
        except httpx.HTTPError as e:
            raise TelegramError("download", 0, type(e).__name__) from None
        return bytes(buf)

    # --- set-up (run by tools/telegram_setup.py, not on every start)
    async def set_webhook(self, url: str, secret: str, allowed_updates: list[str] | None = None) -> bool:
        return await self.call("setWebhook", {"url": url, "secret_token": secret, "max_connections": 10,
                                              "allowed_updates": allowed_updates or
                                              ["message", "callback_query", "my_chat_member"]})

    async def get_webhook_info(self) -> dict:
        return await self.call("getWebhookInfo")

    async def set_my_commands(self, commands: list[dict], language_code: str | None = None) -> bool:
        return await self.call("setMyCommands", {"commands": commands, "language_code": language_code})

    async def get_me(self) -> dict:
        return await self.call("getMe")


def bot() -> Bot:
    return Bot()
