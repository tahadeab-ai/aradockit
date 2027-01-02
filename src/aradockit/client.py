"""High-level AraDocExtractor client and top-level extract() convenience API."""

from __future__ import annotations

import io
from pathlib import Path
from typing import Literal

from PIL import Image

from aradockit.backends.base import BaseBackend
from aradockit.backends.llama_server import DEFAULT_LLAMA_SERVER_URL, LlamaServerBackend
from aradockit.backends.mock import MockBackend, MockScenario
from aradockit.backends.ollama import DEFAULT_OLLAMA_URL, OllamaBackend
from aradockit.calibration import (
    DEFAULT_ABSTAIN_THRESHOLD,
    PROFILE_TO_VERSION,
    OperatingProfile,
    calibrate_extraction,
    validate_abstain_threshold,
)
from aradockit.preprocess import preprocess_image
from aradockit.prompts import build_extraction_prompt
from aradockit.schema import ExtractionResult

BackendName = Literal["llama-server", "ollama", "mock"]
ImageInput = str | Path | Image.Image | bytes


def _load_image_bytes(image: ImageInput) -> bytes:
    """Normalize supported image inputs into PNG bytes."""
    if isinstance(image, bytes):
        return image
    if isinstance(image, (str, Path)):
        path = Path(image)
        if not path.is_file():
            raise FileNotFoundError(f"Image file not found: {path}")
        return path.read_bytes()
    if isinstance(image, Image.Image):
        buf = io.BytesIO()
        image.convert("RGB").save(buf, format="PNG")
        return buf.getvalue()
    raise TypeError(
        f"Unsupported image input type: {type(image).__name__}. "
        "Expected str, Path, PIL.Image.Image, or bytes."
    )


def _resolve_backend(
    backend: BackendName | BaseBackend,
    *,
    base_url: str | None = None,
    mock_scenario: MockScenario = "clean",
) -> BaseBackend:
    if not isinstance(backend, str):
        return backend
    if backend == "llama-server":
        return LlamaServerBackend(base_url=base_url or DEFAULT_LLAMA_SERVER_URL)
    if backend == "ollama":
        return OllamaBackend(base_url=base_url or DEFAULT_OLLAMA_URL)
    if backend == "mock":
        return MockBackend(scenario=mock_scenario)
    raise ValueError(
        f"Unknown backend {backend!r}. Choose from 'llama-server', 'ollama', or 'mock'."
    )


class AraDocExtractor:
    """Stateful extractor encapsulating backend configuration and calibration thresholds."""

    def __init__(
        self,
        backend: BackendName | BaseBackend = "llama-server",
        *,
        version: str | None = None,
        profile: OperatingProfile = "balanced",
        abstain_threshold: float = DEFAULT_ABSTAIN_THRESHOLD,
        base_url: str | None = None,
        mock_scenario: MockScenario = "clean",
    ) -> None:
        self.abstain_threshold = validate_abstain_threshold(abstain_threshold)
        self.version = version or PROFILE_TO_VERSION[profile]
        self.profile = profile
        self.backend = _resolve_backend(
            backend,
            base_url=base_url,
            mock_scenario=mock_scenario,
        )
        self._prompt = build_extraction_prompt()

    def extract(self, image: ImageInput, *, preprocess: bool = True) -> ExtractionResult:
        """Run extraction and return a calibrated ExtractionResult."""
        # Revalidate the public mutable setting before any image access or
        # backend call, then bind that threshold to this submission.
        threshold = validate_abstain_threshold(self.abstain_threshold)
        image_bytes = preprocess_image(image) if preprocess else _load_image_bytes(image)
        response = self.backend.infer(image_bytes, self._prompt)
        return calibrate_extraction(
            response.raw_text,
            backend=response.backend,
            model_version=self.version,
            abstain_threshold=threshold,
            latency_ms=response.latency_ms,
            mean_logprob=response.mean_logprob,
        )


def extract(
    image: ImageInput,
    *,
    backend: BackendName | BaseBackend = "llama-server",
    version: str | None = None,
    profile: OperatingProfile = "balanced",
    abstain_threshold: float = DEFAULT_ABSTAIN_THRESHOLD,
    base_url: str | None = None,
    mock_scenario: MockScenario = "clean",
    preprocess: bool = True,
) -> ExtractionResult:
    """Extract canonical Arabic/bilingual document fields with calibrated confidence."""
    extractor = AraDocExtractor(
        backend=backend,
        version=version,
        profile=profile,
        abstain_threshold=abstain_threshold,
        base_url=base_url,
        mock_scenario=mock_scenario,
    )
    return extractor.extract(image, preprocess=preprocess)
