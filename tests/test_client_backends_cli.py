"""Offline tests for extract(), backends (via MockTransport), and CLI."""

from __future__ import annotations

import json
from pathlib import Path

import httpx
from PIL import Image

from aradockit import extract
from aradockit.backends import LlamaServerBackend, OllamaBackend
from aradockit.cli import main as cli_main
from aradockit.models import list_artifacts


def _make_sample_image(path: Path) -> Path:
    img = Image.new("RGB", (64, 64), color=(255, 255, 255))
    img.save(path, format="PNG")
    return path


def test_extract_accepts_path_pil_and_bytes(tmp_path: Path) -> None:
    img_path = _make_sample_image(tmp_path / "receipt.png")
    img_pil = Image.open(img_path)
    img_bytes = img_path.read_bytes()

    for source in (img_path, img_pil, img_bytes):
        res = extract(source, backend="mock", version="v2.1.1")
        assert res.schema_valid is True
        assert res.abstain is False
        assert res.model_version == "v2.1.1"
        assert res.backend == "mock"
        assert res.to_dict()["json"]["currency"] == "YER"


def test_llama_server_backend_payload_and_logprobs() -> None:
    captured: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["url"] = str(request.url)
        captured["body"] = json.loads(request.content.decode("utf-8"))
        return httpx.Response(
            200,
            json={
                "choices": [
                    {
                        "message": {"content": '{"doc_type":"receipt","currency":"SAR"}'},
                        "logprobs": {"content": [{"logprob": -0.05}, {"logprob": -0.05}]},
                    }
                ]
            },
        )

    backend = LlamaServerBackend(
        base_url="http://127.0.0.1:8080",
        transport=httpx.MockTransport(handler),
    )
    resp = backend.infer(b"fake-png", "extract please")
    assert captured["url"] == "http://127.0.0.1:8080/v1/chat/completions"
    assert "messages" in captured["body"]
    assert resp.backend == "llama-server"
    assert resp.mean_logprob == -0.05
    assert '"currency":"SAR"' in resp.raw_text


def test_ollama_backend_payload() -> None:
    captured: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["url"] = str(request.url)
        captured["body"] = json.loads(request.content.decode("utf-8"))
        return httpx.Response(
            200,
            json={"message": {"content": '{"doc_type":"invoice","currency":"AED"}'}},
        )

    backend = OllamaBackend(
        base_url="http://127.0.0.1:11434",
        transport=httpx.MockTransport(handler),
    )
    resp = backend.infer(b"fake-png", "extract please")
    assert captured["url"] == "http://127.0.0.1:11434/api/chat"
    assert resp.backend == "ollama"
    assert '"currency":"AED"' in resp.raw_text


def test_models_registry_and_cli_commands(tmp_path: Path, capsys) -> None:
    artifacts = list_artifacts("v2.1.1")
    quants = {row["quant"] for row in artifacts}
    assert {"Q4_K_M", "Q8_0", "mmproj-f16", "mobile-lora", "Modelfile"} <= quants

    assert cli_main(["info"]) == 0
    info_out = json.loads(capsys.readouterr().out)
    assert info_out["version"] == "0.4.1"
    assert info_out["license"] == "Apache-2.0"

    assert cli_main(["models", "--version", "v2.0.1"]) == 0
    models_out = capsys.readouterr().out
    assert "aradegdoc-vlm-2b-Q4_K_M.gguf" in models_out
    assert "1225.67" in models_out

    img_path = _make_sample_image(tmp_path / "sample.png")
    assert cli_main(["extract", str(img_path), "--backend", "mock", "--pretty"]) == 0
    extract_out = json.loads(capsys.readouterr().out)
    assert extract_out["schema_valid"] is True
    assert extract_out["abstain"] is False
