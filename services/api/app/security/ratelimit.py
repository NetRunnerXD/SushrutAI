"""In-memory sliding-window rate limits per visitor (one server instance, as on the free Render plan).

Tighter limits where a request costs the most: sign-in / guest accounts, chat answers (an AI call each) and uploads.
RATE_LIMIT_PER_MIN sets the general limit; 0 turns limiting off (local development, tests).
"""
from __future__ import annotations

import os
import re
import time
from collections import defaultdict, deque

from app.config import get_settings

# (path pattern, methods, requests per minute)
_RULES: list[tuple[re.Pattern[str], set[str], int]] = [
    (re.compile(r"^/api/v1/auth/"), {"POST"}, 10),
    (re.compile(r"^/api/v1/chat/sessions/[^/]+/messages"), {"POST"}, 20),
    (re.compile(r"^/api/v1/(documents|prescriptions/parse|reports/parse|images/analyze)"), {"POST"}, 10),
]


class RateLimiter:
    def __init__(self) -> None:
        self.hits: dict[tuple[str, str], deque[float]] = defaultdict(deque)

    def _bucket(self, path: str, method: str) -> tuple[str, int]:
        general = get_settings().rate_limit_per_min
        for i, (pat, methods, per_min) in enumerate(_RULES):
            if method in methods and pat.search(path):
                return f"r{i}", min(per_min, general) if general else 0
        return "all", general

    def check(self, ip: str, path: str, method: str, now: float | None = None) -> int | None:
        """None when allowed; otherwise the seconds to wait."""
        if os.environ.get("PYTEST_CURRENT_TEST") and not os.environ.get("RATE_LIMIT_TEST"):
            return None
        if path in ("/healthz",) or method == "OPTIONS":
            return None
        if path.startswith("/api/v1/channels/telegram/") and path.endswith(("/webhook", "/tick")):
            return None  # every update comes from Telegram's few addresses; the bot limits each chat itself
        name, per_min = self._bucket(path, method)
        if per_min <= 0:
            return None
        now = time.monotonic() if now is None else now
        q = self.hits[(ip, name)]
        while q and now - q[0] >= 60:
            q.popleft()
        if len(q) >= per_min:
            return max(1, int(60 - (now - q[0])) + 1)
        q.append(now)
        if len(self.hits) > 50_000:  # keep memory bounded
            for k in [k for k, v in self.hits.items() if not v or now - v[-1] >= 60]:
                del self.hits[k]
        return None


limiter = RateLimiter()
