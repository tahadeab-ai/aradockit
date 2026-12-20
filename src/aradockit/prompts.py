"""Standardized system and user extraction prompts matching AraDegDoc-Bench v2.1.1."""

from __future__ import annotations

import json

from aradockit.schema import DocRecord

SYSTEM_PROMPT: str = (
    "You are an expert Arabic/English document extraction engine.\n"
    "استخرج الحقول المهيكلة من صورة المستند بدقة وفق مخطط JSON المرفق.\n\n"
    "Rules:\n"
    "1. Extract structured fields strictly matching the provided JSON schema.\n"
    "2. Return ONLY valid JSON (no markdown fences, no commentary, no extra keys).\n"
    "3. If a field is absent OR illegible/occluded in the image, return null "
    "(NEVER guess or hallucinate).\n"
    "4. Preserve the exact digit script (Eastern Arabic ٠-٩ vs Western 0-9) in "
    "`date_raw`, `total_raw`, and `document_id`.\n"
    "5. For `date_iso`, output Gregorian `YYYY-MM-DD`; if the date is Hijri-only "
    "or ambiguous, return null.\n"
    '6. `currency` must be one of "SAR", "YER", "AED", "USD", "OTHER" '
    '(output "OTHER" for any other visible currency such as EGP, L.E., EUR, KWD; '
    "output null only if no currency is visible)."
)


def build_extraction_prompt() -> str:
    """Return the user extraction prompt embedding the canonical DocRecord JSON schema."""
    schema_json = json.dumps(DocRecord.model_json_schema(), ensure_ascii=False, indent=2)
    return (
        "Extract the document fields from the image into a single JSON object matching this "
        "JSON Schema. Return ONLY the JSON object, with null for any absent or illegible field.\n\n"
        f"JSON Schema:\n{schema_json}"
    )
