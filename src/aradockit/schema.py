"""Canonical Pydantic v2 schema definitions matching AraDegDoc-Bench v2.1.1."""

from __future__ import annotations

from typing import Annotated, Any, Literal

from pydantic import BaseModel, ConfigDict, Field

DocType = Literal["invoice", "receipt", "hybrid_form"]
CurrencyCode = Literal["SAR", "YER", "AED", "USD", "OTHER"]
ConfidenceScore = Annotated[float, Field(ge=0.0, le=1.0, allow_inf_nan=False)]


class LineItem(BaseModel):
    """Single line item extracted from a document."""

    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)

    description: str | None = None
    qty: float | None = None
    unit_price: float | None = None
    line_total: float | None = None


class DocRecord(BaseModel):
    """Canonical 11-field + line_items extraction target from AraDegDoc-Bench v2.1.1."""

    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)

    doc_type: DocType | None = None
    vendor_or_org: str | None = None
    document_id: str | None = None
    date_raw: str | None = Field(
        default=None,
        description=(
            "Verbatim date string as printed/written, preserving Arabic-Indic or Western digits."
        ),
    )
    date_iso: str | None = Field(
        default=None,
        description=(
            "Gregorian ISO date YYYY-MM-DD; if Hijri-only and unconvertible or ambiguous, "
            "return null."
        ),
    )
    currency: CurrencyCode | None = None
    total_raw: str | None = None
    total_numeric: float | None = None
    tax_numeric: float | None = None
    has_handwriting: bool | None = None
    handwritten_note: str | None = None
    line_items: list[LineItem] = Field(default_factory=list)


SCALAR_DOC_FIELDS: tuple[str, ...] = tuple(
    name for name in DocRecord.model_fields if name != "line_items"
)

CORE_DOC_FIELDS: tuple[str, ...] = (
    "doc_type",
    "vendor_or_org",
    "document_id",
    "date_raw",
    "currency",
    "total_raw",
    "total_numeric",
)


class ExtractionResult(BaseModel):
    """Structured extraction output with calibrated confidence and abstention metadata."""

    model_config = ConfigDict(extra="forbid")

    json: dict[str, Any] = Field(
        default_factory=dict,
        description="Canonical validated fields; None for abstained fields.",
    )
    confidence: ConfidenceScore = Field(
        description="Calibrated document-level confidence score in [0.0, 1.0].",
    )
    field_confidence: dict[str, ConfidenceScore] = Field(
        default_factory=dict,
        description="Per-field calibrated confidence scores in [0.0, 1.0].",
    )
    abstain: bool = Field(
        description=(
            "True if document confidence < abstain_threshold, schema or supplied metadata "
            "is invalid, or all core fields are abstained."
        ),
    )
    abstained_fields: list[str] = Field(
        default_factory=list,
        description="Canonical scalar fields explicitly returned as null.",
    )
    schema_valid: bool = Field(
        description="False if the document or supplied extraction metadata is inadmissible.",
    )
    model_version: str = "v2.1.1"
    backend: str
    latency_ms: float = Field(
        ge=0.0,
        allow_inf_nan=False,
        default=0.0,
        description="Finite nonnegative latency; 0.0 if unavailable on a rejected extraction.",
    )

    def to_dict(self) -> dict[str, Any]:
        """Serialize the extraction result into a plain Python dictionary."""
        return self.model_dump()
