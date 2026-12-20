"""Backend protocol and response container for AraDocKit inference engines."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol


@dataclass(frozen=True)
class BackendResponse:
    """Raw text output and optional confidence metadata returned by a backend."""

    raw_text: str
    backend: str
    latency_ms: float = 0.0
    mean_logprob: float | None = None


class BaseBackend(Protocol):
    """Protocol implemented by all AraDocKit inference backends."""

    name: str

    def infer(self, image_bytes: bytes, prompt: str) -> BackendResponse:
        """Run vision-language extraction on raw PNG/JPEG image bytes."""
        ...
