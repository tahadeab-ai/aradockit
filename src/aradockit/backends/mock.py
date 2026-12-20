"""Deterministic offline mock backend for CI, unit tests, and local demos."""

from __future__ import annotations

import json
from typing import Literal

from aradockit.backends.base import BackendResponse

MockScenario = Literal["clean", "degraded", "malformed", "mismatch"]

_SCENARIOS: dict[MockScenario, str] = {
    "clean": json.dumps(
        {
            "doc_type": "receipt",
            "vendor_or_org": "مؤسسة الأمل للتجارة",
            "document_id": "INV-2026-0142",
            "date_raw": "٢٠٢٦/٠٥/١٢",
            "date_iso": "2026-05-12",
            "currency": "YER",
            "total_raw": "١٤٥٠٠ ر.ي",
            "total_numeric": 14500.0,
            "tax_numeric": 0.0,
            "has_handwriting": False,
            "handwritten_note": None,
            "line_items": [
                {
                    "description": "أرز بسمتي 10 كجم",
                    "qty": 2.0,
                    "unit_price": 7250.0,
                    "line_total": 14500.0,
                }
            ],
        },
        ensure_ascii=False,
    ),
    "degraded": json.dumps(
        {
            "doc_type": None,
            "vendor_or_org": None,
            "document_id": None,
            "date_raw": None,
            "date_iso": None,
            "currency": None,
            "total_raw": None,
            "total_numeric": None,
            "tax_numeric": None,
            "has_handwriting": None,
            "handwritten_note": None,
            "line_items": [],
        },
        ensure_ascii=False,
    ),
    "mismatch": json.dumps(
        {
            "doc_type": "invoice",
            "vendor_or_org": "Al-Noor Trading",
            "document_id": "INV-99",
            "date_raw": "2026-01-10",
            "date_iso": "2026-01-10",
            "currency": "USD",
            "total_raw": "120.00 USD",
            "total_numeric": 999.0,
            "tax_numeric": 10.0,
            "has_handwriting": False,
            "handwritten_note": None,
            "line_items": [],
        },
        ensure_ascii=False,
    ),
    "malformed": "{not valid json",
}


class MockBackend:
    """Offline backend returning deterministic JSON responses with zero network I/O."""

    name = "mock"

    def __init__(self, scenario: MockScenario = "clean", raw_response: str | None = None) -> None:
        if raw_response is None and scenario not in _SCENARIOS:
            valid = ", ".join(_SCENARIOS)
            raise ValueError(f"Unknown mock scenario {scenario!r}. Choose from: {valid}.")
        self.scenario = scenario
        self._raw_response = raw_response

    def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
        """Return the configured deterministic payload without touching the network."""
        del image_bytes, prompt
        text = self._raw_response if self._raw_response is not None else _SCENARIOS[self.scenario]
        return BackendResponse(raw_text=text, backend=self.name, latency_ms=1.2)
