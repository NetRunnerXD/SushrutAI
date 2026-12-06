"""A small forwarder for the Gemini API, run in a region Google serves.

Google's Gemini Developer API refuses calls from some regions ("User location is not supported for the API use"),
including the Render region the SushrutAI API runs in. The API keeps running there, next to its database, and sends
its Gemini calls (HTTPS and the Live API's WebSocket) through this service instead.

It forwards only to generativelanguage.googleapis.com, and only for callers that send the shared secret in the
X-Relay-Secret header. Nothing is stored or logged: requests carry health text and the API key (in the query).
"""
from __future__ import annotations

import asyncio
import hmac
import os

import httpx
import websockets
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse, Response, StreamingResponse
from starlette.routing import Route, WebSocketRoute
from starlette.websockets import WebSocket, WebSocketDisconnect

UPSTREAM = "generativelanguage.googleapis.com"
SECRET = os.environ.get("RELAY_SECRET", "")
# headers that describe this hop, not the request: never passed on
HOP = {"host", "content-length", "connection", "keep-alive", "transfer-encoding", "upgrade", "te", "trailer",
       "proxy-authorization", "x-relay-secret", "x-forwarded-for", "x-forwarded-proto", "x-forwarded-host",
       "x-real-ip", "forwarded", "cf-connecting-ip", "true-client-ip", "render-proxy-ttl", "rndr-id"}

_client = httpx.AsyncClient(timeout=httpx.Timeout(300, connect=20), http2=False)


def _allowed(secret: str | None) -> bool:
    return bool(SECRET) and secret is not None and hmac.compare_digest(secret.encode(), SECRET.encode())


async def healthz(_: Request) -> Response:
    return JSONResponse({"ok": True})


async def forward(request: Request) -> Response:
    if not _allowed(request.headers.get("x-relay-secret")):
        return JSONResponse({"error": "forbidden"}, status_code=403)
    path = request.url.path
    if not (path.startswith("/v1beta/") or path.startswith("/v1/") or path.startswith("/upload/")):
        return JSONResponse({"error": "not found"}, status_code=404)
    url = f"https://{UPSTREAM}{path}" + (f"?{request.url.query}" if request.url.query else "")
    headers = {k: v for k, v in request.headers.items() if k.lower() not in HOP}
    body = await request.body()
    try:
        up = await _client.send(_client.build_request(request.method, url, headers=headers, content=body), stream=True)
    except httpx.HTTPError as e:
        return JSONResponse({"error": f"upstream unreachable: {type(e).__name__}"}, status_code=502)
    # the body goes through as Google sent it (compressed or not), with its Content-Encoding
    out = {k: v for k, v in up.headers.items() if k.lower() not in HOP}

    async def body_iter():
        try:
            async for chunk in up.aiter_raw():
                yield chunk
        finally:
            await up.aclose()

    return StreamingResponse(body_iter(), status_code=up.status_code, headers=out)


async def forward_ws(browser: WebSocket) -> None:
    if not _allowed(browser.headers.get("x-relay-secret")):
        await browser.close(code=1008)
        return
    q = browser.url.query
    url = f"wss://{UPSTREAM}{browser.url.path}" + (f"?{q}" if q else "")
    try:
        upstream = await websockets.connect(url, max_size=16_000_000, open_timeout=20)
    except Exception as e:  # noqa: BLE001 - any failure to reach Google ends the session the same way
        await browser.accept()
        await browser.close(code=1011, reason=f"upstream: {type(e).__name__}"[:120])
        return
    await browser.accept()

    async def down():  # Google -> caller
        async for msg in upstream:
            if isinstance(msg, bytes):
                await browser.send_bytes(msg)
            else:
                await browser.send_text(msg)

    async def up():  # caller -> Google
        while True:
            m = await browser.receive()
            if m["type"] == "websocket.disconnect":
                return
            if m.get("bytes") is not None:
                await upstream.send(m["bytes"])
            elif m.get("text") is not None:
                await upstream.send(m["text"])

    tasks = [asyncio.create_task(down()), asyncio.create_task(up())]
    try:
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    finally:
        for t in tasks:
            t.cancel()
        code, reason = upstream.close_code, upstream.close_reason
        await upstream.close()
        try:
            # pass Google's close code on (e.g. 1007 with its reason), so the API can say what went wrong
            await browser.close(code=code or 1000, reason=(reason or "")[:120])
        except (RuntimeError, WebSocketDisconnect):
            pass


app = Starlette(routes=[
    Route("/healthz", healthz),
    WebSocketRoute("/ws/{rest:path}", forward_ws),
    Route("/{rest:path}", forward, methods=["GET", "POST", "PUT", "PATCH", "DELETE"]),
])
