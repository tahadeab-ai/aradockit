"""Tests for canonical schema validation and prompt alignment."""

from __future__ import annotations

import pytest
from pydantic import ValidationError

from aradockit.prompts import SYSTEM_PROMPT, build_extraction_prompt
from aradockit.schema import DocRecord


def test_doc_record_accepts_arabic_and_other_currency() -> None:
    record = DocRecord(
        doc_type="invoice",
        vendor_or_org="شركة النور",
        document_id="٢٠٢٦-٠٠١",
        date_raw="٢٠٢٦/٠٥/٠١",
        date_iso="2026-05-01",
        currency="OTHER",
        total_raw="١٠٠٠ جنيه",
        total_numeric=1000.0,
        tax_numeric=None,
        has_handwriting=True,
        handwritten_note="مدفوع",
        line_items=[],
    )
    assert record.currency == "OTHER"
    assert record.tax_numeric is None


def test_doc_record_forbids_extra_keys() -> None:
    with pytest.raises(ValidationError):
        DocRecord.model_validate({"doc_type": "receipt", "unexpected": "x"})


def test_doc_record_rejects_invalid_currency() -> None:
    with pytest.raises(ValidationError):
        DocRecord.model_validate({"currency": "EUR"})


def test_prompt_contains_other_currency_rule_and_schema() -> None:
    assert '"OTHER"' in SYSTEM_PROMPT
    assert "date_iso" in SYSTEM_PROMPT
    prompt = build_extraction_prompt()
    assert "JSON Schema:" in prompt
    assert "vendor_or_org" in prompt
    assert "line_items" in prompt
