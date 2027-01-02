"""Deterministic JSON parsing, consistency checking, and confidence calibration."""

from __future__ import annotations

import json
import logging
import math
import re
from datetime import date
from decimal import Decimal
from numbers import Real
from typing import Any, Literal

from pydantic import ValidationError

from aradockit.schema import (
    CORE_DOC_FIELDS,
    SCALAR_DOC_FIELDS,
    DocRecord,
    ExtractionResult,
)

OperatingProfile = Literal["balanced", "strict-abstention"]

PROFILE_TO_VERSION: dict[OperatingProfile, str] = {
    "balanced": "v2.1.1",
    "strict-abstention": "v2.0.1",
}

DEFAULT_ABSTAIN_THRESHOLD: float = 0.55

logger = logging.getLogger(__name__)

_ALLOWED_CURRENCIES: frozenset[str] = frozenset({"SAR", "YER", "AED", "USD", "OTHER"})
_ARABIC_INDIC_MAP = str.maketrans("٠١٢٣٤٥٦٧٨٩٫٬", "0123456789.,")
_ISO_DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_FENCE_RE = re.compile(r"^\s*```(?:json)?\s*(.*?)\s*```\s*$", re.DOTALL | re.IGNORECASE)
_NUMBER_RE = re.compile(r"-?\d+(?:[.,]\d+)?")


def strip_markdown_fences(raw_text: str) -> str:
    """Strip surrounding markdown code fences if a model emitted them."""
    match = _FENCE_RE.match(raw_text)
    return match.group(1).strip() if match else raw_text.strip()


def _unique_object(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    """Reject ambiguous duplicate keys at every nesting level."""
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate JSON object key")
        result[key] = value
    return result


def _reject_constant(_token: str) -> None:
    """Python's JSON decoder otherwise accepts NaN and Infinity extensions."""
    raise ValueError("Non-finite JSON constant")


def _finite_float(token: str) -> float:
    """A valid JSON exponent may overflow the host float representation."""
    value = float(token)
    if not math.isfinite(value):
        raise ValueError("Non-finite JSON number")
    return value


def parse_json_payload(raw_text: str) -> dict[str, Any] | None:
    """Parse one unambiguous, finite JSON object, or return None on failure."""
    cleaned = strip_markdown_fences(raw_text)
    if not cleaned:
        return None
    try:
        parsed = json.loads(
            cleaned,
            object_pairs_hook=_unique_object,
            parse_constant=_reject_constant,
            parse_float=_finite_float,
        )
    except (ValueError, TypeError, RecursionError):
        return None
    return parsed if isinstance(parsed, dict) else None


def _parse_numeric_from_raw(raw_value: str) -> float | None:
    """Extract a float from a raw total string supporting Arabic-Indic and Western digits."""
    normalized = raw_value.translate(_ARABIC_INDIC_MAP)
    match = _NUMBER_RE.search(normalized)
    if not match:
        return None
    token = match.group(0)
    if "," in token and "." in token:
        token = token.replace(",", "")
    elif "," in token:
        parts = token.split(",")
        token = token.replace(",", "") if len(parts[-1]) == 3 else token.replace(",", ".")
    try:
        value = float(token)
    except ValueError:
        return None
    return value if math.isfinite(value) else None


def _is_valid_iso_date(value: str) -> bool:
    """Return True if value strictly matches a valid Gregorian YYYY-MM-DD date."""
    if not _ISO_DATE_RE.match(value):
        return False
    try:
        date.fromisoformat(value)
    except ValueError:
        return False
    return True


def _check_total_agreement(total_raw: str | None, total_numeric: float | None) -> bool | None:
    """Return True if total_raw and total_numeric agree, False if mismatched, None if N/A."""
    if total_raw is None or total_numeric is None:
        return None
    parsed = _parse_numeric_from_raw(total_raw)
    if parsed is None:
        return False
    return math.isclose(parsed, total_numeric, rel_tol=1e-2, abs_tol=0.05)


def _clamp01(value: float) -> float:
    return max(0.0, min(1.0, round(value, 4)))


def _finite_real(
    value: Any, *, minimum: float | None = None, maximum: float | None = None
) -> float | None:
    """Normalize real numbers without accepting boolean or string coercion."""
    if isinstance(value, bool) or not isinstance(value, (Real, Decimal)):
        return None
    try:
        numeric = float(value)
        if not math.isfinite(numeric):
            return None
        # Test the original value, not a float rounded onto an allowed boundary.
        if minimum is not None and value < minimum:
            return None
        if maximum is not None and value > maximum:
            return None
    except (ArithmeticError, TypeError, ValueError):
        return None
    return numeric


def validate_abstain_threshold(value: float) -> float:
    """Return an admissible threshold, or reject invalid caller configuration."""
    threshold = _finite_real(value, minimum=0.0, maximum=1.0)
    if threshold is None:
        raise ValueError("abstain_threshold must be a finite real number in [0, 1]")
    # With higher-precision numeric callers, retain the strict comparison
    # policy against float scores even when conversion rounds downward.
    if value > threshold:
        threshold = math.nextafter(threshold, math.inf)
    return threshold


def _invalid_extraction(
    *, backend: str, model_version: str, latency_ms: float
) -> ExtractionResult:
    """Reject an entire result without publishing document data or confidence."""
    return ExtractionResult(
        json={},
        confidence=0.0,
        field_confidence={field: 0.0 for field in SCALAR_DOC_FIELDS},
        abstain=True,
        abstained_fields=list(SCALAR_DOC_FIELDS),
        schema_valid=False,
        model_version=model_version,
        backend=backend,
        latency_ms=latency_ms,
    )


def calibrate_extraction(
    raw_text: str,
    *,
    backend: str,
    model_version: str = "v2.1.1",
    abstain_threshold: float = DEFAULT_ABSTAIN_THRESHOLD,
    latency_ms: float = 0.0,
    mean_logprob: float | None = None,
) -> ExtractionResult:
    """Validate raw model output and compute calibrated per-field and document confidence."""
    threshold = validate_abstain_threshold(abstain_threshold)

    # Supplied invalid metadata is not equivalent to optional missing metadata.
    # Never turn an invalid confidence prior into a neutral factor of 1.0.
    measured_latency = _finite_real(latency_ms, minimum=0.0)
    if measured_latency is None:
        logger.warning("Extraction metadata rejected: INVALID_LATENCY_MS")
        return _invalid_extraction(backend=backend, model_version=model_version, latency_ms=0.0)

    logprob: float | None = None
    if mean_logprob is not None:
        logprob = _finite_real(mean_logprob, maximum=0.0)
        if logprob is None:
            logger.warning("Extraction metadata rejected: INVALID_MEAN_LOGPROB")
            return _invalid_extraction(
                backend=backend, model_version=model_version, latency_ms=measured_latency
            )

    payload = parse_json_payload(raw_text)
    if payload is None:
        return _invalid_extraction(
            backend=backend, model_version=model_version, latency_ms=measured_latency
        )

    try:
        record = DocRecord.model_validate(payload)
    except ValidationError:
        return _invalid_extraction(
            backend=backend, model_version=model_version, latency_ms=measured_latency
        )

    data = record.model_dump()
    abstained_fields = [field for field in SCALAR_DOC_FIELDS if data.get(field) is None]
    all_core_abstained = all(data.get(field) is None for field in CORE_DOC_FIELDS)

    total_ok = _check_total_agreement(record.total_raw, record.total_numeric)
    date_ok = _is_valid_iso_date(record.date_iso) if record.date_iso is not None else None
    currency_ok = (record.currency in _ALLOWED_CURRENCIES) if record.currency is not None else None

    # Optional logprob prior mapped smoothly via exp(mean_logprob) clamped to [0, 1].
    logprob_factor = 1.0
    if logprob is not None:
        logprob_factor = _clamp01(math.exp(logprob))

    field_confidence: dict[str, float] = {}
    for field in SCALAR_DOC_FIELDS:
        value = data.get(field)
        if value is None:
            field_confidence[field] = 0.0
            continue
        score = 0.90
        if field in ("total_raw", "total_numeric") and total_ok is False:
            score -= 0.55
        elif field == "date_iso" and date_ok is False:
            score -= 0.60
        elif field == "currency" and currency_ok is False:
            score -= 0.60
        field_confidence[field] = _clamp01(score * logprob_factor)

    present_core = [field for field in CORE_DOC_FIELDS if data.get(field) is not None]
    core_coverage = len(present_core) / len(CORE_DOC_FIELDS)

    if all_core_abstained:
        doc_confidence = 0.0
    else:
        mean_present_core = sum(field_confidence[f] for f in present_core) / len(present_core)
        doc_confidence = 0.55 * mean_present_core + 0.45 * core_coverage
        if total_ok is False:
            doc_confidence -= 0.25
        if date_ok is False:
            doc_confidence -= 0.15
        if currency_ok is False:
            doc_confidence -= 0.15
        doc_confidence = _clamp01(doc_confidence)

    abstain = bool(all_core_abstained or doc_confidence < threshold)

    return ExtractionResult(
        json=data,
        confidence=doc_confidence,
        field_confidence=field_confidence,
        abstain=abstain,
        abstained_fields=abstained_fields,
        schema_valid=True,
        model_version=model_version,
        backend=backend,
        latency_ms=measured_latency,
    )
