"""Synthetic SDK confidence-policy and backend-metadata boundary regressions."""

from __future__ import annotations

import json
import logging
from decimal import Decimal
from fractions import Fraction
from typing import Any

import pytest
from pydantic import ValidationError

import aradockit.calibration as calibration_module
import aradockit.client as client_module
from aradockit.backends.base import BackendResponse
from aradockit.calibration import calibrate_extraction
from aradockit.client import AraDocExtractor
from aradockit.schema import SCALAR_DOC_FIELDS, ExtractionResult

_CLEAN_RAW = json.dumps(
    {
        "doc_type": "receipt",
        "vendor_or_org": "Synthetic fixture",
        "document_id": "SYN-1",
        "date_raw": "2026-01-01",
        "date_iso": "2026-01-01",
        "currency": "YER",
        "total_raw": "100 YER",
        "total_numeric": 100,
        "line_items": [],
    }
)
_LOGGER = "aradockit.calibration"


def _unexpected(*args: Any, **kwargs: Any) -> Any:
    pytest.fail("Invalid configuration must not parse, access input, or dispatch a backend")


def _assert_invalid(result: ExtractionResult, *, latency_ms: float) -> None:
    assert not result.schema_valid
    assert result.abstain
    assert result.json == {}
    assert result.confidence == 0.0
    assert result.field_confidence == dict.fromkeys(SCALAR_DOC_FIELDS, 0.0)
    assert result.abstained_fields == list(SCALAR_DOC_FIELDS)
    assert result.latency_ms == latency_ms
    assert json.loads(json.dumps(result.to_dict(), allow_nan=False)) == result.to_dict()


def _assert_warning(caplog: pytest.LogCaptureFixture, reason: str) -> None:
    records = [record for record in caplog.records if record.name == _LOGGER]
    assert [record.getMessage() for record in records] == [
        "Extraction metadata rejected: " + reason
    ]


@pytest.mark.parametrize(
    "threshold",
    [
        float("nan"), float("inf"), float("-inf"), -0.1, 1.1,
        True, False, "0.5", None, 10**400,
        Decimal("1.000000000000000000001"), Decimal("-1e-1000"),
        Fraction(10**30 + 1, 10**30),
    ],
    ids=[
        "nan", "inf", "negative-inf", "below-zero", "above-one",
        "true", "false", "string", "none", "overflow-int",
        "decimal-above-one", "decimal-under-zero", "fraction-above-one",
    ],
)
def test_direct_invalid_threshold_rejected_before_parse(
    threshold: Any, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(calibration_module, "parse_json_payload", _unexpected)
    with pytest.raises(ValueError, match="abstain_threshold must be a finite real number"):
        calibrate_extraction(_CLEAN_RAW, backend="fixture", abstain_threshold=threshold)


@pytest.mark.parametrize(
    "threshold,abstain",
    [
        (0, False), (0.945, False), (0.9451, True), (1, True),
        (Decimal("0.5"), False), (Fraction(1, 2), False),
    ],
    ids=["zero", "exact-score", "above-score", "one", "decimal", "fraction"],
)
def test_valid_threshold_boundaries_preserve_strict_comparison(
    threshold: Any, abstain: bool
) -> None:
    result = calibrate_extraction(_CLEAN_RAW, backend="fixture", abstain_threshold=threshold)
    assert result.schema_valid
    assert result.confidence == 0.945
    assert result.abstain is abstain


@pytest.mark.parametrize(
    "threshold",
    [Decimal("0.945000000000000000000000001"), Fraction.from_float(0.945) + Fraction(1, 10**40)],
    ids=["decimal", "fraction"],
)
def test_unrounded_threshold_just_above_score_cannot_be_lowered(threshold: Any) -> None:
    assert float(threshold) == 0.945
    result = calibrate_extraction(_CLEAN_RAW, backend="fixture", abstain_threshold=threshold)
    assert result.schema_valid and result.abstain and result.confidence == 0.945


@pytest.mark.parametrize(
    "threshold", [Decimal("1e-1000"), Fraction(1, 10**400)], ids=["decimal", "fraction"]
)
def test_tiny_positive_threshold_cannot_underflow_to_zero_policy(threshold: Any) -> None:
    assert float(threshold) == 0.0
    result = calibrate_extraction(
        '{"total_raw":"invalid","total_numeric":100}', backend="fixture",
        abstain_threshold=threshold, mean_logprob=-1000,
    )
    assert result.schema_valid and result.abstain and result.confidence == 0.0


def test_zero_threshold_does_not_override_all_core_fields_abstained() -> None:
    result = calibrate_extraction("{}", backend="fixture", abstain_threshold=0.0)
    assert result.schema_valid
    assert result.abstain
    assert result.confidence == 0.0


@pytest.mark.parametrize(
    "prior",
    [
        float("nan"), float("inf"), float("-inf"), 0.001,
        True, False, "-0.1", {}, 10**400,
        Decimal("1e-1000"), Fraction(1, 10**400),
    ],
    ids=[
        "nan", "inf", "negative-inf", "positive", "true", "false",
        "string", "object", "overflow-int", "decimal-positive", "fraction-positive",
    ],
)
def test_invalid_supplied_logprob_fails_closed_without_neutral_prior(
    prior: Any, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.WARNING, logger=_LOGGER)
    result = calibrate_extraction(
        _CLEAN_RAW, backend="fixture", mean_logprob=prior, latency_ms=12.5
    )
    _assert_invalid(result, latency_ms=12.5)
    _assert_warning(caplog, "INVALID_MEAN_LOGPROB")


@pytest.mark.parametrize(
    "latency",
    [
        float("nan"), float("inf"), float("-inf"), -0.01,
        True, False, "12.5", None, 10**400,
        Decimal("-1e-1000"), Fraction(-1, 10**400),
    ],
    ids=[
        "nan", "inf", "negative-inf", "negative", "true", "false",
        "string", "none", "overflow-int", "decimal-negative", "fraction-negative",
    ],
)
def test_invalid_supplied_latency_fails_closed_with_unavailable_placeholder(
    latency: Any, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.WARNING, logger=_LOGGER)
    result = calibrate_extraction(_CLEAN_RAW, backend="fixture", latency_ms=latency)
    _assert_invalid(result, latency_ms=0.0)
    _assert_warning(caplog, "INVALID_LATENCY_MS")


def test_invalid_latency_has_deterministic_precedence_when_both_metadata_invalid(
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.WARNING, logger=_LOGGER)
    result = calibrate_extraction(
        _CLEAN_RAW, backend="fixture", latency_ms=float("nan"), mean_logprob=float("inf")
    )
    _assert_invalid(result, latency_ms=0.0)
    _assert_warning(caplog, "INVALID_LATENCY_MS")


@pytest.mark.parametrize(
    "prior,score,abstain",
    [
        (None, 0.945, False), (0, 0.945, False), (-1, 0.6321, True), (-1000, 0.45, True),
        (Decimal("-1"), 0.6321, True), (Fraction(-1, 1), 0.6321, True),
    ],
    ids=["absent", "zero", "negative", "finite-underflow", "decimal", "fraction"],
)
def test_valid_logprob_and_latency_preserve_golden_scores(
    prior: Any, score: float, abstain: bool, caplog: pytest.LogCaptureFixture
) -> None:
    result = calibrate_extraction(
        _CLEAN_RAW, backend="fixture", abstain_threshold=0.7, mean_logprob=prior, latency_ms=7
    )
    assert result.schema_valid
    assert result.confidence == score
    assert result.abstain is abstain
    assert result.latency_ms == 7.0
    assert not [record for record in caplog.records if record.name == _LOGGER]
    json.dumps(result.to_dict(), allow_nan=False)


@pytest.mark.parametrize("raw", ["{broken", '{"unexpected":"field"}'], ids=["json", "schema"])
def test_prior_parse_and_schema_rejection_preserve_valid_latency(raw: str) -> None:
    result = calibrate_extraction(raw, backend="fixture", latency_ms=4.25)
    _assert_invalid(result, latency_ms=4.25)


@pytest.mark.parametrize(
    "score", [float("nan"), float("inf"), float("-inf"), -0.1, 1.1, "NaN", "1.1"],
    ids=["nan", "inf", "negative-inf", "below-zero", "above-one", "string-nan", "string-high"],
)
def test_public_result_schema_enforces_document_and_field_confidence_range(
    score: float | str,
) -> None:
    with pytest.raises(ValidationError):
        ExtractionResult(confidence=score, abstain=True, schema_valid=False, backend="fixture")
    with pytest.raises(ValidationError):
        ExtractionResult(
            confidence=0.5, field_confidence={"currency": score},
            abstain=True, schema_valid=False, backend="fixture",
        )


@pytest.mark.parametrize(
    "latency", [float("nan"), float("inf"), float("-inf"), -0.01, "Infinity", "-0.1"],
    ids=["nan", "inf", "negative-inf", "negative", "string-inf", "string-negative"],
)
def test_public_result_schema_rejects_invalid_latency(latency: float | str) -> None:
    with pytest.raises(ValidationError):
        ExtractionResult(
            confidence=0.5, abstain=True, schema_valid=False,
            backend="fixture", latency_ms=latency,
        )


def test_public_result_schema_preserves_valid_defaults_and_coercion() -> None:
    default = ExtractionResult(confidence=0.0, abstain=True, schema_valid=False, backend="fixture")
    assert default.field_confidence == {}
    assert default.latency_ms == 0.0
    # Existing Pydantic finite numeric-string coercion remains valid.
    result = ExtractionResult.model_validate(
        {
            "confidence": "0.5",
            "field_confidence": {"zero": "0", "one": 1},
            "abstain": False,
            "schema_valid": True,
            "backend": "fixture",
            "latency_ms": "2.5",
        }
    )
    assert result.confidence == 0.5
    assert result.field_confidence == {"zero": 0.0, "one": 1.0}
    assert result.latency_ms == 2.5
    json.dumps(result.to_dict(), allow_nan=False)


@pytest.mark.parametrize(
    "threshold", [float("nan"), -0.1, 1.1, False, "0.5", None],
    ids=["nan", "below-zero", "above-one", "bool", "string", "none"],
)
def test_invalid_client_threshold_rejected_before_backend_resolution_or_input(
    threshold: Any, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(client_module, "_resolve_backend", _unexpected)
    monkeypatch.setattr(client_module, "preprocess_image", _unexpected)
    monkeypatch.setattr(client_module, "_load_image_bytes", _unexpected)
    with pytest.raises(ValueError, match="abstain_threshold must be a finite real number"):
        AraDocExtractor(backend="mock", abstain_threshold=threshold)
    with pytest.raises(ValueError, match="abstain_threshold must be a finite real number"):
        client_module.extract(b"synthetic", backend="mock", abstain_threshold=threshold)


class _NeverBackend:
    name = "fixture"

    def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
        return _unexpected()


@pytest.mark.parametrize("preprocess", [True, False], ids=["preprocessed", "raw"])
def test_mutated_invalid_threshold_is_rejected_before_input_or_inference(
    preprocess: bool, monkeypatch: pytest.MonkeyPatch
) -> None:
    extractor = AraDocExtractor(backend=_NeverBackend())
    extractor.abstain_threshold = float("nan")
    monkeypatch.setattr(client_module, "preprocess_image", _unexpected)
    monkeypatch.setattr(client_module, "_load_image_bytes", _unexpected)
    with pytest.raises(ValueError, match="abstain_threshold must be a finite real number"):
        extractor.extract(b"synthetic", preprocess=preprocess)


def test_submission_retains_valid_threshold_if_setting_changes_during_inference() -> None:
    class ChangingBackend:
        name = "fixture"

        def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
            extractor.abstain_threshold = 1.0
            return BackendResponse(_CLEAN_RAW, self.name, latency_ms=1.0)

    extractor = AraDocExtractor(backend=ChangingBackend(), abstain_threshold=0.55)
    first = extractor.extract(b"synthetic", preprocess=False)
    assert first.schema_valid and not first.abstain
    second = extractor.extract(b"synthetic", preprocess=False)
    assert second.schema_valid and second.abstain
    assert first.confidence == second.confidence == 0.945


@pytest.mark.parametrize(
    "latency,prior,expected_latency",
    [(float("inf"), None, 0.0), (3.0, float("nan"), 3.0), (3.0, 0.01, 3.0)],
    ids=["invalid-latency", "nonfinite-prior", "positive-prior"],
)
def test_client_rejects_malformed_custom_backend_metadata(
    latency: float, prior: float | None, expected_latency: float
) -> None:
    class MetadataBackend:
        name = "fixture"

        def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
            return BackendResponse(_CLEAN_RAW, self.name, latency_ms=latency, mean_logprob=prior)

    result = AraDocExtractor(backend=MetadataBackend()).extract(b"synthetic", preprocess=False)
    _assert_invalid(result, latency_ms=expected_latency)
