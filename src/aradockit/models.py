"""Verified Hugging Face GGUF artifact registry and lazy downloader."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

HF_REPO_ID = "tahadhiab/aradegdoc-vlm-gguf"
SUPPORTED_VERSIONS: tuple[str, ...] = ("v2.1.1", "v2.0.1")


@dataclass(frozen=True)
class ModelArtifact:
    """Metadata for a single verified GGUF or helper file in the HF registry."""

    quant: str
    filename: str
    size_mib: float
    description: str


MODEL_REGISTRY: dict[str, ModelArtifact] = {
    "Q4_K_M": ModelArtifact(
        quant="Q4_K_M",
        filename="aradegdoc-vlm-2b-Q4_K_M.gguf",
        size_mib=1225.67,
        description="Recommended 4-bit quantized VLM weights for CPU/laptop offline inference.",
    ),
    "Q8_0": ModelArtifact(
        quant="Q8_0",
        filename="aradegdoc-vlm-2b-Q8_0.gguf",
        size_mib=1918.81,
        description="High-precision 8-bit quantized VLM weights.",
    ),
    "mmproj-f16": ModelArtifact(
        quant="mmproj-f16",
        filename="mmproj-aradegdoc-vlm-2b-f16.gguf",
        size_mib=637.27,
        description="FP16 multimodal vision projector required alongside GGUF weights.",
    ),
    "mobile-lora": ModelArtifact(
        quant="mobile-lora",
        filename="aradegdoc-vlm-2b-lora-f16.gguf",
        size_mib=20.83,
        description="Lightweight LoRA adapter GGUF for mobile/edge runtimes.",
    ),
    "Modelfile": ModelArtifact(
        quant="Modelfile",
        filename="Modelfile",
        size_mib=0.01,
        description="Ollama Modelfile template for local deployment.",
    ),
}


def get_hf_url(filename: str, version: str = "v2.1.1") -> str:
    """Return the direct Hugging Face resolve URL for a versioned artifact."""
    return f"https://huggingface.co/{HF_REPO_ID}/resolve/{version}/{filename}"


def list_artifacts(version: str = "v2.1.1") -> list[dict[str, str | float]]:
    """Return structured metadata for all verified artifacts for a given release."""
    if version not in SUPPORTED_VERSIONS:
        raise ValueError(f"Unsupported version {version!r}. Choose from {SUPPORTED_VERSIONS}.")
    return [
        {
            "version": version,
            "quant": artifact.quant,
            "filename": artifact.filename,
            "size_mib": artifact.size_mib,
            "description": artifact.description,
            "url": get_hf_url(artifact.filename, version=version),
        }
        for artifact in MODEL_REGISTRY.values()
    ]


def download_model(
    quant: str = "Q4_K_M",
    version: str = "v2.1.1",
    cache_dir: str | Path | None = None,
) -> Path:
    """Lazily download a GGUF artifact from Hugging Face Hub.

    Never called automatically during import, installation, or unit tests.
    """
    if version not in SUPPORTED_VERSIONS:
        raise ValueError(f"Unsupported version {version!r}. Choose from {SUPPORTED_VERSIONS}.")
    if quant not in MODEL_REGISTRY:
        valid = ", ".join(MODEL_REGISTRY)
        raise ValueError(f"Unknown artifact quant {quant!r}. Choose from: {valid}.")

    from huggingface_hub import hf_hub_download

    artifact = MODEL_REGISTRY[quant]
    local_path = hf_hub_download(
        repo_id=HF_REPO_ID,
        filename=artifact.filename,
        revision=version,
        cache_dir=str(cache_dir) if cache_dir is not None else None,
    )
    return Path(local_path)
