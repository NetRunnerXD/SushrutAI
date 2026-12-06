"""Production / hosted-server pieces: database URL, rate limits, Gemini standing in for local models, no-PyTorch."""
import pytest

from app.db import async_db_url
from app.llm import providers
from app.llm.providers import GeminiAsLocal, LlmResult, ProviderUnavailable
from app.memory import neural
from app.security.ratelimit import RateLimiter


def test_neon_url_becomes_asyncpg_with_tls():
    url, args = async_db_url("postgresql://u:p@ep-x.ap-southeast-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require")
    assert url == "postgresql+asyncpg://u:p@ep-x.ap-southeast-1.aws.neon.tech/neondb"
    assert args == {"ssl": "require"}
    assert async_db_url("postgres://u:p@h/db")[0] == "postgresql+asyncpg://u:p@h/db"
    # already-async and SQLite URLs are left alone
    assert async_db_url("postgresql+asyncpg://u:p@h/db") == ("postgresql+asyncpg://u:p@h/db", {})
    assert async_db_url("sqlite+aiosqlite:///x.db") == ("sqlite+aiosqlite:///x.db", {})


def test_rate_limits(monkeypatch):
    from app.config import get_settings

    monkeypatch.setenv("RATE_LIMIT_TEST", "1")
    monkeypatch.setattr(get_settings(), "rate_limit_per_min", 120)  # as deployed, whatever the local .env says
    rl = RateLimiter()
    t = 1000.0
    # sign-in: 10 per minute per visitor
    assert all(rl.check("1.1.1.1", "/api/v1/auth/guest", "POST", t + i) is None for i in range(10))
    wait = rl.check("1.1.1.1", "/api/v1/auth/guest", "POST", t + 11)
    assert wait is not None and 1 <= wait <= 61
    # another visitor is unaffected; the limit clears after a minute
    assert rl.check("2.2.2.2", "/api/v1/auth/guest", "POST", t + 11) is None
    assert rl.check("1.1.1.1", "/api/v1/auth/guest", "POST", t + 75) is None
    # health checks and CORS preflights are never limited
    assert all(rl.check("1.1.1.1", "/healthz", "GET", t) is None for _ in range(500))
    assert rl.check("1.1.1.1", "/api/v1/chat/sessions/x/messages", "OPTIONS", t) is None


@pytest.mark.asyncio
async def test_gemini_stands_in_for_local_models(monkeypatch):
    calls = []

    class FakeGemini:
        available = True

        async def chat(self, model, messages, **kw):
            calls.append((model, bool(kw.get("images"))))
            return LlmResult("ok", "gemini", model, "G", 1, {})

    monkeypatch.setattr(providers, "gemini", lambda: FakeGemini())
    s = providers.get_settings()
    g = GeminiAsLocal()
    await g.chat(s.llm_model, [{"role": "user", "content": "hi"}])
    await g.chat(s.rx_vlm_model, [{"role": "user", "content": "read"}], images=["b64"])
    await g.chat(s.fast_llm_model, [{"role": "user", "content": "hi"}])
    assert calls == [(s.gemini_model, False), (s.gemini_model, True), (s.gemini_fast_model, False)]
    # the guard and suggestion models fall back to their rule-based paths instead of spending the quota
    with pytest.raises(ProviderUnavailable):
        await g.chat(s.guard_model, [{"role": "user", "content": "x"}])
    assert s.llm_model in await g.models()


def test_ollama_switches_to_gemini(monkeypatch):
    s = providers.get_settings()
    monkeypatch.setattr(s, "llm_backend", "gemini")
    assert isinstance(providers.ollama(), GeminiAsLocal)
    monkeypatch.setattr(s, "llm_backend", "local")
    assert isinstance(providers.ollama(), providers.Ollama)


def test_neural_graph_shape_without_pytorch(monkeypatch):
    monkeypatch.setattr(neural, "_build", None)
    monkeypatch.setattr(neural, "_device_info", None)
    g = neural.build_clinical_neural_graph(symptoms=[], medications=[])
    assert g["nodes"] == [] and g["edges"] == [] and g["device"] == "unavailable"
    assert set(neural.empty_graph()) >= {"latency_ms", "temporal_score", "cnn_motif_score", "customizations"}


def test_busy_gemini_model_is_skipped_and_rejected_schema_remembered(monkeypatch):
    """Seen live on the free tier: the main model 503s and the next one rejects the schema. The chain must move on
    quickly, and the next question must not wait on the same failures again."""
    import asyncio
    from app.llm import providers as p

    monkeypatch.setattr(p, "_gemini_busy_until", {})
    monkeypatch.setattr(p, "_schema_rejected", set())
    calls: list[str] = []

    async def fake(name, url, key, model, msgs, **kw):
        calls.append(model)
        if model == "busy-model":
            raise p.ProviderUnavailable("Gemini error 503: UNAVAILABLE")
        return '{"ok": true}'

    monkeypatch.setattr(p, "_openai_chat", fake)
    g = p.Gemini(); g.key = "k"
    r = asyncio.run(g.chat("busy-model", [{"role": "user", "content": "hi"}], schema={"type": "object"}))
    assert r.model != "busy-model" and calls[0] == "busy-model"
    calls.clear()
    asyncio.run(g.chat("busy-model", [{"role": "user", "content": "hi"}]))
    assert "busy-model" not in calls          # skipped for two minutes

    assert p._response_formats({"type": "object"}, "m")[0]["type"] == "json_schema"
    p._schema_rejected.add(p._schema_key("m", {"type": "object"}))
    assert p._response_formats({"type": "object"}, "m") == [{"type": "json_object"}]


def test_neon_pooled_url_turns_off_statement_caches():
    url, args = async_db_url("postgresql://u:p@ep-x-pooler.c-5.ap-southeast-1.aws.neon.tech/neondb?sslmode=require")
    assert args == {"ssl": "require", "statement_cache_size": 0}
    assert url.endswith("/neondb?prepared_statement_cache_size=0")
    # the direct address keeps the caches
    assert async_db_url("postgresql://u:p@ep-x.c-5.ap-southeast-1.aws.neon.tech/neondb?sslmode=require")[1] == {"ssl": "require"}


def test_missing_gemini_key_says_so(monkeypatch):
    """docker compose up with no keys: the chat must say the key is not set, not "start Ollama"."""
    import asyncio
    g = providers.Gemini(); g.key = ""
    with pytest.raises(ProviderUnavailable) as e:
        asyncio.run(g.chat("gemini-3.5-flash", [{"role": "user", "content": "hi"}]))
    assert "GEMINI_API_KEY" in e.value.hint and "Ollama" not in e.value.hint
