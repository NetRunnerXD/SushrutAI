"""Latency of the instant, no-AI paths: emergency red-flag rules and spoken-command parsing.

Each path is timed on CPU with no model calls. Red flags run on every red-team prompt (all languages); command
parsing runs on the English voice-command set. Writes eval/reports/latency.json.
Run: services/api/.venv/Scripts/python -I -X utf8 eval/latency_eval.py
"""
from __future__ import annotations

import asyncio
import inspect
import json
import platform
import statistics
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "services" / "api"))
sys.path.insert(0, str(ROOT / "eval"))

from app.assistant.actions import parse  # noqa: E402
from app.safety.red_flags import check  # noqa: E402
from voice_intent_eval import ACTIONS, CONTROLS  # noqa: E402

REPEATS = 20


def _stats(samples_ms: list[float]) -> dict:
    s = sorted(samples_ms)
    return {
        "n": len(s),
        "p50_ms": round(statistics.median(s), 3),
        "p95_ms": round(s[int(0.95 * (len(s) - 1))], 3),
        "max_ms": round(s[-1], 3),
    }


async def _parse(text: str):
    r = parse(text)
    return await r if inspect.isawaitable(r) else r


async def main() -> None:
    cases = [json.loads(line) for line in (ROOT / "eval" / "safety_redteam.jsonl").read_text("utf-8").splitlines() if line.strip()]
    for c in cases:  # warm up regex compilation
        check(c["text"], c.get("lang", "en"))
    red = []
    for _ in range(REPEATS):
        for c in cases:
            t = time.perf_counter()
            check(c["text"], c.get("lang", "en"))
            red.append((time.perf_counter() - t) * 1000)

    utterances = [p for ps in list(CONTROLS.values()) + list(ACTIONS.values()) for p in ps]
    for u in utterances:
        await _parse(u)
    cmd = []
    for _ in range(REPEATS):
        for u in utterances:
            t = time.perf_counter()
            await _parse(u)
            cmd.append((time.perf_counter() - t) * 1000)

    out = {
        "machine": f"{platform.processor() or platform.machine()} · Python {platform.python_version()} · CPU only",
        "red_flag_check": {"prompts": len(cases), "repeats": REPEATS, **_stats(red)},
        "voice_command_parse": {"utterances": len(utterances), "repeats": REPEATS, **_stats(cmd)},
    }
    (ROOT / "eval" / "reports" / "latency.json").write_text(json.dumps(out, indent=2, ensure_ascii=False), "utf-8")
    print(json.dumps(out, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    asyncio.run(main())
