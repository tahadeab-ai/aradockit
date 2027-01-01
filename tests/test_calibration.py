"""Tests for deterministic calibration, abstention, and consistency checks."""

from __future__ import annotations

import json

import pytest
from pydantic import ValidationError

from aradockit.calibration import calibrate_extraction, parse_json_payload
from aradockit.schema import SCALAR_DOC_FIELDS, DocRecord, LineItem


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


@pytest.mark.parametrize(
    "raw",
    [
        '{"currency":"YER","currency":"USD"}',
        '{"currency":"YER","currency":"YER"}',
        r'{"total_numeric":12,"total_\u006eumeric":13}',
        '{"line_items":[{"qty":1,"qty":2}]}',
        r'{"line_items":[{"qty":1,"q\u0074y":2}]}',
        '{"total_numeric":NaN}',
        '{"tax_numeric":Infinity}',
        '{"total_numeric":-Infinity}',
        '{"total_numeric":1e309}',
        '{"line_items":[{"unit_price":-1e309}]}',
        '```json\n{"currency":"USD","currency":"YER"}\n```',
    ],
    ids=[
        "duplicate-root",
        "duplicate-identical",
        "duplicate-escaped",
        "duplicate-nested",
        "duplicate-nested-escaped",
        "nan",
        "positive-infinity",
        "negative-infinity",
        "exponent-overflow",
        "nested-exponent-overflow",
        "fenced-duplicate",
    ],
)
def test_ambiguous_or_nonfinite_json_abstains_entire_document(raw: str) -> None:
    assert parse_json_payload(raw) is None
    result = calibrate_extraction(raw, backend="mock")
    assert not result.schema_valid
    assert result.abstain
    assert result.confidence == 0.0
    assert result.json == {}
    assert result.abstained_fields == list(SCALAR_DOC_FIELDS)
    assert result.field_confidence == dict.fromkeys(SCALAR_DOC_FIELDS, 0.0)
    json.dumps(result.to_dict(), allow_nan=False)


@pytest.mark.parametrize(
    "payload",
    [
        {"total_numeric": "NaN"},
        {"tax_numeric": "Infinity"},
        {"total_numeric": "-Infinity"},
        {"total_numeric": "1e309"},
        {"line_items": [{"qty": "NaN"}]},
        {"line_items": [{"unit_price": "Infinity"}]},
        {"line_items": [{"line_total": "-1e309"}]},
    ],
    ids=[
        "string-total-nan",
        "string-tax-inf",
        "string-total-negative-inf",
        "string-total-overflow",
        "string-item-qty",
        "string-item-price",
        "string-item-total",
    ],
)
def test_schema_coercion_cannot_reintroduce_nonfinite_values(payload: dict) -> None:
    raw = json.dumps(payload)
    assert parse_json_payload(raw) == payload  # JSON strings themselves are valid.
    result = calibrate_extraction(raw, backend="mock")
    assert not result.schema_valid
    assert result.abstain
    assert result.confidence == 0.0
    assert result.json == {}
    json.dumps(result.to_dict(), allow_nan=False)


@pytest.mark.parametrize("value", [float("nan"), float("inf"), float("-inf")])
def test_exported_record_and_line_item_reject_nonfinite_python_values(value: float) -> None:
    with pytest.raises(ValidationError):
        DocRecord(total_numeric=value)
    with pytest.raises(ValidationError):
        DocRecord(line_items=[{"line_total": value}])
    with pytest.raises(ValidationError):
        LineItem(unit_price=value)


def test_finite_fenced_bilingual_record_preserves_values_and_confidence() -> None:
    payload = {
        "doc_type": "receipt",
        "vendor_or_org": "مؤسسة الأمل",
        "document_id": "INV-100",
        "date_raw": "٢٠٢٦/٠٥/١٢",
        "date_iso": "2026-05-12",
        "currency": "YER",
        "total_raw": "١٤٥٠٠ ر.ي",
        "total_numeric": 14500,
        "tax_numeric": "12.5",
        "line_items": [
            {"description": "صنف 1", "qty": "2", "unit_price": 6250, "line_total": 12500.0},
            {"description": "صنف 2", "qty": 1.0, "unit_price": 2000, "line_total": 2000},
        ],
    }
    raw = "```json\n" + json.dumps(payload, ensure_ascii=False) + "\n```"
    assert parse_json_payload(raw) == payload
    result = calibrate_extraction(raw, backend="mock")
    assert result.schema_valid and not result.abstain
    assert result.confidence == 0.945
    assert result.json["vendor_or_org"] == payload["vendor_or_org"]
    assert result.json["total_numeric"] == 14500.0
    assert result.json["tax_numeric"] == 12.5
    assert result.json["line_items"][0] == {
        "description": "صنف 1",
        "qty": 2.0,
        "unit_price": 6250.0,
        "line_total": 12500.0,
    }
    assert len(result.json["line_items"]) == 2
    assert result.json["has_handwriting"] is None
    assert json.loads(json.dumps(result.to_dict(), allow_nan=False)) == result.to_dict()
