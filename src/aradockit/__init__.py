"""AraDocKit: offline-first Arabic & bilingual document extraction SDK."""

from aradockit.client import AraDocExtractor, extract
from aradockit.models import HF_REPO_ID, MODEL_REGISTRY, download_model, list_artifacts
from aradockit.preprocess import preprocess_image
from aradockit.prompts import SYSTEM_PROMPT, build_extraction_prompt
from aradockit.schema import CurrencyCode, DocRecord, ExtractionResult, LineItem

__version__ = "0.3.0"

__all__ = [
    "AraDocExtractor",
    "CurrencyCode",
    "DocRecord",
    "ExtractionResult",
    "HF_REPO_ID",
    "LineItem",
    "MODEL_REGISTRY",
    "SYSTEM_PROMPT",
    "__version__",
    "build_extraction_prompt",
    "download_model",
    "extract",
    "list_artifacts",
    "preprocess_image",
]
