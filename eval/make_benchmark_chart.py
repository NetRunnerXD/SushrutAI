"""Draw docs/images/benchmarks.png from the saved eval reports.

Top: headline accuracy tiles. Bottom: latency of the instant paths on a log scale (all sub-second).
Run: python eval/make_benchmark_chart.py
"""
from __future__ import annotations

import json
from pathlib import Path

import matplotlib
from matplotlib import font_manager

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
import matplotlib.ticker  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
REP = ROOT / "eval" / "reports"
OUT = ROOT / "docs" / "images" / "benchmarks.png"

for f in ("Inter-Regular.ttf", "Inter-Medium.ttf", "Inter-SemiBold.ttf"):
    p = Path("C:/Windows/Fonts") / f
    if p.exists():
        font_manager.fontManager.addfont(str(p))
plt.rcParams["font.family"] = "Inter"

INK, MUTED, GRID, SURFACE, CARD, ACCENT = "#0a1230", "#5b6683", "#e3e7ef", "#ffffff", "#f5f7fb", "#0d9488"

lat = json.loads((REP / "latency.json").read_text("utf-8"))
speed = json.loads((REP / "speed_modes.json").read_text("utf-8"))
spec = json.loads((REP / "specialists.json").read_text("utf-8"))
# The full safety and voice-intent dumps are git-ignored; fall back to their recorded results (2026-11-26 run).
_safety_dumps = sorted(REP.glob("safety_*_full.json"))
safety = (json.loads(_safety_dumps[-1].read_text("utf-8"))["summary"] if _safety_dumps
          else {"passed": 72, "total": 72})
_intent = REP / "voice_intent.json"
intent = json.loads(_intent.read_text("utf-8")) if _intent.exists() else {"command_accuracy": 0.988}
lang = json.loads((REP / "lang_detect.json").read_text("utf-8"))["summary"]

tiles = [
    (f"{safety['passed']}/{safety['total']}", "emergency & safety\nred-team prompts passed"),
    (f"{intent['command_accuracy'] * 100:.1f}%", "voice commands understood\n0 false triggers"),
    (f"{lang['after_pct']:.0f}%", "spoken language\ndetected correctly"),
    ("6.7 MB", "Android app size\nworks on Android 8.0+"),
]

bars = [  # label, milliseconds, condition
    ("Voice-command parsing", lat["voice_command_parse"]["p50_ms"], "CPU, median of 1,460"),
    ("Emergency red-flag check", lat["red_flag_check"]["p50_ms"], "CPU, 72 prompts, median of 1,440"),
    ("Chest X-ray screen", spec["cxr"]["seconds_per_image"] * 1000, "median per image"),
    ("Safety guard (Llama Guard 3)", speed["chat"]["instant"]["stage_median_s"]["guard"] * 1000, "local GPU, median"),
    ("Medical knowledge search", speed["chat"]["instant"]["stage_median_s"]["search"] * 1000, "local GPU, median"),
]


def fmt(ms: float) -> str:
    if ms < 1:
        return f"{ms:.3f} ms".replace("0.007", "0.007")
    if ms < 1000:
        return f"{ms:.0f} ms"
    return f"{ms / 1000:.1f} s"


fig = plt.figure(figsize=(12, 7.2), dpi=200, facecolor=SURFACE)
fig.text(0.04, 0.945, "SushrutAI performance", fontsize=22, fontweight="semibold", color=INK)
fig.text(0.04, 0.905, "Measured on our own eval sets · raw results in eval/reports/", fontsize=11, color=MUTED)

# headline tiles
w, gap, top = 0.215, 0.0133, 0.66
for i, (value, label) in enumerate(tiles):
    x = 0.04 + i * (w + gap)
    ax = fig.add_axes((x, top, w, 0.2))
    ax.set_axis_off()
    ax.add_patch(plt.Rectangle((0, 0), 1, 1, transform=ax.transAxes, facecolor=CARD, edgecolor=GRID, lw=1))
    ax.add_patch(plt.Rectangle((0, 0), 0.018, 1, transform=ax.transAxes, facecolor=ACCENT, lw=0))
    ax.text(0.08, 0.62, value, fontsize=30, fontweight="semibold", color=INK, va="center")
    ax.text(0.08, 0.24, label, fontsize=10.5, color=MUTED, va="center", linespacing=1.35)

# latency bars (log scale, one hue)
ax = fig.add_axes((0.30, 0.1, 0.56, 0.44))
names = [b[0] for b in bars][::-1]
vals = [b[1] for b in bars][::-1]
conds = [b[2] for b in bars][::-1]
y = range(len(vals))
ax.barh(y, vals, height=0.5, color=ACCENT, edgecolor=SURFACE, linewidth=2)
ax.set_xscale("log")
ax.set_xlim(0.003, 20000)
ax.axvline(1000, color=INK, lw=1, ls=(0, (4, 3)))
ax.text(1000, len(vals) - 0.35, " 1 second", color=INK, fontsize=10, va="bottom")
ax.set_yticks(list(y))
ax.set_yticklabels(names, fontsize=11.5, color=INK)
for yi, v, c in zip(y, vals, conds):
    lx = 1500 if v > 300 else v * 1.35
    ax.text(lx, yi + 0.06, fmt(v), va="center", fontsize=11.5, fontweight="semibold", color=INK)
    ax.text(lx, yi - 0.27, c, va="center", fontsize=8.5, color=MUTED)
ax.set_xticks([0.01, 0.1, 1, 10, 100, 1000])
ax.set_xticklabels(["0.01 ms", "0.1 ms", "1 ms", "10 ms", "100 ms", "1 s"], fontsize=9.5, color=MUTED)
ax.tick_params(axis="y", length=0)
ax.tick_params(axis="x", which="both", length=0)
ax.xaxis.set_minor_locator(matplotlib.ticker.NullLocator())
ax.grid(axis="x", color=GRID, lw=0.8)
ax.set_axisbelow(True)
for s in ax.spines.values():
    s.set_visible(False)
fig.text(0.04, 0.585, "Key steps answer in under a second", fontsize=14, fontweight="semibold", color=INK)
fig.text(0.04, 0.025, "Latency on a laptop (AMD CPU, RTX 3060 6 GB). Log scale: each gridline is 10× slower.",
         fontsize=9, color=MUTED)

OUT.parent.mkdir(parents=True, exist_ok=True)
fig.savefig(OUT, facecolor=SURFACE)
print("saved", OUT)
