import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app import __version__
from app.config import get_settings
from app.db import init_db
from app.routers import (
    auth, chat, clinical, consent, conversation, documents, family, medicines, prescriptions, profile, records, reports, system, triage, visit,
    assistant, care, emergency, guided, health_tab, home, medicine_tab, memory, readout, search, today, twin, aegi, voice,
)

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
# httpx logs every request URL at INFO, and Google's API takes its key in the URL (?key=...): keep keys out of logs
for _name in ("httpx", "httpcore"):
    logging.getLogger(_name).setLevel(logging.WARNING)


@asynccontextmanager
async def lifespan(_: FastAPI):
    s = get_settings()
    if not s.is_dev and (len(s.jwt_secret) < 32 or "change-me" in s.jwt_secret or "insecure" in s.jwt_secret):
        raise RuntimeError("Set a strong JWT_SECRET (>= 32 random chars) before running outside dev")
    import os
    if os.getenv("RENDER") and not s.master_key_b64:
        # Render's disk is wiped on every restart: a generated master.key would be lost and every encrypted record
        # in the database with it. The key must come from the environment (and be kept safe elsewhere).
        raise RuntimeError("Set MASTER_KEY_B64 (32 random bytes, base64) on the hosted server")
    await init_db()
    import asyncio

    from app.runtime.device import housekeeping, profile
    profile()  # read once: RAM, GPU memory, cores (shown in Settings)
    stop = asyncio.Event()
    task = asyncio.create_task(housekeeping(stop))  # releases idle speech / translation models
    from app.llm.gemini_host import keep_relay_awake
    relay = asyncio.create_task(keep_relay_awake(stop))  # wakes the Gemini relay with the API (when one is set)
    from app.security.accounts import prune_loop
    prune = asyncio.create_task(prune_loop(stop))  # erases long-idle guest accounts (GUEST_RETENTION_DAYS > 0)
    tg = None
    if s.telegram_bot_token:  # the Telegram channel: answers everything that waited while the server slept
        from app.channels.telegram import worker as tg_worker
        tg = tg_worker.WORKER = tg_worker.Worker()
        tg.start()
    yield
    if tg is not None:
        await tg.stop()
        try:  # count the awake minutes before the free instance goes to sleep
            from app.channels.telegram import awake
            from app.db import SessionLocal
            async with SessionLocal() as db:
                await awake.flush(db)
        except Exception:  # noqa: BLE001
            logging.getLogger("sushrut.telegram").exception("awake count not saved")
    stop.set()
    task.cancel()
    relay.cancel()
    prune.cancel()


app = FastAPI(title="SushrutAI API", version=__version__, lifespan=lifespan,
              description="Voice-first, local-first health information assistant for India. "
                          "Not a substitute for professional medical advice.")


@app.middleware("http")
async def security_headers(request, call_next):
    resp = await call_next(request)
    resp.headers.setdefault("X-Content-Type-Options", "nosniff")
    resp.headers.setdefault("Referrer-Policy", "no-referrer")
    resp.headers.setdefault("X-Frame-Options", "DENY")
    if not get_settings().is_dev:
        resp.headers.setdefault("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
    return resp


@app.middleware("http")
async def rate_limit(request, call_next):
    """Per-visitor limits so one client can't exhaust the AI quota or the server (behind a proxy, run uvicorn with
    --proxy-headers so request.client is the real visitor)."""
    from fastapi.responses import JSONResponse

    from app.security.ratelimit import limiter
    ip = request.client.host if request.client else "unknown"
    wait = limiter.check(ip, request.url.path, request.method)
    if wait is not None:
        return JSONResponse({"detail": "Too many requests — please wait a moment and try again."}, status_code=429,
                            headers={"Retry-After": str(wait)})
    return await call_next(request)


@app.middleware("http")
async def readable_errors(request, call_next):
    """An unexpected error becomes a JSON 500 here, inside the CORS layer. Left to Starlette it is answered outside
    CORS, without the headers, and the browser reports only "Failed to fetch" (as if the server were down)."""
    from fastapi.responses import JSONResponse

    try:
        return await call_next(request)
    except Exception:
        logging.getLogger("sushrut.errors").exception("%s %s failed", request.method, request.url.path)
        return JSONResponse({"detail": "Something went wrong on the server. Please try again."}, status_code=500)


# Added last so it wraps the middleware above: a 429 or 500 from them still carries the CORS headers, so the
# browser shows the reason instead of an unreadable "Failed to fetch".
app.add_middleware(CORSMiddleware, allow_origins=[o.strip() for o in get_settings().cors_origins.split(",")],
                   allow_credentials=True, allow_methods=["*"], allow_headers=["*"])


API = "/api/v1"
from app.channels.telegram import router as telegram  # noqa: E402  (answers 404 while TELEGRAM_BOT_TOKEN is unset)

for r in (telegram, auth, consent, profile, family, medicine_tab, health_tab, records, visit, reports, documents, chat, clinical, conversation, prescriptions, medicines, triage, guided, search,
          assistant, care, home, today, memory, emergency, readout,
          twin, aegi, voice, system):
    app.include_router(r.router, prefix=API)


@app.get("/healthz")
async def healthz():
    return {"ok": True, "version": __version__}
