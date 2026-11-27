"""AEGI test intelligence compatibility module."""
from __future__ import annotations

from app.clinical.investigations import recommend_for_turn


def recommend_tests_with_redundancy_check(signal_text: str, *, existing_tests: list[str] | None = None, max_items: int = 4) -> list[dict]:
    items = recommend_for_turn(signal_text, max_items=max_items)
    seen = {t.lower() for t in (existing_tests or [])}
    return [it for it in items if it.get("investigation_name", "").lower() not in seen]
