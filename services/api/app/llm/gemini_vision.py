"""Structured reads of prescriptions, lab reports and X-rays with one Gemini model (GEMINI_VISION_MODEL,
default gemini-3.5-flash-lite), through the native generateContent API with a response schema.

Why not Gemini.chat (providers.py): that goes through the OpenAI-compatible endpoint and walks a list of other
Gemini models when one is busy. Here the model is fixed, the answer must match a schema (no regex salvage of
prose), and one shared HTTP connection is reused across calls. Busy/rate-limited answers are retried on the
same model with a short back-off, then raise ProviderUnavailable so the caller can use the local reader.

Rate limit: the key allows GEMINI_VISION_RPM requests a minute (15 on the free tier) across all three readers, so
calls are paced here before they are sent instead of being refused. A 429 waits the retryDelay Google returns
(when short); a spent daily quota is not retried.

Why not gemini-4-live: the Live models only answer in audio over a WebSocket (TEXT is refused). Reading JSON
back from the spoken transcript took 25 s for one X-ray and came back as invalid JSON (2026-12-06 probe).
"""
from __future__ import annotations

import asyncio
import base64
import io
import json
import logging
import re
import time
from collections import deque
from typing import Any

import httpx
from PIL import Image, ImageOps

from app.config import get_settings
from app.llm.gemini_host import gemini_url, relay_headers
from app.llm.providers import ProviderUnavailable, parse_json_loose

log = logging.getLogger("sushrut.gemini_vision")
URL = "/v1beta/models/{model}:generateContent"  # under the Gemini base (app/llm/gemini_host.py)
RETRY_STATUS = {429, 500, 502, 503, 504}

_client: httpx.AsyncClient | None = None
_sent: deque[float] = deque()  # monotonic send times within the last minute
_pace = asyncio.Lock()
MAX_RETRY_WAIT = 30.0  # longer suggested waits fail over to the local reader instead


async def _slot() -> None:
    """Waits until one more request fits in the per-minute limit, then records it."""
    rpm = max(1, get_settings().gemini_vision_rpm)
    async with _pace:
        while True:
            now = time.monotonic()
            while _sent and now - _sent[0] >= 60.0:
                _sent.popleft()
            if len(_sent) < rpm:
                _sent.append(now)
                return
            await asyncio.sleep(60.0 - (now - _sent[0]) + 0.05)


def _retry_after(r: httpx.Response) -> float | None:
    """Seconds Google asks us to wait after a 429, or None when the daily quota is spent (no point retrying)."""
    text = r.text
    if re.search(r"PerDay", text):
        return None
    m = re.search(r'"retryDelay":\s*"(\d+(?:\.\d+)?)s"', text)
    return float(m.group(1)) if m else 2.0


def _http() -> httpx.AsyncClient:
    global _client
    if _client is None or _client.is_closed:
        _client = httpx.AsyncClient(timeout=httpx.Timeout(60.0, connect=10.0),
                                    limits=httpx.Limits(max_keepalive_connections=8, max_connections=16))
    return _client


def model() -> str:
    s = get_settings()
    return s.gemini_vision_model or s.gemini_fast_model


def available() -> bool:
    return bool(get_settings().gemini_api_key)


def image_b64(img: Image.Image, max_side: int = 2048, quality: int = 90) -> str:
    """The page or film as Gemini should see it: upright, full colour, no contrast filter (the local models'
    CLAHE step blurs faint handwriting and changes film density), only downscaled when very large."""
    img = ImageOps.exif_transpose(img).convert("RGB")
    s = max_side / max(img.size)
    if s < 1:
        img = img.resize((round(img.width * s), round(img.height * s)), Image.LANCZOS)
    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=quality)
    return base64.b64encode(buf.getvalue()).decode()


async def read_json(prompt: str, b64: str, schema: dict, *, max_tokens: int = 4096, mime: str = "image/jpeg",
                    system: str | None = None, attempts: int = 3) -> tuple[Any, str, int]:
    """-> (parsed JSON, model id, milliseconds). Temperature 0 so the same page reads the same way twice."""
    s = get_settings()
    if not s.gemini_api_key:
        raise ProviderUnavailable("Gemini API key not set")
    m = model()
    body: dict[str, Any] = {
        "contents": [{"role": "user", "parts": [{"inlineData": {"mimeType": mime, "data": b64}}, {"text": prompt}]}],
        "generationConfig": {"temperature": 0, "maxOutputTokens": max_tokens,
                             "responseMimeType": "application/json", "responseSchema": schema},
    }
    if system:
        body["systemInstruction"] = {"parts": [{"text": system}]}
    t0 = time.perf_counter()
    last = ""
    for i in range(attempts):
        await _slot()
        wait = 1.0 * (2 ** i)
        try:
            r = await _http().post(gemini_url(URL.format(model=m)),
                                   headers={"x-goog-api-key": s.gemini_api_key, **relay_headers()}, json=body)
        except httpx.HTTPError as e:
            last = f"{type(e).__name__}: {e}"
        else:
            if r.status_code == 200:
                data = r.json()
                cand = (data.get("candidates") or [{}])[0]
                parts = (cand.get("content") or {}).get("parts") or []
                text = "".join(p.get("text", "") for p in parts if not p.get("thought"))
                if text.strip():
                    try:
                        return json.loads(text), m, int((time.perf_counter() - t0) * 1000)
                    except json.JSONDecodeError:
                        parsed = parse_json_loose(text)
                        if parsed is not None:
                            return parsed, m, int((time.perf_counter() - t0) * 1000)
                last = f"unreadable answer (finish={cand.get('finishReason')})"
            elif r.status_code == 429:
                last = f"429: {r.text[:160]}"
                after = _retry_after(r)
                if after is None or after > MAX_RETRY_WAIT:
                    break  # daily quota spent, or a long wait: the local reader answers instead
                wait = max(wait, after)
            elif r.status_code in RETRY_STATUS:
                last = f"{r.status_code}: {r.text[:160]}"
            else:
                raise ProviderUnavailable(f"Gemini {m} refused the request ({r.status_code}): {r.text[:200]}")
        if i < attempts - 1:
            await asyncio.sleep(wait)
    log.warning("Gemini %s gave no usable answer: %s", m, last)
    e = ProviderUnavailable(f"Gemini {m} unavailable: {last}")
    e.hint = "The reading service is busy. Try again in a minute."
    raise e
