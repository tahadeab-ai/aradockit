"""Tests for deterministic calibration, abstention, and consistency checks."""

from __future__ import annotations

import json

import pytest
from pydantic import ValidationError

from aradockit.calibration import _parse_numeric_from_raw, calibrate_extraction, parse_json_payload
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


@pytest.mark.parametrize(
    ("raw_total", "expected"),
    [
        ("1,234.56 USD", 1234.56),
        ("1,234,567 YER", 1234567.0),
        ("١٬٢٣٤٫٥٦ ر.ي", 1234.56),
        ("١٬٢٣٤٬٥٦٧ ر.ي", 1234567.0),
        ("1.234,56 EUR", 1234.56),
        ("1.234.567 EUR", 1234567.0),
        ("-2.345,67 EUR", -2345.67),
        ("١٢٣٫٤٥٦", 123.456),
        ("۱۲٬۳۴۵٫۶۷", 12345.67),
        ("١٤٥٠٠ ر.ي", 14500.0),
        ("120.00 USD", 120.0),
        ("1,234 SAR", 1234.0),
        ("1.234 USD", 1.234),
        ("12,50 EUR", 12.5),
        ("0,123 EUR", 0.123),
        ("+250 EGP", 250.0),
        ("١٢٫٥٠ ريال", 12.5),
        ("123EUR", 123.0),
        ("الإجمالي: ١٢٣ ر.س", 123.0),
        ("USD $123.45", 123.45),
        ("٢٥٠ ر.ي", 250.0),
    ],
    ids=[
        "valid-01",
        "valid-02",
        "valid-03",
        "valid-04",
        "valid-05",
        "valid-06",
        "valid-07",
        "valid-08",
        "valid-09",
        "valid-10",
        "valid-11",
        "valid-12",
        "valid-13",
        "valid-14",
        "valid-15",
        "valid-16",
        "valid-17",
        "valid-18",
        "valid-19",
        "valid-20",
        "valid-21",
    ],
)
def test_complete_locale_total_preserves_full_value(raw_total: str, expected: float) -> None:
    assert _parse_numeric_from_raw(raw_total) == pytest.approx(expected)


@pytest.mark.parametrize(
    "raw_total",
    [
        "1,23,456 YER",
        "1.234.56 EUR",
        "12,34.56 USD",
        "1234,567 USD",
        "1,234.56.78 USD",
        "١٬٢٣٤.٥٦",
        "1٬234.56",
        "1 234,56 EUR",
        "100 / 200 YER",
        "USD --123",
        "USD .5",
        "USD 123,",
        "1e3 USD",
        "−123 USD",
        "１２３ USD",
        "١٢٣ ريال ٤٥",
        "no printed amount",
        "USD − 123",
        "USD -- 123",
        "USD –123",
        "USD — 123",
        "(123.45)",
        "USD (123.45)",
        "1e USD",
        "1E",
        "1e+ USD",
        "1eUSD",
        "USD -\u200f 123",
        "USD −\u200e123",
        "1 . USD",
        "1 ٫ USD",
        "USD + 123",
        "123 USD -",
        "USD \u200f123",
        "9" * 129,
    ],
    ids=[
        "malformed-01",
        "malformed-02",
        "malformed-03",
        "malformed-04",
        "malformed-05",
        "malformed-06",
        "malformed-07",
        "malformed-08",
        "malformed-09",
        "malformed-10",
        "malformed-11",
        "malformed-12",
        "malformed-13",
        "malformed-14",
        "malformed-15",
        "malformed-16",
        "malformed-17",
        "malformed-18",
        "malformed-19",
        "malformed-20",
        "malformed-21",
        "malformed-22",
        "malformed-23",
        "malformed-24",
        "malformed-25",
        "malformed-26",
        "malformed-27",
        "malformed-28",
        "malformed-29",
        "malformed-30",
        "malformed-31",
        "malformed-32",
        "malformed-33",
        "malformed-34",
        "malformed-35",
    ],
)
def test_ambiguous_or_malformed_total_is_not_partially_parsed(raw_total: str) -> None:
    assert _parse_numeric_from_raw(raw_total) is None


@pytest.mark.parametrize(
    ("raw_total", "correct", "old_prefix"),
    [
        ("1,234,567 YER", 1234567.0, 1234.0),
        ("١٬٢٣٤٬٥٦٧ ر.ي", 1234567.0, 1234.0),
        ("1.234,56 EUR", 1234.56, 1.234),
    ],
    ids=[
        "prefix-01",
        "prefix-02",
        "prefix-03",
    ],
)
def test_total_calibration_no_longer_rewards_truncated_prefix(
    raw_total: str, correct: float, old_prefix: float
) -> None:
    def result(value: float):
        return calibrate_extraction(
            json.dumps({"total_raw": raw_total, "total_numeric": value}, ensure_ascii=False),
            backend="fixture", latency_ms=2.0,
        )

    exact = result(correct)
    truncated = result(old_prefix)
    assert exact.schema_valid and truncated.schema_valid
    assert exact.json["total_raw"] == raw_total
    assert exact.json["total_numeric"] == correct
    assert exact.field_confidence["total_raw"] == exact.field_confidence["total_numeric"] == 0.9
    assert truncated.field_confidence["total_raw"] < 0.5
    assert truncated.field_confidence["total_numeric"] < 0.5
    assert truncated.confidence < exact.confidence
    assert truncated.latency_ms == exact.latency_ms == 2.0


def test_malformed_total_penalized_but_missing_optional_total_is_not() -> None:
    for raw, prefix in [
        ("1,23,456 YER", 1.23),
        ("USD − 123", 123.0),
        ("(123.45)", 123.45),
        ("1e USD", 1.0),
    ]:
        malformed = calibrate_extraction(
            json.dumps({"total_raw": raw, "total_numeric": prefix}, ensure_ascii=False),
            backend="fixture",
        )
        assert malformed.schema_valid
        assert malformed.field_confidence["total_raw"] < 0.5
        assert malformed.field_confidence["total_numeric"] < 0.5
    for payload, present, missing in [
        ({"total_raw": "1,234,567 YER"}, "total_raw", "total_numeric"),
        ({"total_numeric": 1234567.0}, "total_numeric", "total_raw"),
    ]:
        result = calibrate_extraction(json.dumps(payload), backend="fixture")
        assert result.schema_valid
        assert result.field_confidence[present] == 0.9
        assert result.field_confidence[missing] == 0.0
        assert missing in result.abstained_fields
