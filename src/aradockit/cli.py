"""Command-line interface for AraDocKit."""

from __future__ import annotations

import argparse
import json
import sys
from collections.abc import Sequence

from aradockit import __version__
from aradockit.client import extract
from aradockit.models import HF_REPO_ID, SUPPORTED_VERSIONS, download_model, list_artifacts


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="aradockit",
        description=(
            "Offline-first Arabic & bilingual document extraction SDK "
            "with calibrated confidence and abstention."
        ),
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    p_extract = subparsers.add_parser("extract", help="Extract structured JSON from an image.")
    p_extract.add_argument("image_path", help="Path to the input document image.")
    p_extract.add_argument(
        "--backend",
        choices=("llama-server", "ollama", "mock"),
        default="llama-server",
        help="Inference backend to use (default: llama-server).",
    )
    p_extract.add_argument("--url", default=None, help="Override backend server URL.")
    p_extract.add_argument(
        "--version",
        choices=SUPPORTED_VERSIONS,
        default="v2.1.1",
        help="Model version tag (default: v2.1.1).",
    )
    p_extract.add_argument(
        "--threshold",
        type=float,
        default=0.55,
        help="Document confidence threshold for abstention (default: 0.55).",
    )
    p_extract.add_argument(
        "--mock-scenario",
        choices=("clean", "degraded", "malformed", "mismatch"),
        default="clean",
        help="Scenario when using --backend mock.",
    )
    p_extract.add_argument(
        "--no-preprocess",
        action="store_true",
        help="Disable smart receipt preprocessing before inference.",
    )
    p_extract.add_argument("--pretty", action="store_true", help="Pretty-print JSON output.")

    p_models = subparsers.add_parser("models", help="List verified GGUF artifacts and HF URLs.")
    p_models.add_argument(
        "--version",
        choices=SUPPORTED_VERSIONS,
        default="v2.1.1",
        help="Model release tag (default: v2.1.1).",
    )

    p_dl = subparsers.add_parser("download", help="Lazily download GGUF weights from HF Hub.")
    p_dl.add_argument(
        "--quant",
        choices=("Q4_K_M", "Q8_0", "mmproj-f16", "mobile-lora", "Modelfile"),
        default="Q4_K_M",
        help="Artifact quant to download (default: Q4_K_M).",
    )
    p_dl.add_argument(
        "--version",
        choices=SUPPORTED_VERSIONS,
        default="v2.1.1",
        help="Model release tag (default: v2.1.1).",
    )
    p_dl.add_argument("--cache-dir", default=None, help="Optional HF cache directory.")

    subparsers.add_parser("info", help="Show SDK version and ecosystem metadata.")
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entrypoint registered as `aradockit`."""
    parser = _build_parser()
    args = parser.parse_args(argv)

    if args.command == "info":
        payload = {
            "name": "aradockit",
            "version": __version__,
            "status": "beta",
            "license": "Apache-2.0",
            "author": "Taha Mohammed Mohammed Saleh Dhiab <tahadeab60@gmail.com>",
            "hf_repo": HF_REPO_ID,
            "supported_versions": list(SUPPORTED_VERSIONS),
            "demo_space": "https://huggingface.co/spaces/tahadhiab/aradegdoc-demo",
            "benchmark_repo": "https://github.com/tahadeab-ai/aradegdoc-bench",
        }
        print(json.dumps(payload, indent=2, ensure_ascii=False))
        return 0

    if args.command == "models":
        rows = list_artifacts(version=args.version)
        print(f"Verified artifacts for {HF_REPO_ID} ({args.version}):\n")
        for row in rows:
            print(
                f"  {row['quant']:<12} {row['size_mib']:>8.2f} MiB  "
                f"{row['filename']}\n    {row['url']}"
            )
        return 0

    if args.command == "download":
        path = download_model(quant=args.quant, version=args.version, cache_dir=args.cache_dir)
        print(str(path))
        return 0

    if args.command == "extract":
        result = extract(
            args.image_path,
            backend=args.backend,
            version=args.version,
            abstain_threshold=args.threshold,
            base_url=args.url,
            mock_scenario=args.mock_scenario,
            preprocess=not args.no_preprocess,
        )
        indent = 2 if args.pretty else None
        print(json.dumps(result.to_dict(), indent=indent, ensure_ascii=False))
        return 0

    return 1


if __name__ == "__main__":
    sys.exit(main())
