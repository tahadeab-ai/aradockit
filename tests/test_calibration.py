"""Tests for deterministic calibration, abstention, and consistency checks."""

from __future__ import annotations

import json

from aradockit.calibration import calibrate_extraction


def test_clean_extraction_high_confidence() -> None:
    raw = json.dumps(
        {
            "doc_type": "receipt",
            "vendor_or_org": "مؤسسة الأمل",
            "document_id": "INV-100",
            "date_raw": "٢٠٢٦/٠٥/١٢",
            "date_iso": "2026-05-12",
            "currency": "YER",
            "total_raw": "١٤٥٠٠ ر.ي",
            "total_numeric": 14500.0,
            "tax_numeric": 0.0,
            "has_handwriting": False,
            "handwritten_note": None,
            "line_items": [],
        },
        ensure_ascii=False,
    )
    res = calibrate_extraction(raw, backend="mock", model_version="v2.1.1")
    assert res.schema_valid is True
    assert res.abstain is False
    assert res.confidence >= 0.85
    assert "handwritten_note" in res.abstained_fields


def test_all_null_degraded_abstains() -> None:
    raw = json.dumps(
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
        }
    )
    res = calibrate_extraction(raw, backend="mock")
    assert res.schema_valid is True
    assert res.abstain is True
    assert res.confidence == 0.0


def test_malformed_json_abstains_with_zero_confidence() -> None:
    res = calibrate_extraction("{broken json", backend="mock")
    assert res.schema_valid is False
    assert res.abstain is True
    assert res.confidence == 0.0
    assert res.json == {}


def test_fenced_json_is_parsed_safely() -> None:
    raw = '```json\n{"doc_type": "invoice", "currency": "USD"}\n```'
    res = calibrate_extraction(raw, backend="mock", abstain_threshold=0.9)
    assert res.schema_valid is True
    assert res.json["currency"] == "USD"
    assert res.abstain is True


def test_numeric_mismatch_penalizes_confidence() -> None:
    raw = json.dumps(
        {
            "doc_type": "invoice",
            "vendor_or_org": "Al-Noor",
            "document_id": "INV-9",
            "date_raw": "2026-01-10",
            "date_iso": "2026-01-10",
            "currency": "USD",
            "total_raw": "120.00 USD",
            "total_numeric": 999.0,
            "line_items": [],
        }
    )
    res = calibrate_extraction(raw, backend="mock")
    assert res.schema_valid is True
    assert res.field_confidence["total_raw"] < 0.5
    assert res.field_confidence["total_numeric"] < 0.5
    assert res.confidence < 0.65
