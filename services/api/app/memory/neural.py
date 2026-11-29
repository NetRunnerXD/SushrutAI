"""The neural correlation engine when PyTorch is installed; a plain "not available" result when it is not.

PyTorch is not a core dependency: the free cloud server (512 MB) runs without it. Callers get the same shape either
way, so the Context Navigator and the chat memory keep working — just without the neural scores.
"""
from __future__ import annotations

import logging
from typing import Any

log = logging.getLogger("sushrut.neural")

try:  # noqa: SIM105 — the optional heavy dependency
    from app.memory.neural_correlator import build_clinical_neural_graph as _build
    from app.memory.neural_correlator import device_info as _device_info
    AVAILABLE = True
except ImportError as e:  # PyTorch missing
    log.info("neural correlation off: %s", e)
    _build = None
    _device_info = None
    AVAILABLE = False


def device_info() -> dict[str, Any]:
    if _device_info is not None:
        return _device_info()
    return {"device": "unavailable", "gpu_boosted": False, "device_name": "PyTorch not installed", "torch_version": None}


def empty_graph() -> dict[str, Any]:
    return {**device_info(), "latency_ms": 0.0, "nodes": [], "edges": [], "temporal_score": 0.0,
            "cnn_motif_score": 0.0, "customizations": []}


def build_clinical_neural_graph(**kwargs: Any) -> dict[str, Any]:
    """The neural graph, or an empty one (same keys) when PyTorch is not installed."""
    if _build is None:
        return empty_graph()
    return _build(**kwargs)
