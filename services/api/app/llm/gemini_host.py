"""Where the API sends Gemini calls: Google directly, or a relay in a region Google serves (see
services/gemini-relay). Every Gemini request builds its address and headers here."""
from __future__ import annotations

import asyncio
import logging

from app.config import get_settings

log = logging.getLogger("sushrut.gemini_host")


def gemini_url(path: str) -> str:
    """`path` starts with a slash, e.g. "/v1beta/models/x:generateContent"."""
    return get_settings().gemini_base_url.rstrip("/") + path


def gemini_ws_url(path: str) -> str:
    base = get_settings().gemini_base_url.rstrip("/")
    return "wss://" + base.split("://", 1)[1] + path if base.startswith("https://") else         "ws://" + base.split("://", 1)[-1] + path


def relay_headers() -> dict[str, str]:
    secret = get_settings().gemini_relay_secret
    return {"X-Relay-Secret": secret} if secret else {}


def using_relay() -> bool:
    return "generativelanguage.googleapis.com" not in get_settings().gemini_base_url


async def keep_relay_awake(stop: asyncio.Event, every: float = 600) -> None:
    """A free Render service sleeps after 15 idle minutes and takes most of a minute to wake: ping the relay when
    the API starts and every 10 minutes while it is awake, so a Gemini call never waits on it."""
    if not using_relay():
        return
    import httpx
    s = get_settings()
    if s.gemini_api_key:
        # one check of the whole path at startup (API -> relay -> Google, secret and key), so the logs say at once
        # whether Gemini works from here; listing a model costs no generation quota
        try:
            async with httpx.AsyncClient(timeout=90) as c:
                r = await c.get(gemini_url("/v1beta/models"), params={"pageSize": 1},
                                headers={"x-goog-api-key": s.gemini_api_key, **relay_headers()})
            if r.status_code == 200:
                log.info("Gemini via relay: ok")
            else:
                log.warning("Gemini via relay: HTTP %s %s", r.status_code, r.text[:200].replace(s.gemini_api_key, "***"))
        except httpx.HTTPError as e:
            log.warning("Gemini via relay: %s", type(e).__name__)
    if s.gemini_relay_wake == "on_demand":
        return  # woken by wake_relay() just before a Gemini call instead
    while not stop.is_set():
        try:
            async with httpx.AsyncClient(timeout=90) as c:
                await c.get(gemini_url("/healthz"))
        except httpx.HTTPError as e:
            log.warning("Gemini relay not reachable: %s", type(e).__name__)
        try:
            await asyncio.wait_for(stop.wait(), timeout=every)
        except asyncio.TimeoutError:
            pass


_last_wake = [0.0]


async def wake_relay(min_gap_s: float = 300) -> None:
    """Start waking the relay before a Gemini call (GEMINI_RELAY_WAKE=on_demand): one quick ping, at most every
    `min_gap_s`, that does not wait for the answer. A sleeping relay takes about a minute; the call that follows
    waits for it anyway, but the wake starts as early as possible."""
    import time

    if not using_relay() or time.monotonic() - _last_wake[0] < min_gap_s:
        return
    _last_wake[0] = time.monotonic()

    async def _ping() -> None:
        import httpx
        try:
            async with httpx.AsyncClient(timeout=90) as c:
                await c.get(gemini_url("/healthz"))
        except httpx.HTTPError as e:
            log.warning("Gemini relay not reachable: %s", type(e).__name__)
    t = asyncio.create_task(_ping())
    _WAKES.add(t)
    t.add_done_callback(_WAKES.discard)


_WAKES: set[asyncio.Task] = set()
